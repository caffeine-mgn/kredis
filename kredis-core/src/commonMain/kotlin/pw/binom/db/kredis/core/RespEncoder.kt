package pw.binom.db.kredis.core

/**
 * Внутренний растущий буфер для сериализации RESP.
 *
 * Умышленно не `StringBuilder`: полезная нагрузка бинарная, а склейка строк
 * испортила бы байты и добавила лишние аллокации. Рост — вдвое, начиная с
 * [initialCapacity] байт.
 */
internal class ByteArrayBuilder(initialCapacity: Int = 64) {
    private var buffer = ByteArray(if (initialCapacity < 1) 1 else initialCapacity)

    var size: Int = 0
        private set

    private fun ensureCapacity(additional: Int) {
        val required = size + additional
        if (required <= buffer.size) return
        var newCapacity = buffer.size
        while (newCapacity < required) {
            newCapacity = newCapacity shl 1
        }
        buffer = buffer.copyOf(newCapacity)
    }

    fun write(byte: Byte) {
        ensureCapacity(1)
        buffer[size++] = byte
    }

    fun write(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size) {
        require(offset >= 0) { "offset must be >= 0" }
        require(length >= 0) { "length must be >= 0" }
        require(offset + length <= bytes.size) { "offset + length exceeds source size" }
        ensureCapacity(length)
        bytes.copyInto(buffer, size, offset, offset + length)
        size += length
    }

    /** Записывает десятичное представление [value] без создания `String`. */
    fun writeIntAscii(value: Long) {
        if (value == 0L) {
            write('0'.code.toByte())
            return
        }
        val digits = ByteArray(20)
        var index = digits.size
        var rest = value
        val negative = rest < 0
        // Деление отрицательных сохраняет знак; так корректно обрабатывается и Long.MIN_VALUE.
        do {
            val digit = (rest % 10).toInt()
            rest /= 10
            digits[--index] = ('0'.code + if (digit < 0) -digit else digit).toByte()
        } while (rest != 0L)
        if (negative) {
            digits[--index] = '-'.code.toByte()
        }
        write(digits, index, digits.size - index)
    }

    fun toByteArray(): ByteArray = buffer.copyOf(size)

    fun reset() {
        size = 0
    }
}

private val CRLF = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte())

/**
 * Кодирует команду как RESP-массив bulk-строк:
 * `*<n>\r\n` и далее `$<len>\r\n<bytes>\r\n` для каждого аргумента.
 *
 * Такой формат понимают и RESP2-, и RESP3-серверы. Inline-команды не
 * используются: они не могут нести бинарные данные.
 */
fun encodeCommand(vararg args: ByteArray): ByteArray = encodeCommand(args.asList())

/** Кодирует команду как RESP-массив bulk-строк. См. [encodeCommand]. */
fun encodeCommand(args: List<ByteArray>): ByteArray {
    val out = ByteArrayBuilder()
    out.write('*'.code.toByte())
    out.writeIntAscii(args.size.toLong())
    out.write(CRLF)
    for (arg in args) {
        out.write('$'.code.toByte())
        out.writeIntAscii(arg.size.toLong())
        out.write(CRLF)
        out.write(arg)
        out.write(CRLF)
    }
    return out.toByteArray()
}

/**
 * Кодирует строковые аргументы команды как RESP-массив bulk-строк.
 * Строки переводятся в UTF-8.
 */
fun encodeCommandStrings(vararg args: String): ByteArray = encodeCommandStrings(args.asList())

/**
 * Кодирует строковые аргументы команды как RESP-массив bulk-строк.
 * Строки переводятся в UTF-8.
 */
fun encodeCommandStrings(args: List<String>): ByteArray =
    encodeCommand(args.map { it.encodeToByteArray() })

