package pw.binom.db.kredis.client

import kotlinx.coroutines.runBlocking
import pw.binom.db.kredis.core.RedisCommandException
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/*
 * Интеграция с живым сервером для строк и ключей (TASK-04, часть 1).
 *
 * Гейт — `org.junit.Assume` внутри тела теста, как в `RedisIntegrationTest`:
 * условие на классе с `kotlin.test.Test` даёт SKIPPED даже при
 * `-Dkredis.integration=true`.
 */
class StringsAndKeysIntegrationTest {

    private val host = System.getProperty("kredis.host", "127.0.0.1")
    private val port = System.getProperty("kredis.port", "6379").toInt()

    @Test
    fun strings() = integration {
        openRedisConnection(resp2Config()).use { c ->
            val strings = RedisStrings(c)
            val keys = RedisKeys(c)
            val base = uniqueKey("strings")
            val created = mutableListOf<String>()

            try {
                val text = "$base:text"
                created += text
                strings.set(text, "hello")
                assertEquals("hello", strings.get(text))

                val binary = "$base:binary"
                created += binary
                val payload = byteArrayOf(0, 13, 10, 65, -1, 0, 66)
                strings.setBytes(binary, payload)
                assertContentEquals(payload, strings.getBytes(binary), "бинарное значение повреждено")

                val missing = "$base:missing"
                assertNull(strings.get(missing))
                assertNull(strings.getBytes(missing))

                val nx = "$base:nx"
                created += nx
                assertTrue(strings.setIfAbsent(nx, "first"))
                assertFalse(strings.setIfAbsent(nx, "second"))
                assertEquals("first", strings.get(nx))

                val m1 = "$base:m1"
                val m2 = "$base:m2"
                created += m1
                created += m2
                strings.set(m1, "1")
                strings.set(m2, "2")
                assertEquals(listOf("1", null, "2"), strings.mget(m1, "$base:no-such-key", m2))

                val counter = "$base:counter"
                created += counter
                assertEquals(5L, strings.incrementBy(counter, 5))
                assertEquals(6L, strings.increment(counter))
                assertEquals(4L, strings.decrementBy(counter, 2))
                assertEquals(4.5, strings.incrementByFloat(counter, 0.5))

                val app = "$base:append"
                created += app
                assertEquals(5L, strings.append(app, "hello"))
                assertEquals(11L, strings.append(app, " world"))
                assertEquals("hello world", strings.get(app))
                assertEquals(11L, strings.length(app))

                val range = "$base:range"
                created += range
                strings.set(range, "Hello")
                assertEquals("ell", strings.range(range, 1, 3))
                assertEquals("llo", strings.range(range, 2))

                val replace = "$base:replace"
                created += replace
                assertNull(strings.setAndGet(replace, "first"))
                assertEquals("first", strings.setAndGet(replace, "second"))
                assertEquals("second", strings.get(replace))

                val viaMset = "$base:mset"
                created += viaMset
                strings.mset(viaMset to "x", "$base:mset2" to "y")
                created += "$base:mset2"
                assertEquals(listOf("x", "y"), strings.mget(viaMset, "$base:mset2"))

                val conditional = "$base:conditional"
                created += conditional
                strings.set(conditional, "only-if-exists", condition = SetCondition.IfExists)
                assertNull(strings.get(conditional), "XX не должен создавать ключ")
                strings.set(conditional, "created", condition = SetCondition.IfNotExists)
                strings.set(conditional, "ignored", condition = SetCondition.IfNotExists)
                assertEquals("created", strings.get(conditional))

                val withTtl = "$base:with-ttl"
                created += withTtl
                strings.set(withTtl, "temporary", ttl = 100.seconds)
                assertTrue(keys.ttl(withTtl) is RedisTtl.Expiring)
            } finally {
                keys.delete(*created.toTypedArray())
            }
        }
    }

