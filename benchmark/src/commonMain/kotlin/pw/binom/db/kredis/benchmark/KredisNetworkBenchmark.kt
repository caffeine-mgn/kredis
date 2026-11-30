package pw.binom.db.kredis.benchmark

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
import pw.binom.db.kredis.client.RedisAddress
import pw.binom.db.kredis.client.RedisConfig
import pw.binom.db.kredis.client.RedisConnection
import pw.binom.db.kredis.client.openRedisConnection
import pw.binom.db.kredis.core.RespValue
import pw.binom.db.kredis.core.stringOrNull

/**
 * Сетевые замеры kredis — то, что видит потребитель.
 *
 * ## Что здесь измеряется на самом деле
 *
 * `SET` и `GET` по одному соединению: один запрос в полёте, ответ прочитан,
 * следующий. Так работает реальный код, который не пулит соединения. Смысл
 * замера — накладные расходы КЛИЕНТА (кодирование команды + разбор ответа +
 * переходы корутин), а не пропускная способность сервера.
 *
 * ## Почему не конкурентная нагрузка
 *
 * Параллелизм в RESP достигается пулом соединений, и его метрика — отдельная
 * история (сколько соединений, какой профиль). Здесь важно сравнить сам
 * клиент с эталоном на одинаковом режиме: одно соединение, последовательные
 * команды. Иначе разница в архитектуре пула замажет разницу в кодеке.
 *
 * ## Сервер
 *
 * Адрес берётся из системных свойств (`-Pbenchmark.host`), по умолчанию —
 * `127.0.0.1:6379`. Сервер поднимается снаружи (Testcontainers в тестах
 * здесь не годится: JMH живёт в собственном форке и не делит с тестами
 * жизненный цикл контейнера).
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(BenchmarkTimeUnit.MICROSECONDS)
class KredisNetworkBenchmark {

    private lateinit var connection: RedisConnection
    private lateinit var key: String

    @Setup
    fun setup() {
        val host = BenchmarkEnv.host()
        val port = BenchmarkEnv.port()
        val config = RedisConfig(RedisAddress(host, port), useResp3 = false)
        connection = runBlocking { openRedisConnection(config) }
        key = "benchmark:kredis:${kotlin.time.TimeSource.Monotonic.markNow().hashCode()}"
        runBlocking { connection.execute("SET", key, "value") }
    }

    @TearDown
    fun tearDown() {
        runBlocking {
            runCatching { connection.execute("DEL", key) }
            connection.close()
        }
    }

    /** `SET` — запись 5 байт. Основная стоимость: round-trip + наш энкодер. */
    @Benchmark
    fun set(): Long = runBlocking {
        (connection.execute("SET", key, "value") as RespValue.SimpleString).value.length.toLong()
    }

    /** `GET` — чтение; здесь виден и разбор bulk-ответа. */
    @Benchmark
    fun get(): Int = runBlocking {
        connection.execute("GET", key).stringOrNull!!.length
    }

    /** `PING` — чистый round-trip без полезной нагрузки: нижняя граница клиента. */
    @Benchmark
    fun ping(): Boolean = runBlocking {
        connection.execute("PING").stringOrNull == "PONG"
    }
}
