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
}