    @Test
    fun ttl() = integration {
        openRedisConnection(resp2Config()).use { c ->
            val keys = RedisKeys(c)
            val base = uniqueKey("ttl")
            val persistent = "$base:persistent"
            val missing = "$base:missing"

            try {
                c.execute("SET", persistent, "v")
                assertEquals(RedisTtl.Persistent, keys.ttl(persistent))

                assertTrue(keys.expire(persistent, 100.seconds))
                val remaining = keys.ttl(persistent)
                assertTrue(remaining is RedisTtl.Expiring, "после EXPIRE ожидался Expiring: $remaining")
                assertTrue(remaining.remaining > Duration.ZERO)

                val pttl = keys.pttl(persistent)
                assertTrue(pttl is RedisTtl.Expiring, "после EXPIRE ожидался Expiring из PTTL: $pttl")
                assertTrue(pttl.remaining > Duration.ZERO)

                assertTrue(keys.persist(persistent))
                assertEquals(RedisTtl.Persistent, keys.ttl(persistent))

                assertEquals(RedisTtl.Missing, keys.ttl(missing))
                assertEquals(RedisTtl.Missing, keys.pttl(missing))
            } finally {
                keys.delete(persistent)
            }
        }
    }

    @Test
    fun keys() = integration {
        openRedisConnection(resp2Config()).use { c ->
            val keys = RedisKeys(c)
            val strings = RedisStrings(c)
            val base = uniqueKey("keys")
            val created = mutableListOf<String>()

            try {
                val a = "$base:a"
                val b = "$base:b"
                created += a
                created += b
                strings.set(a, "1")
                strings.set(b, "2")

                assertEquals(2L, keys.exists(a, b))
                assertEquals(2L, keys.exists(a, a), "EXISTS считает повторы")
                assertEquals("string", keys.type(a))
                assertEquals("none", keys.type("$base:none"))

                val renamed = "$base:renamed"
                created += renamed
                keys.rename(a, renamed)
                assertEquals(0L, keys.exists(a))
                assertEquals("1", strings.get(renamed))

                val moved = "$base:moved"
                created += moved
                assertTrue(keys.renameIfAbsent(b, moved))
                assertEquals(0L, keys.exists(b))
                assertEquals("2", strings.get(moved))

                val occupied = "$base:occupied"
                created += occupied
                strings.set(occupied, "taken")
                assertFalse(keys.renameIfAbsent(moved, occupied))
                assertEquals("2", strings.get(moved))
                assertEquals("taken", strings.get(occupied))

                val scanKeys = (1..5).map { "$base:scan:$it" }
                created += scanKeys
                scanKeys.forEach { strings.set(it, "v") }

                val found = mutableSetOf<String>()
                var cursor = "0"
                do {
                    val page = keys.scan(cursor, match = "$base:scan:*", count = 2)
                    found += page.keys
                    cursor = page.cursor
                } while (cursor != "0")
                assertEquals(scanKeys.toSet(), found)
            } finally {
                keys.delete(*created.toTypedArray())
            }
        }
    }

    @Test
    fun getOnWrongTypeGivesWrongtype() = integration {
        openRedisConnection(resp2Config()).use { c ->
            val keys = RedisKeys(c)
            val strings = RedisStrings(c)
            val hash = uniqueKey("wrongtype")

            try {
                c.execute("HSET", hash, "field", "value")
                val error = assertFailsWith<RedisCommandException> {
                    strings.get(hash)
                }
                assertEquals("WRONGTYPE", error.code)
            } finally {
                keys.delete(hash)
            }
        }
    }

    @Test
    fun flushDatabaseWithoutConfirmThrows() = integration {
        openRedisConnection(resp2Config()).use { c ->
            val keys = RedisKeys(c)
            val strings = RedisStrings(c)
            val commands = RedisCommands(c)
            val key = uniqueKey("flush-guard")

            try {
                strings.set(key, "keep")
                assertFailsWith<IllegalArgumentException> { commands.flushDatabase() }
                assertFailsWith<IllegalArgumentException> { commands.flushDatabase(confirm = false) }
                assertEquals("keep", strings.get(key), "защита не должна отправлять FLUSHDB")
            } finally {
                keys.delete(key)
            }
        }
    }

    private fun resp2Config() = RedisConfig(RedisAddress(host, port), useResp3 = false)

    private fun uniqueKey(scope: String) = "kredis:it:$scope:${Random.nextLong()}"

    private fun integration(block: suspend () -> Unit) {
        assumeIntegrationEnabled()
        runBlocking { block() }
    }

    private fun assumeIntegrationEnabled() {
        org.junit.Assume.assumeTrue(
            "kredis.integration=true требуется для интеграционных тестов",
            System.getProperty("kredis.integration") == "true",
        )
    }
}
