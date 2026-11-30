# TASK-04: kredis-client — команды

## Границы заказа

Файлы только в `kredis-client/src/commonMain/kotlin/pw/binom/db/kredis/client/`.
Зависит от TASK-03 (`RedisConnection`, `execute`). НЕ менять ядро и
`RedisConnection`. НЕ менять `build.gradle.kts`.

## Принцип: типы возврата — из протокола, а не «всё в String»

Ошибка большинства Redis-клиентов — `get(key): String?`. Redis бинарно
безопасен, и `GET` на бинарном значении такой клиент портит. Поэтому:

- **Читать** — двумя методами: `String?` (удобно) и `ByteArray?` (честно).
  Оба поверх одного `execute`, никакой конвертации в промежуточный String.
- **Записывать** — принимать и `String`, и `ByteArray`.
- **Числа** — `Long` (RESP integer 64-битный), не `Int`.
- **`null`** — только там, где протокол реально различает «нет значения»
  (`GET` на отсутствующем ключе). `DEL` возвращает 0, а не null.

## Файл `RedisKeys.kt` — ключи, TTL, тип

```kotlin
package pw.binom.db.kredis.client

import pw.binom.db.kredis.core.RespValue
import kotlin.time.Duration

/**
 * Команды над ключом целиком: срок жизни, существование, тип, переименование.
 *
 * `Duration` вместо секунд: у вызывающего уже есть тип, и `30.seconds`
 * невозможно перепутать с `30` (секунд или миллисекунд?).
 */
class RedisKeys(private val connection: RedisConnection) {

    /** `DEL`. Возвращает число реально удалённых ключей. */
    suspend fun delete(vararg keys: String): Long

    /** `EXISTS`. Считает ключи, а не «да/нет»: с повторами в args считает повторы. */
    suspend fun exists(vararg keys: String): Long

    /** `TYPE`. `"none"` — ключа нет; `"string"`, `"list"`, `"set"`, `"zset"`, `"hash"`, `"stream"`. */
    suspend fun type(key: String): String

    /**
     * `TTL` как `Duration?`.
     *
     * Три состояния протокола: `-2` ключа нет, `-1` ключ без срока,
     * `>=0` остаток. Возвращать одно `Duration?` недостаточно —
     * «нет ключа» и «без срока» различимы вызывающему.
     * Поэтому:
     */
    suspend fun ttl(key: String): RedisTtl

    /** `PTTL` в миллисекундах, та же семантика. */
    suspend fun pttl(key: String): RedisTtl

    /** `EXPIRE`. `false` — ключа нет (или условие не выполнено). */
    suspend fun expire(key: String, duration: Duration): Boolean

    /** `PEXPIRE`. */
    suspend fun pexpire(key: String, duration: Duration): Boolean

    /** `PERSIST`. `true` — срок снят. */
    suspend fun persist(key: String): Boolean

    /** `RENAME`. Ключ обязан существовать; иначе [pw.binom.db.kredis.core.RedisCommandException]. */
    suspend fun rename(key: String, newKey: String)

    /** `RENAMENX`. `false` — новый ключ уже существует. */
    suspend fun renameIfAbsent(key: String, newKey: String): Boolean

    /** `SCAN` одной страницей. Курсор — `String` как его отдаёт сервер (`"0"` — конец). */
    suspend fun scan(cursor: String = "0", match: String? = null, count: Int? = null): RedisScanResult

    /** `KEYS` — только для отладки: на большом keyspace блокирует сервер. */
    suspend fun keys(pattern: String = "*"): List<String>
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
```

## Файл `RedisStrings.kt`

```kotlin
/** Строки: самый частый тип. Всё бинарно безопасно. */
class RedisStrings(private val connection: RedisConnection) {

    /** `GET` → `String?`. Для текстовых значений; бинарные — [getBytes]. */
    suspend fun get(key: String): String?

    /** `GET` → `ByteArray?`. Возвращает содержимое как есть, без декодирования. */
    suspend fun getBytes(key: String): ByteArray?

    /** `SET`. `ttl` → `PX`, `ifExists`/`ifNotExists` → `XX`/`NX`. */
    suspend fun set(key: String, value: String, ttl: Duration? = null, condition: SetCondition = SetCondition.Always)

    /** `SET` с бинарным значением. */
    suspend fun setBytes(key: String, value: ByteArray, ttl: Duration? = null, condition: SetCondition = SetCondition.Always)

    /**
     * `SET` с `GET`: вернуть прежнее значение (или null).
     * Атомарная замена — так делается «прочитать и заменить» без гонки.
     */
    suspend fun setAndGet(key: String, value: String, ttl: Duration? = null): String?

    /** `SETNX` → `true`, если ключ был создан. */
    suspend fun setIfAbsent(key: String, value: String): Boolean

    /** `MGET`. Отсутствующие ключи — `null` в списке (порядок сохраняется). */
    suspend fun mget(vararg keys: String): List<String?>

    /** `MSET`. Пары ключ-значение. */
    suspend fun mset(vararg pairs: Pair<String, String>)

    /** `APPEND` → новая длина. */
    suspend fun append(key: String, value: String): Long

    /** `STRLEN` → длина в байтах (не в символах). */
    suspend fun length(key: String): Long

    /** `INCR` → новое значение. */
    suspend fun increment(key: String): Long

    /** `INCRBY`. */
    suspend fun incrementBy(key: String, delta: Long): Long

    /** `DECRBY`. */
    suspend fun decrementBy(key: String, delta: Long): Long

    /** `INCRBYFLOAT` → новое значение. */
    suspend fun incrementByFloat(key: String, delta: Double): Double

    /** `GETRANGE` — подстрока по БАЙТАМ (как в протоколе), не по символам. */
    suspend fun range(key: String, start: Long, end: Long = -1): String
}

/** Условие выполнения `SET`. */
enum class SetCondition { Always, IfExists, IfNotExists }
```

