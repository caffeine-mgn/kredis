package pw.binom.db.kredis.client

/**
 * Фасад команд над одним соединением.
 *
 * Группы держат одну и ту же ссылку на соединение: параллельный вызов двух
 * команд на одном соединении НЕ поддерживается (RESP не различает ответы),
 * это забота пула. Фасад не притворяется потокобезопасным — он
 * однопользовательский.
 */
class RedisCommands(val connection: RedisConnection) {

    val keys: RedisKeys = RedisKeys(connection)
    val strings: RedisStrings = RedisStrings(connection)
    val hashes: RedisHashes = RedisHashes(connection)
    val lists: RedisLists = RedisLists(connection)
    val sets: RedisSets = RedisSets(connection)
    val sortedSets: RedisSortedSets = RedisSortedSets(connection)

    /** `PING`. */
    suspend fun ping(): Boolean =
        connection.execute("PING").requireString("PING") == "PONG"

    /** `ECHO`. */
    suspend fun echo(message: String): String =
        connection.execute("ECHO", message).requireString("ECHO")

    /** `DBSIZE`. */
    suspend fun size(): Long =
        connection.execute("DBSIZE").requireLong("DBSIZE")

    /** `FLUSHDB` — только с явным подтверждением [confirm] = true. */
    suspend fun flushDatabase(confirm: Boolean = false) {
        require(confirm) { "FLUSHDB требует confirm = true: команда стирает текущую базу" }
        connection.execute("FLUSHDB").requireStatusOk("FLUSHDB")
    }

    /**
     * `INFO` как `Map` секций: `"server"` → набор ключ-значение.
     *
     * Имена секций и ключей приводятся к нижнему регистру. Без [section]
     * сервер отдаёт все секции сразу.
     */
    suspend fun info(section: String? = null): Map<String, Map<String, String>> {
        val response = if (section == null) {
            connection.execute("INFO")
        } else {
            connection.execute("INFO", section)
        }
        return parseInfo(response.requireString("INFO"))
    }
}

private fun parseInfo(text: String): Map<String, Map<String, String>> {
    val result = LinkedHashMap<String, MutableMap<String, String>>()
    var current: MutableMap<String, String>? = null

    for (rawLine in text.split('\n')) {
        val line = rawLine.trimEnd('\r')
        if (line.isEmpty()) continue

        if (line.startsWith("# ")) {
            val name = line.substring(2).trim().lowercase()
            current = result.getOrPut(name) { LinkedHashMap() }
            continue
        }

        val separator = line.indexOf(':')
        if (separator <= 0) continue
        val key = line.substring(0, separator).trim().lowercase()
        val value = line.substring(separator + 1)
        current?.put(key, value)
    }

    return result.mapValues { (_, value) -> value.toMap() }
}
