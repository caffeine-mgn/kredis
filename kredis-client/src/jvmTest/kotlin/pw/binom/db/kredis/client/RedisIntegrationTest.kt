package pw.binom.db.kredis.client

import pw.binom.db.kredis.core.RedisCommandException
import pw.binom.db.kredis.core.RespValue
import pw.binom.db.kredis.core.stringOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

/*
 * Интеграция с живым сервером, поднятым Testcontainers.
 *
 * Тесты лежат в `jvmTest`, но проверяют `commonMain` — код, который
 * компилируется и в нативные таргеты. JVM здесь только исполнитель.
 *
 * ## Гейт
 *
 * `-Dkredis.integration=true` — выключатель на случай машины без контейнеров
 * (CI без Docker, чужой ноутбук). По умолчанию контейнер поднимается сам:
 * без внешнего `podman-compose` и без угадывания портов.
 *
 * Проверка ВНУТРИ тела, а не `@EnabledIfSystemProperty`: на `kotlin.test.Test`
 * условие на классе даёт SKIPPED даже при `true` (проверено — 5 тестов).
 */
class RedisIntegrationTest {

    private val endpoint get() = RedisContainers.redis
    private val host get() = endpoint.host
    private val port get() = endpoint.port

    @Test
    fun ping() {
        assumeIntegrationEnabled()
        runBlockingTest {
            val cfg = RedisConfig(RedisAddress(host, port), useResp3 = false)
            openRedisConnection(cfg).use { c ->
                assertEquals(RespValue.SimpleString("PONG"), c.execute("PING"))
            }
        }
    }

    @Test
    fun hello3GivesVersion() {
        assumeIntegrationEnabled()
        runBlockingTest {
            val cfg = RedisConfig(RedisAddress(host, port))
            openRedisConnection(cfg).use { c ->
                assertNotNull(c.serverVersion, "HELLO 3 должен отдать version")
            }
        }
    }

    @Test
    fun unknownCommandGivesRedisCommandException() {
        assumeIntegrationEnabled()
        runBlockingTest {
            val cfg = RedisConfig(RedisAddress(host, port), useResp3 = false)
            openRedisConnection(cfg).use { c ->
                val error = assertFailsWith<RedisCommandException> {
                    c.execute("NOSUCHCOMMAND")
                }
                assertEquals("ERR", error.code)
            }
        }
    }

    /** Живой сокет: SET → GET → DEL. */
    @Test
    fun setGetDelOverLiveSocket() {
        assumeIntegrationEnabled()
        runBlockingTest {
            val cfg = RedisConfig(RedisAddress(host, port), useResp3 = false)
            openRedisConnection(cfg).use { c ->
                val key = "kredis:it:${kotlin.random.Random.nextLong()}"
                assertEquals(RespValue.SimpleString("OK"), c.execute("SET", key, "value"))
                assertEquals(
                    "value",
                    (c.execute("GET", key) as RespValue.BulkString).bytes.decodeToString(),
                )
                assertEquals(1L, (c.execute("DEL", key) as RespValue.Integer).value)
                assertEquals(RespValue.Null, c.execute("GET", key))
            }
        }
    }

    /** Бинарная безопасность: значение с `\0` и `\r\n` переживает путь через сокет. */
    @Test
    fun binaryValueSurvivesRoundTrip() {
        assumeIntegrationEnabled()
        runBlockingTest {
            val cfg = RedisConfig(RedisAddress(host, port), useResp3 = false)
            openRedisConnection(cfg).use { c ->
                val key = "kredis:it:bin:${kotlin.random.Random.nextLong()}"
                val payload = byteArrayOf(0, 13, 10, 65, -1, 0, 66)
                assertEquals(
                    RespValue.SimpleString("OK"),
                    c.execute(listOf("SET".encodeToByteArray(), key.encodeToByteArray(), payload)),
                )
                val got = c.execute("GET", key) as RespValue.BulkString
                assertEquals(true, got.bytes.contentEquals(payload), "payload повреждён")
                c.execute("DEL", key)
            }
        }
    }
}

/*
 * Второй сервер: Valkey. Форк Redis с тем же RESP — клиент обязан работать
 * без единой правки. Проверяется отдельным тестом, а не «на глазок»:
 * контейнер поднимается здесь же и проходит по тому же пути, что Redis.
 */
class ValkeyIntegrationTest {

    private val endpoint get() = RedisContainers.valkey

    @Test
    fun sameProtocolOnValkey() {
        assumeIntegrationEnabled()
        runBlockingTest {
            val cfg = RedisConfig(RedisAddress(endpoint.host, endpoint.port), useResp3 = true)
            openRedisConnection(cfg).use { c ->
                assertEquals(RespValue.SimpleString("PONG"), c.execute("PING"))
                val key = "kredis:it:valkey:${kotlin.random.Random.nextLong()}"
                c.execute("SET", key, "from-valkey")
                assertEquals("from-valkey", c.execute("GET", key).stringOrNull)
                c.execute("DEL", key)
            }
        }
    }

    /** Тип сервера в INFO: `valkey_version` есть только у Valkey. */
    @Test
    fun serverIsActuallyValkey() {
        assumeIntegrationEnabled()
        val info = RedisContainers.valkey.rawCommand("INFO", "server")
        assertEquals(
            true,
            info.contains("valkey_version"),
            "поднялся не Valkey: ${info.take(200)}",
        )
    }
}
