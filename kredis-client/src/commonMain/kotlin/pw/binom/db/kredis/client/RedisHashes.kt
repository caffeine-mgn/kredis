package pw.binom.db.kredis.client

import pw.binom.db.kredis.core.RespProtocolException
import pw.binom.db.kredis.core.RespValue

/** Хеши: поля и значения. Полезно для объектов без сериализации. */
class RedisHashes(private val connection: RedisConnection) {

    /** `HSET` → число НОВЫХ полей (не всех переданных). */
    suspend fun set(key: String, field: String, value: String): Long =
        connection.execute("HSET", key, field, value).requireLong("HSET")

    /** `HSET` с набором полей → число НОВЫХ полей. */
    suspend fun setAll(key: String, entries: Map<String, String>): Long {
        if (entries.isEmpty()) return 0L
        val args = ArrayList<String>(2 + entries.size * 2)
        args += "HSET"
        args += key
        for ((field, value) in entries) {
            args += field
            args += value
        }
        return connection.execute(*args.toTypedArray()).requireLong("HSET")
    }

    /** `HGET` → `null`, если поля нет. */
    suspend fun get(key: String, field: String): String? =
        when (val value = connection.execute("HGET", key, field)) {
            RespValue.Null -> null
            else -> value.requireString("HGET")
        }

    /** `HMGET` — по порядку полей, отсутствующие → null. */
    suspend fun getAll(key: String, vararg fields: String): List<String?> =
        connection.execute("HMGET", key, *fields).arrayItems("HMGET").map { item ->
            if (item == RespValue.Null) null else item.requireString("HMGET")
        }

    /**
     * `HGETALL` как `Map`.
     *
     * В RESP2 ответ приходит массивом `[field, value, ...]`, в RESP3 — мапой.
     * Разбираются оба варианта.
     */
    suspend fun entries(key: String): Map<String, String> =
        when (val value = connection.execute("HGETALL", key)) {
            is RespValue.ArrayValue -> value.items.toFieldMap("HGETALL")
            is RespValue.MapValue -> {
                val result = LinkedHashMap<String, String>(value.entries.size)
                for ((field, item) in value.entries) {
                    result[field.requireString("HGETALL")] = item.requireString("HGETALL")
                }
                result
            }

            else -> throw RespProtocolException(
                "HGETALL вернул не массив/мапу: ${value.describeForCommand()}",
            )
        }

    /** `HDEL` → число удалённых полей. */
    suspend fun delete(key: String, vararg fields: String): Long =
        connection.execute("HDEL", key, *fields).requireLong("HDEL")

    /** `HEXISTS`. */
    suspend fun exists(key: String, field: String): Boolean =
        connection.execute("HEXISTS", key, field).requireLong("HEXISTS") == 1L

    /** `HINCRBY`. */
    suspend fun incrementBy(key: String, field: String, delta: Long): Long =
        connection.execute("HINCRBY", key, field, delta.toString()).requireLong("HINCRBY")

    /** `HKEYS`. */
    suspend fun fields(key: String): List<String> =
        connection.execute("HKEYS", key).requireStringList("HKEYS")

    /** `HVALS`. */
    suspend fun values(key: String): List<String> =
        connection.execute("HVALS", key).requireStringList("HVALS")

    /** `HLEN`. */
    suspend fun size(key: String): Long =
        connection.execute("HLEN", key).requireLong("HLEN")

    private fun List<RespValue>.toFieldMap(command: String): Map<String, String> {
        if (size % 2 != 0) {
            throw RespProtocolException("$command вернул нечётное число элементов: $size")
        }
        val result = LinkedHashMap<String, String>(size / 2)
        var index = 0
        while (index < size) {
            result[this[index].requireString(command)] = this[index + 1].requireString(command)
            index += 2
        }
        return result
    }
}

private fun RespValue.describeForCommand(): String = when (this) {
    is RespValue.SimpleString -> "SimpleString"
    is RespValue.BulkString -> "BulkString"
    is RespValue.Integer -> "Integer"
    is RespValue.BooleanValue -> "BooleanValue"
    is RespValue.DoubleValue -> "DoubleValue"
    is RespValue.ArrayValue -> "ArrayValue"
    is RespValue.SetValue -> "SetValue"
    is RespValue.MapValue -> "MapValue"
    RespValue.Null -> "Null"
    is RespValue.Error -> "Error"
    is RespValue.VerbatimString -> "VerbatimString"
    is RespValue.Push -> "Push"
    is RespValue.BlobError -> "BlobError"
}
