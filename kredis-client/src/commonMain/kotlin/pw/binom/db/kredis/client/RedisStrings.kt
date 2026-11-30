package pw.binom.db.kredis.client

import pw.binom.db.kredis.core.RespProtocolException
import pw.binom.db.kredis.core.RespValue
import kotlin.time.Duration

/** Строки: самый частый тип. Всё бинарно безопасно. */
class RedisStrings(private val connection: RedisConnection) {

    /** `GET` → `String?`. Для текстовых значений; бинарные — [getBytes]. */
    suspend fun get(key: String): String? = when (val value = connection.execute("GET", key)) {
        RespValue.Null -> null
        else -> value.requireString("GET")
    }

    /** `GET` → `ByteArray?`. Возвращает содержимое как есть, без декодирования. */
    suspend fun getBytes(key: String): ByteArray? = when (val value = connection.execute("GET", key)) {
        RespValue.Null -> null
        is RespValue.BulkString -> value.bytes
        is RespValue.VerbatimString -> value.bytes
        else -> throw RespProtocolException("GET вернул не bulk-строку")
    }

    /** `SET`. `ttl` → `PX`, `ifExists`/`ifNotExists` → `XX`/`NX`. */
    suspend fun set(
        key: String,
        value: String,
        ttl: Duration? = null,
        condition: SetCondition = SetCondition.Always,
    ) {
        setBytes(key, value.encodeToByteArray(), ttl, condition)
    }

    /** `SET` с бинарным значением. */
    suspend fun setBytes(
        key: String,
        value: ByteArray,
        ttl: Duration? = null,
        condition: SetCondition = SetCondition.Always,
    ) {
        connection.execute(buildSetArgs(key, value, ttl, condition))
    }

    /**
     * `SET` с `GET`: вернуть прежнее значение (или null).
     * Атомарная замена — так делается «прочитать и заменить» без гонки.
     */
    suspend fun setAndGet(key: String, value: String, ttl: Duration? = null): String? {
        val args = buildSetArgs(key, value.encodeToByteArray(), ttl, SetCondition.Always)
            .toMutableList()
        args += "GET".encodeToByteArray()
        return when (val response = connection.execute(args)) {
            RespValue.Null -> null
            else -> response.requireString("SET GET")
        }
    }

    /** `SETNX` → `true`, если ключ был создан. */
    suspend fun setIfAbsent(key: String, value: String): Boolean =
        connection.execute("SETNX", key, value).requireLong("SETNX") == 1L

    /** `MGET`. Отсутствующие ключи — `null` в списке (порядок сохраняется). */
    suspend fun mget(vararg keys: String): List<String?> =
        connection.execute("MGET", *keys).arrayItems("MGET").map { item ->
            if (item == RespValue.Null) null else item.requireString("MGET")
        }

    /** `MSET`. Пары ключ-значение. */
    suspend fun mset(vararg pairs: Pair<String, String>) {
        val args = ArrayList<String>(1 + pairs.size * 2)
        args += "MSET"
        for ((key, value) in pairs) {
            args += key
            args += value
        }
        connection.execute(*args.toTypedArray()).requireStatusOk("MSET")
    }

    /** `APPEND` → новая длина. */
    suspend fun append(key: String, value: String): Long =
        connection.execute("APPEND", key, value).requireLong("APPEND")

    /** `STRLEN` → длина в байтах (не в символах). */
    suspend fun length(key: String): Long =
        connection.execute("STRLEN", key).requireLong("STRLEN")

    /** `INCR` → новое значение. */
    suspend fun increment(key: String): Long =
        connection.execute("INCR", key).requireLong("INCR")

    /** `INCRBY`. */
    suspend fun incrementBy(key: String, delta: Long): Long =
        connection.execute("INCRBY", key, delta.toString()).requireLong("INCRBY")

    /** `DECRBY`. */
    suspend fun decrementBy(key: String, delta: Long): Long =
        connection.execute("DECRBY", key, delta.toString()).requireLong("DECRBY")

    /** `INCRBYFLOAT` → новое значение. */
    suspend fun incrementByFloat(key: String, delta: Double): Double =
        connection.execute("INCRBYFLOAT", key, delta.toString())
            .requireString("INCRBYFLOAT")
            .toRedisDouble("INCRBYFLOAT")

    /** `GETRANGE` — подстрока по БАЙТАМ (как в протоколе), не по символам. */
    suspend fun range(key: String, start: Long, end: Long = -1): String =
        connection.execute("GETRANGE", key, start.toString(), end.toString())
            .requireString("GETRANGE")

    private fun buildSetArgs(
        key: String,
        value: ByteArray,
        ttl: Duration?,
        condition: SetCondition,
    ): List<ByteArray> {
        val args = mutableListOf(
            "SET".encodeToByteArray(),
            key.encodeToByteArray(),
            value,
        )
        if (ttl != null) {
            require(ttl.isPositive()) { "ttl должен быть > 0" }
            args += "PX".encodeToByteArray()
            args += ttl.inWholeMilliseconds.toString().encodeToByteArray()
        }
        when (condition) {
            SetCondition.Always -> Unit
            SetCondition.IfExists -> args += "XX".encodeToByteArray()
            SetCondition.IfNotExists -> args += "NX".encodeToByteArray()
        }
        return args
    }
}

private fun String.toRedisDouble(command: String): Double = when (this) {
    "inf", "+inf" -> Double.POSITIVE_INFINITY
    "-inf" -> Double.NEGATIVE_INFINITY
    "nan" -> Double.NaN
    else -> toDoubleOrNull()
        ?: throw RespProtocolException("$command вернул не число: $this")
}

/** Условие выполнения `SET`. */
enum class SetCondition { Always, IfExists, IfNotExists }
