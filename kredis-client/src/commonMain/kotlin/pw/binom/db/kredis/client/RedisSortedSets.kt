package pw.binom.db.kredis.client

import pw.binom.db.kredis.core.RespProtocolException
import pw.binom.db.kredis.core.RespValue

/**
 * Упорядоченные множества.
 *
 * Оценка — `Double`: в ZADD она double. Возвращать её из ZSCORE надо как
 * `Double?`, а не строкой: строка `"1.0"` и `"1"` — разные строки одного
 * числа, и сравнение ломается.
 */
class RedisSortedSets(private val connection: RedisConnection) {

    /** `ZADD` → число новых элементов. */
    suspend fun add(key: String, score: Double, member: String): Long =
        connection.execute("ZADD", key, score.toRedisArgument(), member).requireLong("ZADD")

    /** `ZADD` с набором элементов → число новых элементов. */
    suspend fun addAll(key: String, entries: Map<String, Double>): Long {
        if (entries.isEmpty()) return 0L
        val args = ArrayList<String>(2 + entries.size * 2)
        args += "ZADD"
        args += key
        for ((member, score) in entries) {
            args += score.toRedisArgument()
            args += member
        }
        return connection.execute(*args.toTypedArray()).requireLong("ZADD")
    }

    /** `ZSCORE` → null, если элемента нет. */
    suspend fun score(key: String, member: String): Double? =
        when (val value = connection.execute("ZSCORE", key, member)) {
            RespValue.Null -> null
            else -> value.requireScore("ZSCORE")
        }

    /**
     * `ZRANGE` по индексам, с оценками опционально.
     *
     * Без [withScores] сервер не отдаёт оценки, поэтому у элементов будет
     * `Double.NaN` — так видно, что значение неизвестно, а не ноль.
     */
    suspend fun range(
        key: String,
        start: Long,
        stop: Long = -1,
        withScores: Boolean = false,
    ): List<RedisScoredValue> {
        val args = mutableListOf("ZRANGE", key, start.toString(), stop.toString())
        if (withScores) args += "WITHSCORES"
        return connection.execute(*args.toTypedArray())
            .parseScoredValues("ZRANGE", withScores)
    }

    /** `ZRANGEBYSCORE`. */
    suspend fun rangeByScore(
        key: String,
        min: Double,
        max: Double,
        withScores: Boolean = false,
    ): List<RedisScoredValue> {
        val args = mutableListOf("ZRANGEBYSCORE", key, min.toRedisArgument(), max.toRedisArgument())
        if (withScores) args += "WITHSCORES"
        return connection.execute(*args.toTypedArray())
            .parseScoredValues("ZRANGEBYSCORE", withScores)
    }

    /** `ZINCRBY` → новая оценка. */
    suspend fun incrementBy(key: String, delta: Double, member: String): Double =
        connection.execute("ZINCRBY", key, delta.toRedisArgument(), member)
            .requireScore("ZINCRBY")

    /** `ZRANK` → null, если элемента нет. */
    suspend fun rank(key: String, member: String): Long? =
        when (val value = connection.execute("ZRANK", key, member)) {
            RespValue.Null -> null
            else -> value.requireLong("ZRANK")
        }

    /** `ZCARD`. */
    suspend fun size(key: String): Long =
        connection.execute("ZCARD", key).requireLong("ZCARD")

    /** `ZREM` → число удалённых. */
    suspend fun remove(key: String, vararg members: String): Long =
        connection.execute("ZREM", key, *members).requireLong("ZREM")
}

/** Элемент zset с оценкой. */
data class RedisScoredValue(val member: String, val score: Double)

private fun RespValue.parseScoredValues(command: String, withScores: Boolean): List<RedisScoredValue> {
    val items = arrayItems(command)
    if (!withScores) {
        return items.map { RedisScoredValue(it.requireString(command), Double.NaN) }
    }
    if (items.isEmpty()) return emptyList()

    val nested = items.all { it is RespValue.ArrayValue || it is RespValue.SetValue }
    if (nested) {
        return items.map { pair ->
            val pairItems = pair.arrayItems(command)
            if (pairItems.size != 2) {
                throw RespProtocolException("$command вернул пару из ${pairItems.size} элементов вместо 2")
            }
            RedisScoredValue(
                member = pairItems[0].requireString(command),
                score = pairItems[1].requireScore(command),
            )
        }
    }

    if (items.size % 2 != 0) {
        throw RespProtocolException("$command вернул нечётное число элементов: ${items.size}")
    }
    return items.chunked(2).map { pair ->
        RedisScoredValue(
            member = pair[0].requireString(command),
            score = pair[1].requireScore(command),
        )
    }
}

private fun RespValue.requireScore(command: String): Double = when (this) {
    is RespValue.DoubleValue -> value
    is RespValue.Integer -> value.toDouble()
    is RespValue.BulkString -> bytes.decodeToString().parseScore(command)
    is RespValue.SimpleString -> value.parseScore(command)
    else -> throw RespProtocolException("$command вернул не число")
}

private fun String.parseScore(command: String): Double = when (this) {
    "inf", "+inf", "Infinity" -> Double.POSITIVE_INFINITY
    "-inf", "-Infinity" -> Double.NEGATIVE_INFINITY
    "nan", "NaN" -> Double.NaN
    else -> toDoubleOrNull() ?: throw RespProtocolException("$command вернул не число: $this")
}

private fun Double.toRedisArgument(): String = when {
    this == Double.POSITIVE_INFINITY -> "+inf"
    this == Double.NEGATIVE_INFINITY -> "-inf"
    else -> toString()
}