⚠️ `INCRBYFLOAT` в ответе отдаёт строку (bulk), а не RESP-двойное. Разбирать
через `toDouble()`; `inf` возможен.

## Файл `RedisHashes.kt`

```kotlin
/** Хеши: поля и значения. Полезно для объектов без сериализации. */
class RedisHashes(private val connection: RedisConnection) {
    /** `HSET` → число НОВЫХ полей (не всех переданных). */
    suspend fun set(key: String, field: String, value: String): Long
    suspend fun setAll(key: String, entries: Map<String, String>): Long
    /** `HGET` → `null`, если поля нет. */
    suspend fun get(key: String, field: String): String?
    /** `HMGET` — по порядку полей, отсутствующие → null. */
    suspend fun getAll(key: String, vararg fields: String): List<String?>
    /** `HGETALL` как `Map`. */
    suspend fun entries(key: String): Map<String, String>
    /** `HDEL` → число удалённых полей. */
    suspend fun delete(key: String, vararg fields: String): Long
    /** `HEXISTS`. */
    suspend fun exists(key: String, field: String): Boolean
    /** `HINCRBY`. */
    suspend fun incrementBy(key: String, field: String, delta: Long): Long
    /** `HKEYS` / `HVALS` / `HLEN`. */
    suspend fun fields(key: String): List<String>
    suspend fun values(key: String): List<String>
    suspend fun size(key: String): Long
}
```

⚠️ `entries()`: в RESP2 `HGETALL` приходит массивом, в RESP3 — мапой.
Разбирать ОБА варианта: `RespValue.ArrayValue` (парами) и
`RespValue.MapValue`.

## Файл `RedisLists.kt`

```kotlin
/** Списки: очереди и стеки. Индексы — с конца при отрицательных значениях. */
class RedisLists(private val connection: RedisConnection) {
    /** `LPUSH` / `RPUSH` → новая длина. */
    suspend fun pushFirst(key: String, vararg values: String): Long
    suspend fun pushLast(key: String, vararg values: String): Long
    /** `LPUSHX`/`RPUSHX` — только если ключ существует. */
    suspend fun pushFirstIfExists(key: String, vararg values: String): Long
    suspend fun pushLastIfExists(key: String, vararg values: String): Long
    /** `LPOP`/`RPOP` → `null`, если список пуст. */
    suspend fun popFirst(key: String): String?
    suspend fun popLast(key: String): String?
    /** `LRANGE`. `0, -1` — весь список. */
    suspend fun range(key: String, start: Long, stop: Long = -1): List<String>
    /** `LLEN`. */
    suspend fun size(key: String): Long
    /** `LINDEX` → null, если индекса нет. */
    suspend fun get(key: String, index: Long): String?
    /** `LSET` — ошибка, если индекса нет. */
    suspend fun set(key: String, index: Long, value: String)
    /** `LREM` → число удалённых. */
    suspend fun remove(key: String, value: String, count: Long = 0): Long
    /** `LTRIM` — обрезать до диапазона. */
    suspend fun trim(key: String, start: Long, stop: Long)
}
```

## Файл `RedisSets.kt` и `RedisSortedSets.kt`

