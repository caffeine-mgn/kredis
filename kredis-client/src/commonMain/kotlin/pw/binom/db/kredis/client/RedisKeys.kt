package pw.binom.db.kredis.client

import pw.binom.db.kredis.core.RespProtocolException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Команды над ключом целиком: срок жизни, существование, тип, переименование.
 *
 * `Duration` вместо секунд: у вызывающего уже есть тип, и `30.seconds`
 * невозможно перепутать с `30` (секунд или миллисекунд?).
 */
class RedisKeys(private val connection: RedisConnection) {

    /** `DEL`. Возвращает число реально удалённых ключей. */
    suspend fun delete(vararg keys: String): Long =
        connection.execute("DEL", *keys).requireLong("DEL")

    /** `EXISTS`. Считает ключи, а не «да/нет»: с повторами в args считает повторы. */
    suspend fun exists(vararg keys: String): Long =
        connection.execute("EXISTS", *keys).requireLong("EXISTS")

    /** `TYPE`. `"none"` — ключа нет; `"string"`, `"list"`, `"set"`, `"zset"`, `"hash"`, `"stream"`. */
    suspend fun type(key: String): String =
        connection.execute("TYPE", key).requireString("TYPE")

    /** `TTL` как [RedisTtl]. */
    suspend fun ttl(key: String): RedisTtl =
        connection.execute("TTL", key).requireLong("TTL").toTtl { it.seconds }

    /** `PTTL` в миллисекундах, та же семантика. */
    suspend fun pttl(key: String): RedisTtl =
        connection.execute("PTTL", key).requireLong("PTTL").toTtl { it.milliseconds }

    /** `EXPIRE`. `false` — ключа нет (или условие не выполнено). */
    suspend fun expire(key: String, duration: Duration): Boolean =
        connection.execute("EXPIRE", key, duration.inWholeSeconds.toString())
            .requireLong("EXPIRE") == 1L

    /** `PEXPIRE`. */
    suspend fun pexpire(key: String, duration: Duration): Boolean =
        connection.execute("PEXPIRE", key, duration.inWholeMilliseconds.toString())
            .requireLong("PEXPIRE") == 1L

    /** `PERSIST`. `true` — срок снят. */
    suspend fun persist(key: String): Boolean =
        connection.execute("PERSIST", key).requireLong("PERSIST") == 1L

    /** `RENAME`. Ключ обязан существовать; иначе [pw.binom.db.kredis.core.RedisCommandException]. */
    suspend fun rename(key: String, newKey: String) {
        connection.execute("RENAME", key, newKey).requireStatusOk("RENAME")
    }

    /** `RENAMENX`. `false` — новый ключ уже существует. */
    suspend fun renameIfAbsent(key: String, newKey: String): Boolean =
        connection.execute("RENAMENX", key, newKey).requireLong("RENAMENX") == 1L

    /** `SCAN` одной страницей. Курсор — `String` как его отдаёт сервер (`"0"` — конец). */
    suspend fun scan(cursor: String = "0", match: String? = null, count: Int? = null): RedisScanResult {
        val args = mutableListOf("SCAN", cursor)
        match?.let {
            args += "MATCH"
            args += it
        }
        count?.let {
            args += "COUNT"
            args += it.toString()
        }
        val response = connection.execute(*args.toTypedArray()).arrayItems("SCAN")
        if (response.size != 2) {
            throw RespProtocolException("SCAN вернул ${response.size} элементов вместо 2")
        }
        return RedisScanResult(
            cursor = response[0].requireString("SCAN"),
            keys = response[1].requireStringList("SCAN"),
        )
    }

    /** `KEYS` — только для отладки: на большом keyspace блокирует сервер. */
    suspend fun keys(pattern: String = "*"): List<String> =
        connection.execute("KEYS", pattern).requireStringList("KEYS")

    private inline fun Long.toTtl(toDuration: (Long) -> Duration): RedisTtl = when (this) {
        -2L -> RedisTtl.Missing
        -1L -> RedisTtl.Persistent
        else -> RedisTtl.Expiring(toDuration(this))
    }
}

/**
 * Результат `TTL`/`PTTL`.
 *
 * Зачем не `Duration?`: `-1` (без срока) и `-2` (нет ключа) — разные ответы,
 * а `null` их склеивает. Склеивание ломает логику кеша: «без срока» — это
 * попадание в кеш без TTL, а «нет ключа» — промах.
 */
sealed interface RedisTtl {
    /** Ключа нет (`-2`). */
    data object Missing : RedisTtl

    /** Ключ есть, срока нет (`-1`). */
    data object Persistent : RedisTtl

    /** Ключ есть, осталось [remaining]. */
    data class Expiring(val remaining: Duration) : RedisTtl
}

/** Страница `SCAN`. */
data class RedisScanResult(
    /** `"0"` — обход завершён. */
    val cursor: String,
    val keys: List<String>,
)
