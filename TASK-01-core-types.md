# TASK-01: kredis-core — типы протокола и ошибки

## Границы заказа

Только файлы в `kredis-core/src/commonMain/kotlin/pw/binom/db/kredis/core/`.
Ничего не менять в `build.gradle.kts`, `settings.gradle.kts`, других модулях.
Не создавать `kredis-client`. Не добавлять зависимостей.

## Зачем

`kredis-core` — кодек RESP2/RESP3 без транспорта. Он не знает про сокеты,
корутины и команды. Потребители: клиент (kredis-client), тестовая заглушка
сервера, прокси, рекордер трафика, отладчик.

## 1. Файл `RespValue.kt`

Модель одного RESP-значения. Это `sealed interface`, не класс с тегом: разбор
и сериализация идут по ветке типа, а не по `when` над строкой.

```kotlin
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
```

## 2. Файл `RespException.kt`

Три разных класса, а не один: политика ретраев у них разная.

```kotlin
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
```

## Требования к качеству

- `resp`-файлы без `TODO()`, без `println`, без `System.*`.
- `ByteArray` в `data class` сравнивается по ссылке — это известная
  особенность. Не переопределять `equals` вручную (в Kotlin 2.4 есть
  `@JvmRecord`-подобная генерация, но она не для common). Вместо этого в
  тестах сравнивать через `contentEquals`, а в KDoc `BulkString` уже
  написано, что содержимое бинарное.
- Ни одного предупреждения компилятора: `explicitApi()` не включаем, но
  модификаторы `public` писать не нужно.
