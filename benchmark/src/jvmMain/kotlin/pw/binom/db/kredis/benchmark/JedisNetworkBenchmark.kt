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
import redis.clients.jedis.Jedis
import redis.clients.jedis.JedisPool

/**
 * Эталон: Jedis — самый распространённый JVM-клиент Redis.
 *
 * ## Почему Jedis, а не Lettuce
 *
 * Сравнение должно быть честным по модели работы. Jedis — блокирующий
 * клиент «одно соединение, последовательные команды», ровно как
 * `RedisConnection` в kredis. Lettuce по умолчанию асинхронный и
 * мультиплексирующий: на таком сравнении разница была бы в архитектуре,
 * а не в качестве кода. Lettuce — отдельный замер, если понадобится.
 *
 * ## Те же команды, тот же сервер, то же соединение
 *
 * Набор команд совпадает с `KredisNetworkBenchmark` один в один (`SET`,
 * `GET`, `PING`), чтобы числа можно было ставить рядом в таблицу.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(BenchmarkTimeUnit.MICROSECONDS)
class JedisNetworkBenchmark {

    private lateinit var pool: JedisPool
    private lateinit var jedis: Jedis
    private lateinit var key: String

    @Setup
    fun setup() {
        val host = BenchmarkEnv.host()
        val port = BenchmarkEnv.port()
        pool = JedisPool(host, port)
        jedis = pool.resource
        key = "benchmark:jedis:${System.nanoTime()}"
        jedis.set(key, "value")
    }

    @TearDown
    fun tearDown() {
        runCatching { jedis.del(key) }
        runCatching { jedis.close() }
        runCatching { pool.close() }
    }

    @Benchmark
    fun set(): Long = jedis.set(key, "value").length.toLong()

    @Benchmark
    fun get(): Int = jedis.get(key).length

    @Benchmark
    fun ping(): Boolean = jedis.ping() == "PONG"
}
