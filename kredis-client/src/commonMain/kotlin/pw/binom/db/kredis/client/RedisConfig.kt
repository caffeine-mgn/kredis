package pw.binom.db.kredis.client

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Настройки одного соединения.
 *
 * Никаких таймаутов «на всё»: у подключения, у команды и у закрытия разные
 * причины и разные разумные значения.
 */
data class RedisConfig(
    val address: RedisAddress,
    val credentials: RedisCredentials = RedisCredentials(),
    /** Таймаут установки TCP+TLS. */
    val connectTimeout: Duration = 10.seconds,
    /** Таймаут одной команды (запись + чтение ответа). */
    val commandTimeout: Duration = 30.seconds,
    /** Ждать ли ответа `PING` при открытии. `false` — ленивая проверка. */
    val validateOnOpen: Boolean = true,
    /** Клиентское имя в `CLIENT SETNAME` — видно в `CLIENT LIST`. */
    val clientName: String? = null,
    /**
     * Писать ли `HELLO 3` при открытии.
     *
     * RESP3 нужен для push-сообщений (pub/sub без отдельного соединения),
     * клиентского кеша и типов map/set/double. `false` — остаться на RESP2,
     * например для старого прокси или чтобы не ломать контракт тестов.
     */
    val useResp3: Boolean = true,
) {
    init {
        require(connectTimeout.isPositive()) { "connectTimeout должен быть > 0" }
        require(commandTimeout.isPositive()) { "commandTimeout должен быть > 0" }
    }
}
