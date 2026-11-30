package pw.binom.db.kredis.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith

class RespEncoderTest {

    @Test
    fun encodeCommandStringsBuildsRespArrayOfBulkStrings() {
        val actual = encodeCommandStrings("SET", "k", "v")
        val expected = "*3\r\n\$3\r\nSET\r\n\$1\r\nk\r\n\$1\r\nv\r\n".encodeToByteArray()
        assertContentEquals(expected, actual)
    }

    @Test
    fun encodeCommandStringsVarargMatchesListOverload() {
        val args = listOf("GET", "key")
        assertContentEquals(encodeCommandStrings(args), encodeCommandStrings("GET", "key"))
    }

    @Test
    fun encodeCommandListHandlesBinaryPayload() {
        val payload = byteArrayOf(0, 13, 10, 255.toByte())
        val actual = encodeCommand(listOf("GET".encodeToByteArray(), payload))
        val expected = "*2\r\n\$3\r\nGET\r\n\$4\r\n".encodeToByteArray() +
            payload +
            "\r\n".encodeToByteArray()
        assertContentEquals(expected, actual)
    }

    @Test
    fun encodeCommandVarargUsesBinaryLengths() {
        val payload = byteArrayOf(13, 10)
        val actual = encodeCommand("ECHO".encodeToByteArray(), payload)
        val expected = "*2\r\n\$4\r\nECHO\r\n\$2\r\n".encodeToByteArray() +
            payload +
            "\r\n".encodeToByteArray()
        assertContentEquals(expected, actual)
    }

    @Test
    fun encodeCommandEmptyListIsEmptyArray() {
        assertContentEquals("*0\r\n".encodeToByteArray(), encodeCommand(emptyList()))
    }

    @Test
    fun encodeValueSimpleStringRejectsCarriageReturn() {
        assertFailsWith<IllegalArgumentException> {
            encodeValue(RespValue.SimpleString("a\rb"))
        }
    }

    @Test
    fun encodeValueSimpleStringRejectsLineFeed() {
        assertFailsWith<IllegalArgumentException> {
            encodeValue(RespValue.SimpleString("a\nb"))
        }
    }
}
