package pw.binom.db.kredis.client

import kotlinx.coroutines.runBlocking
import pw.binom.db.kredis.core.RedisCommandException
import pw.binom.db.kredis.core.RespValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

/*
 * Интеграция с живым сервером.
 *
 * ## Почему гейт внутри тела, а не `@EnabledIfSystemProperty`
 *
 * `@EnabledIfSystemProperty` работает только на JUnit5-методах. Тесты здесь
 * помечены `kotlin.test.Test` (он же JUnit5 через kotlin-test-junit), и
 * условие на классе давало SKIPPED даже при `-Dkredis.integration=true`.
 * Проверено на прогоне: 4 теста SKIPPED при верном свойстве.
 *
 * Свойство прокидывается в форк тестовой JVM в корневом build.gradle.kts —
 * Gradle сам `-D` в тесты не передаёт.
 */
class RedisIntegrationTest {

    private val host = System.getProperty("kredis.host", "127.0.0.1")
    private val port = System.getProperty("kredis.port", "6379").toInt()

    @Test
    fun ping() {
        assumeIntegrationEnabled()
        runBlocking {
            val cfg = RedisConfig(RedisAddress(host, port), useResp3 = false)
            openRedisConnection(cfg).use { c ->
                assertEquals(RespValue.SimpleString("PONG"), c.execute("PING"))
            }
        }
    }

    @Test
    fun hello3GivesVersion() {
        assumeIntegrationEnabled()
        runBlocking {
            val cfg = RedisConfig(RedisAddress(host, port))
            openRedisConnection(cfg).use { c ->
                assertNotNull(c.serverVersion, "HELLO 3 должен отдать version")
            }
        }
    }

    @Test
    fun unknownCommandGivesRedisCommandException() {
        assumeIntegrationEnabled()
        runBlocking {
            val cfg = RedisConfig(RedisAddress(host, port), useResp3 = false)
            openRedisConnection(cfg).use { c ->
                val error = assertFailsWith<RedisCommandException> {
                    c.execute("NOSUCHCOMMAND")
                }
                assertEquals("ERR", error.code)
            }
        }
    }

    /** Живой сокет: SET → GET → DEL, включая бинарное значение. */
    @Test
    fun setGetDelOverLiveSocket() {
        assumeIntegrationEnabled()
        runBlocking {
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
        runBlocking {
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

    private fun assumeIntegrationEnabled() {
        org.junit.Assume.assumeTrue(
            "kredis.integration=true требуется для интеграционных тестов",
            System.getProperty("kredis.integration") == "true",
        )
    }
}