/**
 * Сериализует [value] в RESP3.
 *
 * Особенности:
 * - [RespValue.Null] кодируется как `_\r\n`.
 * - [RespValue.SimpleString] не может содержать `\r` или `\n`: при попытке
 *   кодирования бросается [IllegalArgumentException], потому что такой текст
 *   сломал бы кадрирование протокола.
 * - [RespValue.Error] кодируется как `-<message>\r\n`; чтобы не сломать
 *   кадрирование, символы `\r` и `\n` в сообщении заменяются пробелом.
 * - [RespValue.VerbatimString] кодируется как `=<len>\r\n<format>:<bytes>\r\n`,
 *   где `len` включает трёхбайтный формат и двоеточие.
 * - Особые значения [Double]: `inf`, `-inf`, `nan`.
 */
fun encodeValue(value: RespValue): ByteArray {
    val out = ByteArrayBuilder()
    when (value) {
        is RespValue.SimpleString -> {
            if ('\r' in value.value || '\n' in value.value) {
                throw IllegalArgumentException(
                    "SimpleString cannot contain CR or LF: $value",
                )
            }
            out.write('+'.code.toByte())
            out.write(value.value.encodeToByteArray())
            out.write(CRLF)
        }

        is RespValue.BulkString -> {
            out.write('$'.code.toByte())
            out.writeIntAscii(value.bytes.size.toLong())
            out.write(CRLF)
            out.write(value.bytes)
            out.write(CRLF)
        }

        is RespValue.Integer -> {
            out.write(':'.code.toByte())
            out.writeIntAscii(value.value)
            out.write(CRLF)
        }

        is RespValue.BooleanValue -> {
            out.write('#'.code.toByte())
            out.write((if (value.value) 't' else 'f').code.toByte())
            out.write(CRLF)
        }

        is RespValue.DoubleValue -> {
            out.write(','.code.toByte())
            out.write(formatDouble(value.value).encodeToByteArray())
            out.write(CRLF)
        }

        is RespValue.ArrayValue -> {
            out.write('*'.code.toByte())
            out.writeIntAscii(value.items.size.toLong())
            out.write(CRLF)
            for (item in value.items) {
                out.write(encodeValue(item))
            }
        }

        is RespValue.SetValue -> {
            out.write('~'.code.toByte())
            out.writeIntAscii(value.items.size.toLong())
            out.write(CRLF)
            for (item in value.items) {
                out.write(encodeValue(item))
            }
        }

        is RespValue.MapValue -> {
            out.write('%'.code.toByte())
            out.writeIntAscii(value.entries.size.toLong())
            out.write(CRLF)
            for ((key, mapValue) in value.entries) {
                out.write(encodeValue(key))
                out.write(encodeValue(mapValue))
            }
        }

        RespValue.Null -> {
            out.write('_'.code.toByte())
            out.write(CRLF)
        }

        is RespValue.Error -> {
            out.write('-'.code.toByte())
            out.write(sanitizeErrorLine(value.message).encodeToByteArray())
            out.write(CRLF)
        }

        is RespValue.VerbatimString -> {
            val format = value.format.encodeToByteArray()
            out.write('='.code.toByte())
            out.writeIntAscii((format.size + 1 + value.bytes.size).toLong())
            out.write(CRLF)
            out.write(format)
            out.write(':'.code.toByte())
            out.write(value.bytes)
            out.write(CRLF)
        }

        is RespValue.Push -> {
            out.write('>'.code.toByte())
            out.writeIntAscii(value.items.size.toLong())
            out.write(CRLF)
            for (item in value.items) {
                out.write(encodeValue(item))
            }
        }

        is RespValue.BlobError -> {
            out.write('!'.code.toByte())
            out.writeIntAscii(value.bytes.size.toLong())
            out.write(CRLF)
            out.write(value.bytes)
            out.write(CRLF)
        }
    }
    return out.toByteArray()
}

private fun formatDouble(value: Double): String = when {
    value.isNaN() -> "nan"
    value == Double.POSITIVE_INFINITY -> "inf"
    value == Double.NEGATIVE_INFINITY -> "-inf"
    else -> value.toString()
}

private fun sanitizeErrorLine(message: String): String {
    if ('\r' !in message && '\n' !in message) return message
    return buildString(message.length) {
        for (ch in message) {
            append(if (ch == '\r' || ch == '\n') ' ' else ch)
        }
    }
}
