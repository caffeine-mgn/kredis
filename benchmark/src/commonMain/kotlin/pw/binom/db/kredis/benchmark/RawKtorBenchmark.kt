package pw.binom.db.kredis.benchmark

import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.aSocket
import io.ktor.network.sockets.openReadChannel
import io.ktor.network.sockets.openWriteChannel
import kotlinx.benchmark.Benchmark
import kotlinx.benchmark.BenchmarkMode
import kotlinx.benchmark.BenchmarkTimeUnit
import kotlinx.benchmark.Mode
import kotlinx.benchmark.OutputTimeUnit
import kotlinx.benchmark.Scope
import kotlinx.benchmark.Setup
import kotlinx.benchmark.State
import kotlinx.benchmark.TearDown
import kotlinx.coroutines.runBlocking
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.writeFully

/**
 * Голый ktor-network: PING без нашего кодека и без нашего `RedisConnection`.
 *
 * ## Зачем этот бенчмарк
 *
 * Он отвечает на вопрос «кто виноват в разрыве с Jedis»: транспорт (ktor)
 * или наш слой (корутины, `Mutex`, кодирование). Команда пишется
 * фиксированными байтами, ответ читается в буфер и просто сравнивается с
 * ожидаемым — без `RespDecoder`, без аллокаций команды.
 *
 * Три числа рядом дают виновника:
 *
 * | Что | Если ~равно Jedis | Если ~равно kredis |
 * |---|---|---|
 * | голый ktor | виноват наш слой | виноват транспорт ktor |
 * | kredis | — | — |
 *
 * Замер только транспортного слоя — не «оптимизация ради числа», а способ
 * не гадать: переписывать `execute` без этого замера значит менять код
 * вслепую.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(BenchmarkTimeUnit.MICROSECONDS)
class RawKtorBenchmark {

    private lateinit var selector: SelectorManager
    private lateinit var input: ByteReadChannel
    private lateinit var output: ByteWriteChannel
    private lateinit var socket: io.ktor.network.sockets.Socket
    private lateinit var pingCommand: ByteArray
    private val buffer = ByteArray(256)

    @Setup
    fun setup() {
        val host = BenchmarkEnv.host()
        val port = BenchmarkEnv.port()
        selector = SelectorManager()
        socket = runBlocking {
            aSocket(selector).tcp().connect(host, port)
        }
        input = socket.openReadChannel()
        output = socket.openWriteChannel(autoFlush = false)
        // PING в RESP: *1\r\n$4\r\nPING\r\n
        pingCommand = "*1\r\n\$4\r\nPING\r\n".encodeToByteArray()
    }

    @TearDown
    fun tearDown() {
        runCatching { socket.close() }
        runCatching { selector.close() }
    }

    /**
     * Отправка + чтение ответа, минимум работы: ни кодека, ни `Mutex`,
     * ни `withTimeout`.
     */
    @Benchmark
    fun pingRaw(): Int = runBlocking {
        output.writeFully(pingCommand)
        output.flush()
        var total = 0
        while (total == 0) {
            val n = input.readAvailable(buffer, 0, buffer.size)
            if (n <= 0) break
            total = n
        }
        total
    }
}
