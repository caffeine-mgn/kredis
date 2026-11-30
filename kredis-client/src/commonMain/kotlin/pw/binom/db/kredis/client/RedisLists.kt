package pw.binom.db.kredis.client

import pw.binom.db.kredis.core.RespValue

/** Списки: очереди и стеки. Индексы — с конца при отрицательных значениях. */
class RedisLists(private val connection: RedisConnection) {

    /** `LPUSH` → новая длина. */
    suspend fun pushFirst(key: String, vararg values: String): Long =
        connection.execute("LPUSH", key, *values).requireLong("LPUSH")

    /** `RPUSH` → новая длина. */
    suspend fun pushLast(key: String, vararg values: String): Long =
        connection.execute("RPUSH", key, *values).requireLong("RPUSH")

    /** `LPUSHX` — только если ключ существует. */
    suspend fun pushFirstIfExists(key: String, vararg values: String): Long =
        connection.execute("LPUSHX", key, *values).requireLong("LPUSHX")

    /** `RPUSHX` — только если ключ существует. */
    suspend fun pushLastIfExists(key: String, vararg values: String): Long =
        connection.execute("RPUSHX", key, *values).requireLong("RPUSHX")

    /** `LPOP` → `null`, если список пуст. */
    suspend fun popFirst(key: String): String? =
        connection.execute("LPOP", key).toStringOrNull("LPOP")

    /** `RPOP` → `null`, если список пуст. */
    suspend fun popLast(key: String): String? =
        connection.execute("RPOP", key).toStringOrNull("RPOP")

    /** `LRANGE`. `0, -1` — весь список. */
    suspend fun range(key: String, start: Long, stop: Long = -1): List<String> =
        connection.execute("LRANGE", key, start.toString(), stop.toString())
            .requireStringList("LRANGE")

    /** `LLEN`. */
    suspend fun size(key: String): Long =
        connection.execute("LLEN", key).requireLong("LLEN")

    /** `LINDEX` → null, если индекса нет. */
    suspend fun get(key: String, index: Long): String? =
        connection.execute("LINDEX", key, index.toString()).toStringOrNull("LINDEX")

    /** `LSET` — ошибка, если индекса нет. */
    suspend fun set(key: String, index: Long, value: String) {
        connection.execute("LSET", key, index.toString(), value).requireStatusOk("LSET")
    }

    /** `LREM` → число удалённых. */
    suspend fun remove(key: String, value: String, count: Long = 0): Long =
        connection.execute("LREM", key, count.toString(), value).requireLong("LREM")

    /** `LTRIM` — обрезать до диапазона. */
    suspend fun trim(key: String, start: Long, stop: Long) {
        connection.execute("LTRIM", key, start.toString(), stop.toString()).requireStatusOk("LTRIM")
    }
}

private fun RespValue.toStringOrNull(command: String): String? =
    if (this == RespValue.Null) null else requireString(command)
