package pw.binom.db.kredis.core

/** База ошибок библиотеки. */
sealed class KRedisException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Сервер вернул `-ERR ...` (или `-WRONGTYPE ...`).
 *
 * Повторять БЕССМЫСЛЕННО без изменения запроса. Хранит префикс ошибки
 * отдельно от текста: `WRONGTYPE`/`MOVED`/`ASK`/`NOAUTH` разбираются по нему.
 */
class RedisCommandException(
    /** Префикс до первого пробела: `ERR`, `WRONGTYPE`, `MOVED`, `NOAUTH`, … */
    val code: String,
    /** Остаток строки ошибки как есть. */
    val detail: String,
) : KRedisException("$code $detail") {
    override fun toString(): String = "RedisCommandException($code: $detail)"
}

/**
 * Ответ не разбирается: нарушен протокол либо пришла не та форма.
 *
 * `MOVED`/`ASK` в кластере тоже приходят ошибкой, но это нормальная
 * маршрутизация, а не порча протокола, — их обрабатывает клиент, а не вызов.
 */
class RespProtocolException(
    message: String,
    /** Сырые байты, на которых споткнулись (усечённые до 256 для лога). */
    val raw: ByteArray? = null,
    cause: Throwable? = null,
) : KRedisException(message, cause)

/**
 * Соединение порвано или закрыто. Это единственная ошибка, которую имеет
 * смысл повторять на НОВОМ соединении.
 */
class RedisConnectionException(message: String, cause: Throwable? = null) : KRedisException(message, cause)
