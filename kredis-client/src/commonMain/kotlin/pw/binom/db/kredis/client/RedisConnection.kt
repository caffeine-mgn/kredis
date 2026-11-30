package pw.binom.db.kredis.client

import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.Socket
import io.ktor.network.sockets.aSocket
import io.ktor.network.sockets.openReadChannel
import io.ktor.network.sockets.openWriteChannel
import io.ktor.network.tls.tls
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import pw.binom.db.kredis.core.RedisCommandException
import pw.binom.db.kredis.core.RedisConnectionException
import pw.binom.db.kredis.core.RespDecoder
import pw.binom.db.kredis.core.RespProtocolException
import pw.binom.db.kredis.core.RespValue
import pw.binom.db.kredis.core.encodeCommand
import pw.binom.db.kredis.core.stringOrNull

/**
 * Одно соединение с сервером.
 *
 * ## Почему одно соединение = один «диалог»
 *
 * RESP не имеет идентификаторов запросов: ответы идут строго в порядке
 * запросов. Значит на одном сокете нельзя параллельно ждать два ответа —
 * их нечем различить. Поэтому в соединении ровно один «в полёте»:
 * операция берёт блокировку, пишет команду, читает ответ, отпускает.
 * Параллелизм достигается ПУЛОМ соединений, а не мультиплексированием
 * (мультиплексирование есть только в RESP3 push и в кластерных прокси —
 * это отдельная история, не для базового клиента).
 *
 * ## Состояние
 *
 * `open()` — установить сокет, пройти AUTH/SELECT/HELLO. `close()` —
 * закрыть. После `close()` любой вызов бросает [RedisConnectionException].
 * Повторный `close()` — no-op (не бросать: `use {}` вызывает его дважды при
 * исключении внутри блока).
 */
class RedisConnection internal constructor(
    private val config: RedisConfig,
    private val socket: Socket,
    private val ownedSelector: SelectorManager?,
    private val input: ByteReadChannel,
    private val output: ByteWriteChannel,
) : AutoCloseable {

    private val mutex = Mutex()
    private val decoder = RespDecoder()
    private val readBuffer = ByteArray(8192)
    private var closed = false

    /** Готово принимать команды. */
    val isOpen: Boolean
        get() = !closed && !input.isClosedForRead && !output.isClosedForWrite

    /** Версия сервера из `HELLO`, если RESP3 включён и сервер её отдал. */
    var serverVersion: String? = null
        private set

    /** Выбранная база. */
    val database: Int = config.credentials.database

    /** Отправить готовый набор аргументов и вернуть разобранный ответ. */
    suspend fun execute(args: List<ByteArray>): RespValue = mutex.withLock {
        ensureOpen()
        try {
            withTimeout(config.commandTimeout) {
                output.writeFully(encodeCommand(args))
                output.flush()
                when (val response = readValue()) {
                    is RespValue.Error -> throw response.toCommandException()
                    is RespValue.Push -> throw RespProtocolException(
                        "Неожиданный push-ответ (${response.items.size} элементов)",
                    )

                    else -> response
                }
            }
        } catch (e: TimeoutCancellationException) {
            close()
            throw RedisConnectionException("Таймаут команды (${config.commandTimeout})", e)
        } catch (e: RedisCommandException) {
            throw e
        } catch (e: RespProtocolException) {
            close()
            throw e
        } catch (e: RedisConnectionException) {
            close()
            throw e
        } catch (e: CancellationException) {
            close()
            throw e
        } catch (e: Throwable) {
            close()
            throw RedisConnectionException("Ошибка обмена с сервером: ${e.message}", e)
        }
    }

    /** То же, но команда задаётся строками (UTF-8). */
    suspend fun execute(vararg args: String): RespValue =
        execute(args.map { it.encodeToByteArray() })

    override fun close() {
        if (closed) return
        closed = true
        runCatching { socket.close() }
        ownedSelector?.let { runCatching { it.close() } }
    }

    internal suspend fun initialize() {
        config.credentials.password?.let { password ->
            val username = config.credentials.username
            if (username != null) {
                execute("AUTH", username, password)
            } else {
                execute("AUTH", password)
            }
        }

        if (config.useResp3) {
            try {
                serverVersion = extractVersion(execute("HELLO", "3"))
            } catch (e: RedisCommandException) {
                if (!isUnknownCommand(e)) throw e
            }
        }

        if (config.credentials.database != 0) {
            execute("SELECT", config.credentials.database.toString())
        }

        config.clientName?.let { execute("CLIENT", "SETNAME", it) }

        if (config.validateOnOpen) execute("PING")
    }

    private fun ensureOpen() {
        if (!isOpen) throw RedisConnectionException("Соединение закрыто")
    }

    private suspend fun readValue(): RespValue {
        while (true) {
            decoder.next()?.let { return it }
            val count = input.readAvailable(readBuffer, 0, readBuffer.size)
            if (count == -1) {
                close()
                throw RedisConnectionException("Соединение закрыто сервером")
            }
            if (count > 0) decoder.feed(readBuffer, 0, count)
        }
    }

    private fun extractVersion(value: RespValue): String? {
        val map = value as? RespValue.MapValue ?: return null
        for ((key, item) in map.entries) {
            if (key.stringOrNull == "version") return item.stringOrNull
        }
        return null
    }

    private fun isUnknownCommand(e: RedisCommandException): Boolean =
        e.detail.contains("unknown command", ignoreCase = true)

    private fun RespValue.Error.toCommandException(): RedisCommandException {
        val separator = message.indexOf(' ')
        return if (separator < 0) {
            RedisCommandException(message, "")
        } else {
            RedisCommandException(message.substring(0, separator), message.substring(separator + 1))
        }
    }
}

