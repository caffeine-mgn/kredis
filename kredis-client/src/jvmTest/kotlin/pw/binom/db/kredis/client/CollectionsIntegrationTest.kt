package pw.binom.db.kredis.client

import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/*
 * Интеграция с живым сервером для коллекций (TASK-04, часть 2).
 *
 * Гейт — `org.junit.Assume` внутри тела теста, как в
 * `StringsAndKeysIntegrationTest`: условие на классе с `kotlin.test.Test`
 * даёт SKIPPED даже при `-Dkredis.integration=true`.
 */
class CollectionsIntegrationTest {

    private val host = System.getProperty("kredis.host", "127.0.0.1")
    private val port = System.getProperty("kredis.port", "6379").toInt()

    @Test
    fun hashesResp2() = integration { hashes(resp2Config()) }

    @Test
    fun hashesResp3() = integration { hashes(resp3Config()) }

    @Test
    fun lists() = integration {
        openRedisConnection(resp2Config()).use { c ->
            val lists = RedisLists(c)
            val keys = RedisKeys(c)
            val key = uniqueKey("lists:list")
            val trimKey = uniqueKey("lists:trim")

            try {
                assertEquals(1L, lists.pushLast(key, "a"))
                assertEquals(2L, lists.pushLast(key, "b"))
                assertEquals(3L, lists.pushFirst(key, "z"))
                assertEquals(listOf("z", "a", "b"), lists.range(key, 0, -1))
                assertEquals(3L, lists.size(key))
                assertEquals("z", lists.get(key, 0))
                assertNull(lists.get(key, 99))

                lists.set(key, 0, "Z")
                assertEquals("Z", lists.get(key, 0))
                assertEquals(listOf("Z", "a", "b"), lists.range(key, 0, -1))

                assertEquals(1L, lists.remove(key, "a"))
                assertEquals(listOf("Z", "b"), lists.range(key, 0, -1))

                assertEquals(3L, lists.pushLast(trimKey, "a", "b", "c"))
                lists.trim(trimKey, 1, 2)
                assertEquals(listOf("b", "c"), lists.range(trimKey, 0, -1))

                assertEquals("b", lists.popLast(key))
                assertEquals("Z", lists.popFirst(key))
                assertNull(lists.popFirst(key))
                assertNull(lists.popLast(key))

                assertEquals(0L, lists.pushFirstIfExists("$key:missing", "x"))
                assertEquals(0L, lists.pushLastIfExists("$key:missing", "x"))
                assertEquals(0L, keys.exists("$key:missing"))

                assertEquals(1L, lists.pushLast(key, "again"))
                assertEquals(2L, lists.pushLastIfExists(key, "more"))
            } finally {
                keys.delete(key, trimKey, "$key:missing")
            }
        }
    }

    @Test
    fun sets() = integration {
        openRedisConnection(resp2Config()).use { c ->
            val sets = RedisSets(c)
            val keys = RedisKeys(c)
            val key = uniqueKey("sets:set")

            try {
                assertEquals(3L, sets.add(key, "a", "b", "c"))
                assertEquals(1L, sets.add(key, "b", "d"), "SADD считает только новые элементы")
                assertEquals(4L, sets.size(key))
                assertTrue(sets.contains(key, "a"))
                assertFalse(sets.contains(key, "z"))
                assertEquals(setOf("a", "b", "c", "d"), sets.members(key))

                assertEquals(1, sets.random(key).size)
                val two = sets.random(key, 2)
                assertEquals(2, two.size)
                assertTrue(setOf("a", "b", "c", "d").containsAll(two))

                assertEquals(2L, sets.remove(key, "a", "b"))
                assertEquals(setOf("c", "d"), sets.members(key))
                assertEquals(2L, sets.size(key))

                assertEquals(1, sets.pop(key).size)
                assertEquals(1, sets.size(key))
                assertEquals(1, sets.pop(key, 5).size)
                assertEquals(0L, sets.size(key))
            } finally {
                keys.delete(key)
            }
        }
    }

