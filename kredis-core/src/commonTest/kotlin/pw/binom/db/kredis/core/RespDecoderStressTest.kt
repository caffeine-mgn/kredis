package pw.binom.db.kredis.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Тесты, которых не хватило в первом заходе: то, что ломается НЕ на маленьких
 * примерах. Каждый из них падал бы, если парсер реализован «по-простому».
 */
class RespDecoderStressTest {

    /** Прогнать весь провод и собрать все значения. */
    private fun collect(decoder: RespDecoder, wire: ByteArray): List<RespValue> {
        decoder.feed(wire)
        val values = mutableListOf<RespValue>()
        while (true) {
            val value = decoder.next() ?: break
            values += value
        }
        return values
    }

    @Test
    fun decodesNestedMapInsideArray() {
        // *1 -> %1 -> key=+a, value=*2 -> :1, :2
        val wire = "*1\r\n%1\r\n+a\r\n*2\r\n:1\r\n:2\r\n".encodeToByteArray()
        val values = collect(RespDecoder(), wire)
        assertEquals(1, values.size)
        val outer = assertIs<RespValue.ArrayValue>(values[0])
        val map = assertIs<RespValue.MapValue>(outer.items.single())
        val (key, value) = map.entries.single()
        assertEquals(RespValue.SimpleString("a"), key)
        val nested = assertIs<RespValue.ArrayValue>(value)
        assertEquals(listOf(RespValue.Integer(1), RespValue.Integer(2)), nested.items)
    }

    @Test
    fun mapWithTwoEntriesDoesNotFinishAfterFirstPair() {
        // Карта на 2 пары = 4 значения. Ошибка «счётчик по значениям» даст
        // обрезанную карту или преждевременный возврат.
        val wire = "%2\r\n+a\r\n:1\r\n+b\r\n:2\r\n".encodeToByteArray()
        val values = collect(RespDecoder(), wire)
        assertEquals(1, values.size)
        val map = assertIs<RespValue.MapValue>(values[0])
        assertEquals(2, map.entries.size)
    }

    @Test
    fun mapWithArrayValuesKeepsPairing() {
        // %2, где значения — массивы: нечётная рассинхронизация не должна
        // превращать ключи в значения.
        val wire = "%2\r\n+k1\r\n*1\r\n:1\r\n+k2\r\n*1\r\n:2\r\n".encodeToByteArray()
        val map = assertIs<RespValue.MapValue>(collect(RespDecoder(), wire).single())
        assertEquals(2, map.entries.size)
        assertEquals(RespValue.SimpleString("k1"), map.entries[0].first)
        assertEquals(RespValue.SimpleString("k2"), map.entries[1].first)
    }

    @Test
    fun arrayWithNegativeCountIsNull() {
        // RESP2-сервер шлёт *-1 как null. Valkey и Redis так же.
        assertEquals(RespValue.Null, collect(RespDecoder(), "*-1\r\n".encodeToByteArray()).single())
    }

    @Test
    fun bulkAboveLimitFailsWithoutAllocating() {
        val decoder = RespDecoder(maxBulkLength = 16)
        val ex = assertFailsWith<RespProtocolException> {
            decoder.feed("\$17\r\n".encodeToByteArray())
            decoder.next()
        }
        assertTrue(ex.message!!.contains("17"), "сообщение должно называть длину: ${ex.message}")
    }

    @Test
    fun aggregateAboveLimitFails() {
        val decoder = RespDecoder(maxAggregateElements = 2)
        val ex = assertFailsWith<RespProtocolException> {
            decoder.feed("*3\r\n+a\r\n+b\r\n+c\r\n".encodeToByteArray())
            decoder.next()
        }
        assertTrue(ex.message!!.contains("3"), "сообщение должно называть счёт: ${ex.message}")
    }

    @Test
    fun longLineAboveLimitFails() {
        val decoder = RespDecoder(maxLineLength = 8)
        assertFailsWith<RespProtocolException> {
            decoder.feed("+0123456789\r\n".encodeToByteArray())
            decoder.next()
        }
    }

    /**
     * Линейность: значение на 4 МБ, скормленное по 4 КБ, разбирается не
     * квадратично. Квадратичный парсер (перезапуск с начала буфера) на таком
     * объёме даёт ~1000 полных проходов по растущему буферу.
     *
     * Порог намеренно щедрый (10 с): тест ловит асимптотику, а не микросекунды
     * и не зависит от скорости раннера.
     */
    @Test
    fun largeBulkDeliveredInSmallChunksIsLinear() {
        val payloadSize = 4 * 1024 * 1024
        val chunk = 4096
        val decoder = RespDecoder()
        val header = "\$$payloadSize\r\n".encodeToByteArray()
        val started = kotlin.time.TimeSource.Monotonic.markNow()

        decoder.feed(header)
        val payload = ByteArray(payloadSize) { (it % 251).toByte() }
        var offset = 0
        var value: RespValue? = null
        while (offset < payloadSize) {
            val n = minOf(chunk, payloadSize - offset)
            decoder.feed(payload, offset, n)
            offset += n
            value = decoder.next()
            if (value != null) break
        }
        if (value == null) {
            decoder.feed("\r\n".encodeToByteArray())
            value = decoder.next()
        }
        val elapsed = started.elapsedNow()
        val bulk = assertIs<RespValue.BulkString>(value)
        assertEquals(payloadSize, bulk.bytes.size)
        assertTrue(bulk.bytes.contentEquals(payload), "payload повреждён")
        assertTrue(
            elapsed < kotlin.time.Duration.parse("10s"),
            "разбор 4 МБ по 4 КБ занял $elapsed — похоже на квадратичный проход",
        )
    }

    @Test
    fun resetDropsPartialState() {
        val decoder = RespDecoder()
        decoder.feed("*2\r\n+a\r\n".encodeToByteArray())
        assertNull(decoder.next(), "недостаточно данных — null")
        decoder.reset()
        decoder.feed("+B\r\n".encodeToByteArray())
        assertEquals(RespValue.SimpleString("B"), decoder.next())
    }

    @Test
    fun bufferedBytesShrinksAfterCompaction() {
        // Компакция: после разбора большого потока буфер не должен хранить
        // всё прочитанное. Проверяем, что остаток меньше объёма входа.
        val decoder = RespDecoder()
        repeat(100) {
            decoder.feed("+ok\r\n".encodeToByteArray())
            assertEquals(RespValue.SimpleString("ok"), decoder.next())
        }
        assertTrue(decoder.bufferedBytes < 100, "буфер не сжимается: ${decoder.bufferedBytes}")
    }
}