/**
 * Открыть соединение.
 *
 * suspend, потому что TCP-коннект и TLS-handshake — suspend-операции.
 * Конструктор suspend быть не может, поэтому точка входа — эта функция.
 *
 * @param selector менеджер селектора. `null` — создать внутри и закрыть
 * вместе с соединением; переданный снаружи не закрывается.
 */
suspend fun openRedisConnection(
    config: RedisConfig,
    selector: SelectorManager? = null,
): RedisConnection {
    val ownsSelector = selector == null
    val manager = selector ?: SelectorManager()
    var rawSocket: Socket? = null

    val socket = try {
        withTimeout(config.connectTimeout) {
            val tcpSocket = aSocket(manager).tcp().connect(config.address.host, config.address.port)
            rawSocket = tcpSocket
            if (config.address.useTls) {
                tcpSocket.tls(Dispatchers.Default) { serverName = config.address.host }
            } else {
                tcpSocket
            }
        }
    } catch (e: TimeoutCancellationException) {
        rawSocket?.let { runCatching { it.close() } }
        if (ownsSelector) runCatching { manager.close() }
        throw RedisConnectionException(
            "Таймаут подключения к ${config.address.host}:${config.address.port} " +
                "(${config.connectTimeout})",
            e,
        )
    } catch (e: CancellationException) {
        rawSocket?.let { runCatching { it.close() } }
        if (ownsSelector) runCatching { manager.close() }
        throw e
    } catch (e: Throwable) {
        rawSocket?.let { runCatching { it.close() } }
        if (ownsSelector) runCatching { manager.close() }
        throw RedisConnectionException(
            "Не удалось подключиться к ${config.address.host}:${config.address.port}: ${e.message}",
            e,
        )
    }

    val connection = RedisConnection(
        config = config,
        socket = socket,
        ownedSelector = if (ownsSelector) manager else null,
        input = socket.openReadChannel(),
        output = socket.openWriteChannel(autoFlush = false),
    )

    try {
        connection.initialize()
    } catch (e: Throwable) {
        connection.close()
        throw e
    }

    return connection
}