```kotlin
/** Множества. */
class RedisSets(private val connection: RedisConnection) {
    suspend fun add(key: String, vararg members: String): Long      // SADD → новых
    suspend fun remove(key: String, vararg members: String): Long   // SREM
    suspend fun members(key: String): Set<String>                   // SMEMBERS
    suspend fun contains(key: String, member: String): Boolean      // SISMEMBER
    suspend fun size(key: String): Long                             // SCARD
    suspend fun random(key: String, count: Int? = null): List<String>  // SRANDMEMBER
    suspend fun pop(key: String, count: Int? = null): List<String>  // SPOP
}

/**
 * Упорядоченные множества.
 *
 * Оценка — `Double`: в ZADD она double. Возвращать её из ZSCORE надо как
 * `Double?`, а не строкой: строка `"1.0"` и `"1"` — разные строки одного
 * числа, и сравнение ломается.
 */
class RedisSortedSets(private val connection: RedisConnection) {
    /** `ZADD` → число новых элементов. */
    suspend fun add(key: String, score: Double, member: String): Long
    suspend fun addAll(key: String, entries: Map<String, Double>): Long
    /** `ZSCORE` → null, если элемента нет. */
    suspend fun score(key: String, member: String): Double?
    /** `ZRANGE` по индексам, с оценками опционально. */
    suspend fun range(key: String, start: Long, stop: Long = -1, withScores: Boolean = false): List<RedisScoredValue>
    /** `ZRANGEBYSCORE`. */
    suspend fun rangeByScore(key: String, min: Double, max: Double, withScores: Boolean = false): List<RedisScoredValue>
    /** `ZINCRBY` → новая оценка. */
    suspend fun incrementBy(key: String, delta: Double, member: String): Double
    /** `ZRANK` → null, если элемента нет. */
    suspend fun rank(key: String, member: String): Long?
    /** `ZCARD`. */
    suspend fun size(key: String): Long
    /** `ZREM` → число удалённых. */
    suspend fun remove(key: String, vararg members: String): Long
}

/** Элемент zset с оценкой. */
data class RedisScoredValue(val member: String, val score: Double)
```

## Файл `RedisCommands.kt` — всё вместе

```kotlin
/**
 * Фасад команд над одним соединением.
 *
 * Группы (`strings`, `hashes`, …) держат одну и ту же ссылку на соединение:
 * параллельный вызов двух команд на одном соединении НЕ поддерживается
 * (RESP не различает ответы), это забота пула. Фасад не притворяется
 * потокобезопасным — он однопользовательский.
 */
class RedisCommands(val connection: RedisConnection) {
    val keys: RedisKeys
    val strings: RedisStrings
    val hashes: RedisHashes
    val lists: RedisLists
    val sets: RedisSets
    val sortedSets: RedisSortedSets

    /** `PING`. */
    suspend fun ping(): Boolean

    /** `ECHO`. */
    suspend fun echo(message: String): String

    /** `DBSIZE`. */
    suspend fun size(): Long

    /** `FLUSHDB` — только с явным подтверждением [confirm] = true. */
    suspend fun flushDatabase(confirm: Boolean = false)

    /** `INFO` как `Map` секций: `"server"` → набор ключ-значение. */
    suspend fun info(section: String? = null): Map<String, Map<String, String>>
}
```

⚠️ `flushDatabase` без `confirm = true` бросает `IllegalArgumentException`:
случайный `FLUSHDB` в продакшене — это стирание базы. Защита дешёвая, а
цена ошибки — данные.

## Как разбирать ответы (обязательно)

Общий помощник, чтобы не плодить `as?`:

```kotlin
/** Список строк из массивного ответа; элементы-не-строки → null. */
internal fun RespValue.asStringList(): List<String>

/** Строгий вариант: любой не-строковый элемент — RespProtocolException. */
internal fun RespValue.requireStringList(command: String): List<String>

/** Long из ответа, с внятной ошибкой вместо ClassCastException. */
internal fun RespValue.requireLong(command: String): Long
internal fun RespValue.requireString(command: String): String
internal fun RespValue.requireStatusOk(command: String): Boolean   // "+OK"
```

Все ошибки формы — [RespProtocolException] с именем команды: «`HGETALL`
вернул не массив/мапу». `ClassCastException` из недр библиотеки — это
диагностический ад.

## Тесты

`jvmTest`, интеграция с живым сервером (`-Dkredis.integration=true`):

1. `strings`: set/get (в т.ч. бинарное значение с `\0` и `\r\n`),
   get отсутствующего → null, setIfAbsent дважды, mget с пропуском,
   increment/decrement, append, range по байтам, setAndGet.
2. `ttl`: ключ без срока → `Persistent`; после `expire` → `Expiring`;
   после `persist` → `Persistent`; отсутствующий → `Missing`.
3. `hashes`: setAll/entries round-trip, hmget с пропуском, delete,
   exists, incrementBy. **Проверить на RESP2 и RESP3** (entries идёт
   массивом и мапой соответственно).
4. `lists`: push/range/pop, trim, lset, remove, размер.
5. `sets`: add/members/contains/remove/размер.
6. `sortedSets`: add/score/range по индексам и по score, rank, incrementBy.
7. `keys`: exists/type/rename/renameIfAbsent/scan.
8. Ошибки: `get` на ключе-хеше → `RedisCommandException` с `code == "WRONGTYPE"`.
9. `flushDatabase()` без confirm → `IllegalArgumentException`.
10. **Valkey**: тот же набор прогнать против Valkey (порт из
    `-Dkredis.valkey.port`) — протокол один, поведение должно совпасть.
