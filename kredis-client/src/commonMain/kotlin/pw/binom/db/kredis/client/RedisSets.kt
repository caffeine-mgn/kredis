package pw.binom.db.kredis.client

import pw.binom.db.kredis.core.RespValue

/** Множества. */
class RedisSets(private val connection: RedisConnection) {

    /** `SADD` → число новых элементов. */
    suspend fun add(key: String, vararg members: String): Long =
        connection.execute("SADD", key, *members).requireLong("SADD")

    /** `SREM` → число удалённых элементов. */
    suspend fun remove(key: String, vararg members: String): Long =
        connection.execute("SREM", key, *members).requireLong("SREM")

    /** `SMEMBERS`. */
    suspend fun members(key: String): Set<String> =
        connection.execute("SMEMBERS", key).requireStringList("SMEMBERS").toSet()

    /** `SISMEMBER`. */
    suspend fun contains(key: String, member: String): Boolean =
        connection.execute("SISMEMBER", key, member).requireLong("SISMEMBER") == 1L

    /** `SCARD`. */
    suspend fun size(key: String): Long =
        connection.execute("SCARD", key).requireLong("SCARD")

    /** `SRANDMEMBER`; без [count] — один элемент (или пустой список). */
    suspend fun random(key: String, count: Int? = null): List<String> =
        if (count == null) {
            connection.execute("SRANDMEMBER", key).singleToString("SRANDMEMBER")
        } else {
            connection.execute("SRANDMEMBER", key, count.toString())
                .requireStringList("SRANDMEMBER")
        }

    /** `SPOP`; без [count] — один элемент (или пустой список). */
    suspend fun pop(key: String, count: Int? = null): List<String> =
        if (count == null) {
            connection.execute("SPOP", key).singleToString("SPOP")
        } else {
            connection.execute("SPOP", key, count.toString())
                .requireStringList("SPOP")
        }
}

private fun RespValue.singleToString(command: String): List<String> =
    if (this == RespValue.Null) emptyList() else listOf(requireString(command))
