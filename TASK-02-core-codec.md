# TASK-02: kredis-core — кодек RESP2/RESP3 (инкрементальный парсер + сериализатор)

## Границы заказа

Только файлы в `kredis-core/src/commonMain/kotlin/pw/binom/db/kredis/core/`
и тесты в `kredis-core/src/commonTest/kotlin/pw/binom/db/kredis/core/`.
Зависит от TASK-01 (`RespValue`, `KRedisException`). Ничего не менять в
`build.gradle.kts`. НЕ добавлять зависимостей (ни kotlinx-io, ни coroutines).

## Почему кодек отдельный от транспорта

Сокет отдаёт байты кусками произвольной длины: `+OK\r\n` может прийти как
`+O`, потом `K\r\n`. Значит парсер ОБЯЗАН быть инкрементальным: сохранять
состояние между вызовами и не терять уже разобранный прогресс. Парсер,
который «работает, если весь ответ в буфере», — это парсер, который падает
на первом же большом `GET`.

Второе требование: **не быть квадратичным**. Нельзя при каждом `feed`
начинать разбор с начала буфера: значение на 10 МБ, приходящее по 4 КБ,
даст 2500 повторных проходов. Разбор идёт с сохранённой позиции.

## 1. `RespDecoder` — инкрементальный разбор

```kotlin
package pw.binom.db.kredis.core

/**
 * Инкрементальный разбор потока RESP.
 *
 * ## Контракт
 *
 * ```
 * decoder.feed(bytes)          // можно звать сколько угодно раз
 * while (true) {
 *     val v = decoder.next() ?: break   // null = данных пока не хватает
 *     handle(v)
 * }
 * ```
 *
 * `next()` либо возвращает ЦЕЛОЕ значение и сдвигает позицию, либо
 * возвращает null, не сдвигая ничего. Частично разобранное значение
 * сохраняется внутри: следующий `feed` продолжит с того же места.
 *
 * ## Пределы
 *
 * Битые или враждебные данные не должны съесть память. Поэтому лимиты на
 * длину строки, размер bulk и число элементов агрегата; превышение —
 * [RespProtocolException], а не OOM.
 *
 * ## Ответственность вызывающего
 *
 * `RespDecoder` не знает про ошибки-ответы. `-ERR ...` он отдаёт как
 * [RespValue.Error], решение — за слоем команд.
 */
class RespDecoder(
    /** Максимальная длина заголовочной строки (`+`, `:`, `,`, `#`, `-`). */
    private val maxLineLength: Int = 64 * 1024,
    /** Максимальный размер одного bulk-значения. */
    private val maxBulkLength: Int = 512 * 1024 * 1024,
    /** Максимальное число элементов одного агрегата (массив/сет/мапа/push). */
    private val maxAggregateElements: Int = 1_000_000,
) {
    /** Добавить байты в буфер разбора. Копирует: вызывающий может переиспользовать свой массив. */
    fun feed(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size)

    /** Следующее целое значение или null, если данных не хватает. */
    fun next(): RespValue?

    /** Сколько байт лежит в буфере неразобранными (диагностика утечек памяти). */
    val bufferedBytes: Int

    /** Сбросить состояние. Соединение умерло — недоразобранный хвост бессмысленен. */
    fun reset()
}
```

### Формат RESP, который обязан разбираться

Тип определяется первым байтом. CRLF = `\r\n`, ровно два байта.

| Байт | Тип | Формат |
|---|---|---|
| `+` | simple string | `+<line>\r\n` |
| `-` | error | `-<line>\r\n` |
| `:` | integer | `:<int>\r\n` |
| `$` | bulk string | `$<len>\r\n<len bytes>\r\n`, `len == -1` → null |
| `*` | array | `*<count>\r\n` далее `count` значений, `-1` → null |
| `_` | null (RESP3) | `_\r\n` |
| `#` | boolean (RESP3) | `#t\r\n` / `#f\r\n` |
| `,` | double (RESP3) | `,<double>\r\n`, плюс `inf`, `-inf`, `nan` |
| `(` | big number | `(<digits>\r\n` → отдать как [RespValue.BulkString] с этими цифрами |
| `=` | verbatim (RESP3) | `=<len>\r\n<3-байт формат>:<payload>\r\n` |
| `~` | set (RESP3) | `~<count>\r\n` значений |
| `%` | map (RESP3) | `%<count>\r\n` пар ключ-значение |
| `>` | push (RESP3) | `><count>\r\n` значений |
| `!` | blob error (RESP3) | `!<len>\r\n<bytes>\r\n` |

Неизвестный первый байт → [RespProtocolException] с указанием байта.

### Тонкости, на которых обычно ломаются

