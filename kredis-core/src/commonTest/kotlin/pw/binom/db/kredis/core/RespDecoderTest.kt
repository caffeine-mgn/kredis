package pw.binom.db.kredis.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RespDecoderTest {

    private data class Case(val name: String, val wire: ByteArray, val expected: RespValue)

    private fun cases(): List<Case> {
        val bigNumber = "123456789012345678901234567890"
        return listOf(
            Case("simple string", "+OK\r\n".encodeToByteArray(), RespValue.SimpleString("OK")),
            Case("integer", ":42\r\n".encodeToByteArray(), RespValue.Integer(42)),
            Case("null bulk", "\$-1\r\n".encodeToByteArray(), RespValue.Null),
            Case(
                "bulk string",
                "\$3\r\nfoo\r\n".encodeToByteArray(),
                RespValue.BulkString("foo".encodeToByteArray()),
            ),
            Case("empty array", "*0\r\n".encodeToByteArray(), RespValue.ArrayValue(emptyList())),
            Case("RESP3 null", "_\r\n".encodeToByteArray(), RespValue.Null),
            Case("boolean true", "#t\r\n".encodeToByteArray(), RespValue.BooleanValue(true)),
            Case("boolean false", "#f\r\n".encodeToByteArray(), RespValue.BooleanValue(false)),
            Case("double", ",3.14\r\n".encodeToByteArray(), RespValue.DoubleValue(3.14)),
            Case(
                "double inf",
                ",inf\r\n".encodeToByteArray(),
                RespValue.DoubleValue(Double.POSITIVE_INFINITY),
            ),
            Case(
                "double -inf",
                ",-inf\r\n".encodeToByteArray(),
                RespValue.DoubleValue(Double.NEGATIVE_INFINITY),
            ),
            Case("double nan", ",nan\r\n".encodeToByteArray(), RespValue.DoubleValue(Double.NaN)),
            Case(
                "big number",
                "($bigNumber\r\n".encodeToByteArray(),
                RespValue.BulkString(bigNumber.encodeToByteArray()),
            ),
            Case(
                "verbatim",
                "=15\r\ntxt:Some string\r\n".encodeToByteArray(),
                RespValue.VerbatimString("txt", "Some string".encodeToByteArray()),
            ),
            Case(
                "map",
                "%1\r\n+a\r\n:1\r\n".encodeToByteArray(),
                RespValue.MapValue(
                    listOf(RespValue.SimpleString("a") to RespValue.Integer(1)),
                ),
            ),
            Case(
                "set",
                "~2\r\n+a\r\n+b\r\n".encodeToByteArray(),
                RespValue.SetValue(
                    listOf(RespValue.SimpleString("a"), RespValue.SimpleString("b")),
                ),
            ),
            Case(
                "push",
                ">2\r\n+message\r\n+x\r\n".encodeToByteArray(),
                RespValue.Push(
                    listOf(RespValue.SimpleString("message"), RespValue.SimpleString("x")),
                ),
            ),
            Case(
                "blob error",
                "!21\r\nSYNTAX invalid syntax\r\n".encodeToByteArray(),
                RespValue.BlobError("SYNTAX invalid syntax".encodeToByteArray()),
            ),
        )
    }

    @Test
    fun decodesWholeValues() {
        for (case in cases()) {
            val values = collect(RespDecoder(), case.wire)
            assertEquals(1, values.size, case.name)
            assertRespEquals(case.expected, values[0])
        }
    }

    @Test
    fun decodesByteByByte() {
        for (case in cases()) {
            val decoder = RespDecoder()
            val values = mutableListOf<RespValue>()
            for (byte in case.wire) {
                decoder.feed(byteArrayOf(byte))
                values += drain(decoder)
            }
            assertEquals(1, values.size, case.name)
            assertRespEquals(case.expected, values[0])
        }
    }

    @Test
    fun decodesTwoValuesInOneBuffer() {
        val values = collect(RespDecoder(), "+A\r\n+B\r\n".encodeToByteArray())
        assertEquals(2, values.size)
        assertEquals(RespValue.SimpleString("A"), values[0])
        assertEquals(RespValue.SimpleString("B"), values[1])
    }

    @Test
    fun keepsIncompleteTailUntilMoreBytesArrive() {
        val decoder = RespDecoder()
        decoder.feed("+A\r\n+B".encodeToByteArray())
        assertEquals(RespValue.SimpleString("A"), decoder.next())
        assertNull(decoder.next())

        decoder.feed("\r\n".encodeToByteArray())
        assertEquals(RespValue.SimpleString("B"), decoder.next())
        assertNull(decoder.next())
    }

    @Test
    fun decodesNestedArrays() {
        val wire = "*2\r\n*2\r\n:1\r\n:2\r\n*1\r\n\$3\r\nabc\r\n".encodeToByteArray()
        val expected = RespValue.ArrayValue(
            listOf(
                RespValue.ArrayValue(
                    listOf(RespValue.Integer(1), RespValue.Integer(2)),
                ),
                RespValue.ArrayValue(
                    listOf(RespValue.BulkString("abc".encodeToByteArray())),
                ),
            ),
        )
        val values = collect(RespDecoder(), wire)
        assertEquals(1, values.size)
        assertRespEquals(expected, values[0])
    }

    @Test
    fun decodesBinaryPayloadByLengthNotCrlf() {
        val payload = byteArrayOf(0, 13, 10, 255.toByte())
        val wire = "\$4\r\n".encodeToByteArray() + payload + "\r\n".encodeToByteArray()

        val whole = collect(RespDecoder(), wire)
        val wholeBulk = assertIs<RespValue.BulkString>(whole.single())
        assertContentEquals(payload, wholeBulk.bytes)

        val decoder = RespDecoder()
        val incremental = mutableListOf<RespValue>()
        for (byte in wire) {
            decoder.feed(byteArrayOf(byte))
            incremental += drain(decoder)
        }
        val incrementalBulk = assertIs<RespValue.BulkString>(incremental.single())
        assertContentEquals(payload, incrementalBulk.bytes)
    }

    @Test
    fun decodesEmptyBulkAsEmptyStringNotNull() {
        val values = collect(RespDecoder(), "\$0\r\n\r\n".encodeToByteArray())
        val bulk = assertIs<RespValue.BulkString>(values.single())
        assertEquals(0, bulk.bytes.size)
    }

    @Test
    fun rejectsMalformedInput() {
        val bad = listOf(
            "?junk\r\n",
            "#x\r\n",
            "\$abc\r\n",
            "*-5\r\n",
            ",1.2.3\r\n",
            ":\r\n",
        )
        for (wire in bad) {
            assertFailsWith<RespProtocolException>(message = wire) {
                collect(RespDecoder(), wire.encodeToByteArray())
            }
        }
    }

    @Test
    fun incompleteLineReturnsNullInsteadOfException() {
        val decoder = RespDecoder()
        assertTrue(collect(decoder, "+abc".encodeToByteArray()).isEmpty())

        decoder.feed("\r\n".encodeToByteArray())
        assertEquals(RespValue.SimpleString("abc"), decoder.next())
        assertNull(decoder.next())
    }

    @Test
    fun rejectsBulkHeaderOverLimitBeforeAllocating() {
        val decoder = RespDecoder(maxBulkLength = 4)
        decoder.feed("\$5\r\n".encodeToByteArray())
        assertFailsWith<RespProtocolException> {
            decoder.next()
        }
    }

    private fun collect(decoder: RespDecoder, wire: ByteArray): List<RespValue> {
        decoder.feed(wire)
        return drain(decoder)
    }

    private fun drain(decoder: RespDecoder): List<RespValue> {
        val values = mutableListOf<RespValue>()
        while (true) {
            val value = decoder.next() ?: break
            values += value
        }
        return values
    }

    private fun assertRespEquals(expected: RespValue, actual: RespValue) {
        when (expected) {
            is RespValue.BulkString -> {
                val value = assertIs<RespValue.BulkString>(actual)
                assertContentEquals(expected.bytes, value.bytes)
            }

            is RespValue.BlobError -> {
                val value = assertIs<RespValue.BlobError>(actual)
                assertContentEquals(expected.bytes, value.bytes)
            }

            is RespValue.VerbatimString -> {
                val value = assertIs<RespValue.VerbatimString>(actual)
                assertEquals(expected.format, value.format)
                assertContentEquals(expected.bytes, value.bytes)
            }

            is RespValue.ArrayValue -> {
                val value = assertIs<RespValue.ArrayValue>(actual)
                assertEquals(expected.items.size, value.items.size)
                for (index in expected.items.indices) {
                    assertRespEquals(expected.items[index], value.items[index])
                }
            }

            is RespValue.SetValue -> {
                val value = assertIs<RespValue.SetValue>(actual)
                assertEquals(expected.items.size, value.items.size)
                for (index in expected.items.indices) {
                    assertRespEquals(expected.items[index], value.items[index])
                }
            }

            is RespValue.Push -> {
                val value = assertIs<RespValue.Push>(actual)
                assertEquals(expected.items.size, value.items.size)
                for (index in expected.items.indices) {
                    assertRespEquals(expected.items[index], value.items[index])
                }
            }

            is RespValue.MapValue -> {
                val value = assertIs<RespValue.MapValue>(actual)
                assertEquals(expected.entries.size, value.entries.size)
                for (index in expected.entries.indices) {
                    assertRespEquals(expected.entries[index].first, value.entries[index].first)
                    assertRespEquals(expected.entries[index].second, value.entries[index].second)
                }
            }

            is RespValue.DoubleValue -> {
                val value = assertIs<RespValue.DoubleValue>(actual)
                if (expected.value.isNaN()) {
                    assertTrue(value.value.isNaN())
                } else {
                    assertEquals(expected.value, value.value)
                }
            }

            else -> assertEquals(expected, actual)
        }
    }
}
