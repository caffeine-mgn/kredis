package pw.binom.db.kredis.core

/**
 * Одно значение протокола RESP.
 *
 * REDIS и VALKEY говорят на одном протоколе; форки (KeyDB, Dragonfly,
 * AWS ElastiCache, Redis-compatible прокси) тоже. Поэтому моделируется
 * ПРОТОКОЛ, а не конкретный сервер.
 *
 * ## Почему массив байт, а не String
 *
 * Redis — бинарно безопасный. Ключ, значение, поле хеша могут содержать
 * `\r\n`, нулевой байт, любой валидный UTF-8 и невалидный тоже. Если
 * положить `String`, то `GET` бинарного значения будет падать или портить
 * данные. Поэтому полезная нагрузка — `ByteArray`, а `String` — удобная
 * обёртка на стороне вызывающего (см. `RespValue.asStringOrNull`).
 */
sealed interface RespValue {
    /** `+OK\r\n`. Не бинарный: не может содержать CR и LF. */
    data class SimpleString(val value: String) : RespValue

    /** `$<len>\r\n<bytes>\r\n`. `null` — это `$-1\r\n` (RESP2) или `_\r\n` (RESP3). */
    data class BulkString(val bytes: ByteArray) : RespValue

    /**
     * `:<int>\r\n`.
     *
     * Разрядность: у RESP целое — знаковое 64-битное. `Long`, не `Int`:
     * `INCRBY` на большом счётчике иначе переполнится молча.
     */
    data class Integer(val value: Long) : RespValue

    /** `#t\r\n` / `#f\r\n` (RESP3). */
    data class BooleanValue(val value: Boolean) : RespValue

    /** `,<double>\r\n` (RESP3), включая `inf`, `-inf`, `nan`. */
    data class DoubleValue(val value: Double) : RespValue

    /** `*<n>\r\n...` (RESP2/RESP3 array). `null` — `*-1` / `_`. */
    data class ArrayValue(val items: List<RespValue>) : RespValue

    /** `~<n>\r\n...` (RESP3 set). */
    data class SetValue(val items: List<RespValue>) : RespValue

    /** `%<n>\r\n...` (RESP3 map), ключи и значения — любые значения. */
    data class MapValue(val entries: List<Pair<RespValue, RespValue>>) : RespValue

    /**
     * `_` (RESP3 null).
     *
     * Отдельный тип, а не `null` в `BulkString`: различать «нет значения» и
     * «значение-ноль» в коде команд полезно, а `RespValue?` заставляет
     * каждый вызов писать `?:`.
     */
    data object Null : RespValue

    /** `-<text>\r\n`. Ошибка сервера, а не исключение парсера. */
    data class Error(val message: String) : RespValue

    /** `(<verbatim>\r\n` (RESP3 verbatim string): первые 3 байта — формат (`txt:`/`mkd:`). */
    data class VerbatimString(val format: String, val bytes: ByteArray) : RespValue

    /** `><len>\r\n` (RESP3 push): pub/sub сообщение. */
    data class Push(val items: List<RespValue>) : RespValue

    /** `!<len>\r\n` (RESP3 blob error). */
    data class BlobError(val bytes: ByteArray) : RespValue
}

/** Группа типов «строка» для удобства команд. */
val RespValue.stringOrNull: String?
    get() = when (this) {
        is RespValue.SimpleString -> value
        is RespValue.BulkString -> bytes.decodeToString()
        is RespValue.VerbatimString -> bytes.decodeToString()
        else -> null
    }

/** Число из целого или строкового представления (INFO, TTL и т.п.). */
val RespValue.longOrNull: Long?
    get() = when (this) {
        is RespValue.Integer -> value
        is RespValue.SimpleString -> value.toLongOrNull()
        is RespValue.BulkString -> bytes.decodeToString().toLongOrNull()
        else -> null
    }