1. **`*` и `~` и `%` и `>` с отрицательным счётом.** `*-1\r\n` — это null
   (RESP2 способ). Отдать [RespValue.Null]. В RFC RESP3 для null есть `_`,
   но RESP2-серверы и часть команд по-прежнему шлют `*-1`.
2. **Вложенность.** Массив массивов, мапа со значениями-мапами — норма
   (`XRANGE`, `CONFIG GET`, `CLIENT INFO` в RESP3). Разбор рекурсивный по
   смыслу, но реализация — со СТЕКОМ, не рекурсией: глубина вложенности
   не ограничена протоколом, а стек вызовов ограничен.
3. **`(` big number** может быть длиннее `Long` (например, 128-битный
   счётчик). Не парсить в `Long` — отдать байтами в
   [RespValue.BulkString]. Никогда не бросать на нём.
4. **`=` verbatim**: длина включает 3-байтный префикс и двоеточие
   (`txt:`, `mkd:`). В [RespValue.VerbatimString] `format` — три байта без
   двоеточия, `bytes` — payload БЕЗ префикса.
5. **`,` double**: `inf`, `-inf`, `nan` — валидные значения. `nan` класть
   в `DoubleValue(Double.NaN)`, а не падать.
6. **`#` boolean**: только `t` или `f`. Иначе — протокольная ошибка.
7. **Бинарная безопасность.** Payload bulk — любые байты, включая `\r\n`
   и `\0`. Длину берём из заголовка, а не ищем CRLF внутри payload.
   НЕ декодировать в String внутри парсера.
8. **Пустой bulk** `$0\r\n\r\n` — это `BulkString(ByteArray(0))`, не null.
9. **`$`/`=`/`!` при `len == -1`** — null (только `$`; для `=`/`!`
   отрицательная длина — протокольная ошибка).

### Как держать линейность (обязательно к реализации)

Состояние между вызовами:

```kotlin
// стек незавершённых агрегатов: что собираем и сколько осталось
private sealed interface Frame {
    val items: MutableList<RespValue>
    val remaining: Int
}
private class ArrayFrame(...) : Frame
private class SetFrame(...) : Frame
private class MapFrame(...) : Frame   // + var pendingKey: RespValue?
private class PushFrame(...) : Frame
```

Плюс отдельное состояние «читаем что»:

```kotlin
private sealed interface Step {
    data object ExpectType : Step
    data class Line(val type: Byte, val buf: ByteArrayBuilder) : Step   // копим до CRLF
    data class Payload(val type: Byte, val total: Int, val filled: Int, val buf: ByteArray) : Step
}
```

Правила:
- Позиция чтения (`readPos`) двигается ТОЛЬКО после того, как байты
  потреблены окончательно. На `Step.Payload` позиция двигается на реально
  прочитанное (`filled`), поэтому повторного чтения нет.
- `feed` дописывает в буфер и делает компакцию (`readPos > 0` → сдвиг
  остатка в начало), а не растёт бесконечно.
- Готовое значение «пристраивается» в кадр на вершине стека; когда кадр
  набран — он сам становится значением и пристраивается в следующий.
  Пустой стек + готовое значение = вернуть из `next()`.

Псевдокод цикла `next()`:

```
loop {
    when (val step = currentStep) {
        ExpectType -> {
            if (noBytes) return null
            val b = buffer[readPos++]
            currentStep = headerStep(b)      // Line или Payload или сразу значение (_)
        }
        is Line -> {
            if (!tryReadLineTo(step.buf)) return null
            currentStep = ExpectType
            val value = buildFromLine(step.type, step.buf)
            deliver(value)                    // см. ниже
        }
        is Payload -> {
            val n = min(step.total - step.filled, available)
            if (n == 0 && step.filled < step.total) return null
            copy payload
            if (step.filled < step.total) return null
            consume CRLF (если не хватает — return null, запомнив состояние)
            currentStep = ExpectType
            deliver(bulkValue)
        }
    }
    if (deliveredValue != null && stack.isEmpty()) return deliveredValue
}
```

`deliver(v)`:
```
var value = v
while (true) {
    val top = stack.lastOrNull() ?: run { emitted = value; return }
    when (top) {
        MapFrame -> if (pendingKey == null) { pendingKey = value; return } else { items += pendingKey to value; pendingKey = null }
        else -> items += value
    }
    if (top.items.size == top.expectedCount) {   // для Map: entries, не values
        stack.removeLast()
        value = top.toValue()
    } else return
}
```

**Критично:** для `MapFrame` счётчик в заголовке — число ПАР. Значит
`expectedCount * 2` значений, и завершение проверяется по парам.

## 2. `RespEncoder` — сериализация