    @Test
    fun sortedSets() = integration {
        openRedisConnection(resp2Config()).use { c ->
            val sortedSets = RedisSortedSets(c)
            val keys = RedisKeys(c)
            val key = uniqueKey("zsets:zset")

            try {
                assertEquals(2L, sortedSets.addAll(key, mapOf("a" to 1.0, "b" to 2.0)))
                assertEquals(1L, sortedSets.add(key, 3.0, "c"))
                assertEquals(3L, sortedSets.size(key))

                assertEquals(3.0, sortedSets.score(key, "c"))
                assertNull(sortedSets.score(key, "missing"))
                assertEquals(2L, sortedSets.rank(key, "c"))
                assertNull(sortedSets.rank(key, "missing"))

                assertEquals(
                    listOf(
                        RedisScoredValue("a", 1.0),
                        RedisScoredValue("b", 2.0),
                        RedisScoredValue("c", 3.0),
                    ),
                    sortedSets.range(key, 0, -1, withScores = true),
                )

                val withoutScores = sortedSets.range(key, 0, -1)
                assertEquals(listOf("a", "b", "c"), withoutScores.map { it.member })
                assertTrue(withoutScores.all { it.score.isNaN() })

                assertEquals(
                    listOf(RedisScoredValue("b", 2.0), RedisScoredValue("c", 3.0)),
                    sortedSets.rangeByScore(key, 2.0, 3.0, withScores = true),
                )

                assertEquals(3.5, sortedSets.incrementBy(key, 0.5, "c"))
                assertEquals(3.5, sortedSets.score(key, "c"))

                assertEquals(1L, sortedSets.remove(key, "a"))
                assertEquals(2L, sortedSets.size(key))
                assertEquals(listOf("b", "c"), sortedSets.range(key, 0, -1).map { it.member })
            } finally {
                keys.delete(key)
            }
        }
    }

    private suspend fun hashes(config: RedisConfig) {
        openRedisConnection(config).use { c ->
            val hashes = RedisHashes(c)
            val keys = RedisKeys(c)
            val key = uniqueKey("hashes:hash")

            try {
                assertEquals(3L, hashes.setAll(key, mapOf("a" to "1", "b" to "2", "c" to "3")))
                assertEquals(1L, hashes.set(key, "d", "4"))

                assertEquals(
                    mapOf("a" to "1", "b" to "2", "c" to "3", "d" to "4"),
                    hashes.entries(key),
                )
                assertTrue(hashes.entries("$key:missing").isEmpty())

                assertEquals("2", hashes.get(key, "b"))
                assertNull(hashes.get(key, "missing"))
                assertEquals(listOf("1", null, "3"), hashes.getAll(key, "a", "missing", "c"))

                assertTrue(hashes.exists(key, "a"))
                assertFalse(hashes.exists(key, "missing"))

                assertEquals(5L, hashes.incrementBy(key, "counter", 5))
                assertEquals(7L, hashes.incrementBy(key, "counter", 2))

                assertEquals(setOf("a", "b", "c", "d", "counter"), hashes.fields(key).toSet())
                assertEquals(setOf("1", "2", "3", "4", "7"), hashes.values(key).toSet())
                assertEquals(5L, hashes.size(key))

                assertEquals(2L, hashes.delete(key, "a", "b", "missing"))
                assertEquals(3L, hashes.size(key))
                assertEquals(
                    mapOf("c" to "3", "d" to "4", "counter" to "7"),
                    hashes.entries(key),
                )
            } finally {
                keys.delete(key, "$key:missing")
            }
        }
    }

    private fun resp2Config() = RedisConfig(RedisAddress(host, port), useResp3 = false)

    private fun resp3Config() = RedisConfig(RedisAddress(host, port), useResp3 = true)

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