```kotlin
/** Команда как массив bulk-строк: так понимают и RESP2-, и RESP3-серверы. */
fun encodeCommand(vararg args: ByteArray): ByteArray
fun encodeCommand(args: List<ByteArray>): ByteArray
fun encodeCommandStrings(vararg args: String): ByteArray
fun encodeCommandStrings(args: List<String>): ByteArray

/** Значение в RESP3 (для тестового сервера, рекордера, прокси). */
fun encodeValue(value: RespValue): ByteArray
```

Правила:
- `encodeCommand*` ВСЕГДА пишет `*<n>\r\n` + для каждого аргумента
  `$<len>\r\n<bytes>\r\n`. Никаких inline-команд: они не могут нести
  бинарные данные.
- `encodeValue`: обратное к разбору. `Null` → `_\r\n`. `BulkString` →
  `$len`. `VerbatimString` → `=len` c префиксом `format:`. `Error` →
  `-<message>`; если в message есть CR/LF — заменить на пробел (иначе
  сломается кадрирование) и это поведение описать в KDoc.
- `SimpleString` с CR/LF внутри — `IllegalArgumentException` (нельзя
  закодировать; молча ломать протокол хуже, чем упасть на своей ошибке).
- Кодировщик пишет в `ByteArrayBuilder` и отдаёт один массив; НЕ делать
  `String`-конкатенаций для бинарных данных.

## 3. `ByteArrayBuilder` — внутренний растущий буфер

```kotlin
internal class ByteArrayBuilder(initialCapacity: Int = 64) {
    var size: Int; private set
    fun write(byte: Byte)
    fun write(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size)
    fun writeIntAscii(value: Long)     // без аллокаций String
    fun toByteArray(): ByteArray
    fun reset()
}
```
Публичность: `internal` (внешним потребителям не нужен). Рост — x2, начиная
с 64 байт.

## Тесты (обязательны все)

Файл `RespDecoderTest.kt`, `RespEncoderTest.kt` в `commonTest`.

1. **Целые значения**: `+OK`, `:42`, `$-1`, `$3\r\nfoo`, `*0`, `_\r\n`,
   `#t`, `#f`, `,3.14`, `,inf`, `,-inf`, `,nan`, `(123456789012345678901234567890`,
   `=15\r\ntxt:Some string`, `%1\r\n+a\r\n:1`, `~2\r\n+a\r\n+b`,
   `>2\r\n+message\r\n+x`, `!21\r\nSYNTAX invalid syntax`.
   Ожидаемые значения — точные, включая байты payload.
2. **По одному байту**: тот же набор, но `feed` по одному байту, `next()`
   после каждого. Результат обязан совпасть с целым разбором. Это главный
   тест инкрементальности.
3. **Два значения в одном буфере**: `+A\r\n+B\r\n` → два `next()`.
4. **Хвост**: `+A\r\n+B` → первый `next()` даёт `+A`, второй null;
   после `feed("\r\n")` второй даёт `+B`.
5. **Вложенность**: `*2\r\n*2\r\n:1\r\n:2\r\n*1\r\n$3\r\nabc\r\n` →
   `ArrayValue([ArrayValue([1,2]), ArrayValue([BulkString("abc")])])`.
6. **Бинарный payload**: `$4\r\n` + байты `[0, 13, 10, 255]` → payload
   равен этим четырём байтам (проверять `contentEquals`, не `==`).
7. **Пустой bulk**: `$0\r\n\r\n` → `BulkString(size 0)`, не `Null`.
8. **Ошибки протокола** (каждая — `RespProtocolException`):
   `?junk\r\n`; `#x\r\n`; `$abc\r\n`; `*-5\r\n`; `,1.2.3\r\n`;
   `:\r\n`; `+abc` без CRLF (тут null, не исключение — это не ошибка,
   это нехватка данных).
9. **Лимиты**: `$<maxBulkLength+1>` в заголовке → `RespProtocolException`
   сразу по заголовку, до выделения памяти.
10. **Энкодер**: `encodeCommandStrings("SET","k","v")` →
    байты `*3\r\n$3\r\nSET\r\n$1\r\nk\r\n$1\r\nv\r\n`. Сверять
    `contentEquals` с ожидаемым массивом.
11. **Round-trip**: `encodeValue` → `RespDecoder` → значение; для
    `BulkString` сравнивать содержимое, для остальных — равенство.
    Проверить на всех типах из п.1.
12. **`SimpleString` с `\r`**: `encodeValue(SimpleString("a\rb"))` бросает
    `IllegalArgumentException`.

## Запреты

- Не использовать `String(bytes)`/`toByteArray()` без явного
  `Charsets.UTF_8`; лучше `decodeToString()`/`encodeToByteArray()`.
- Не писать `TODO()`, `println`, `error("not implemented")`.
- Не тянуть coroutines/ktor в этот модуль.
- Не менять публичные сигнатуры из TASK-01.
