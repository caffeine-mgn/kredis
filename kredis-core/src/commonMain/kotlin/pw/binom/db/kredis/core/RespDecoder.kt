package pw.binom.db.kredis.core

/**
 * Инкрементальный разбор потока RESP2/RESP3.
 *
 * ## Контракт
 *
 * ```
 * decoder.feed(bytes)
 * while (true) {
 *     val v = decoder.next() ?: break
 *     handle(v)
 * }
 * ```
 *
 * [next] либо возвращает ЦЕЛОЕ значение и сдвигает позицию, либо возвращает
 * `null`, не сдвигая ничего. Частично разобранное значение сохраняется внутри:
 * следующий [feed] продолжит с того же места.
 *
 * ## Пределы
 *
 * Битые или враждебные данные не должны съесть память. Поэтому лимиты на
 * длину заголовочной строки, размер bulk-значения и число элементов агрегата;
 * превышение — [RespProtocolException], а не OOM.
 *
 * ## Ответственность вызывающего
 *
 * Декодер не знает про ошибки-ответы. `-ERR ...` он отдаёт как
 * [RespValue.Error]; решение — за слоем команд.
 */
class RespDecoder(
    /** Максимальная длина заголовочной строки (`+`, `:`, `,`, `#`, `-`). */
    private val maxLineLength: Int = 64 * 1024,
    /** Максимальный размер одного bulk-значения. */
    private val maxBulkLength: Int = 512 * 1024 * 1024,
    /** Максимальное число элементов одного агрегата (массив/сет/мапа/push). */
    private val maxAggregateElements: Int = 1_000_000,
) {
    private var buffer = ByteArray(256)
    private var readPos = 0
    private var writePos = 0
    private var currentStep: Step = Step.ExpectType
    private val stack = ArrayList<Frame>()

    /** Сколько байт лежит в буфере неразобранными (диагностика утечек памяти). */
    val bufferedBytes: Int
        get() = writePos - readPos

    /** Добавить байты в буфер разбора. Копирует: вызывающий может переиспользовать свой массив. */
    fun feed(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size) {
        require(offset >= 0) { "offset must be >= 0" }
        require(length >= 0) { "length must be >= 0" }
        require(offset + length <= bytes.size) { "offset + length exceeds source size" }
        if (length == 0) return

        if (readPos > 0) {
            if (readPos < writePos) {
                buffer.copyInto(buffer, 0, readPos, writePos)
            }
            writePos -= readPos
            readPos = 0
        }
        ensureCapacity(writePos + length)
        bytes.copyInto(buffer, writePos, offset, offset + length)
        writePos += length
    }

    /** Следующее целое значение или null, если данных не хватает. */
    fun next(): RespValue? {
        while (true) {
            when (val step = currentStep) {
                Step.ExpectType -> {
                    if (readPos >= writePos) return null
                    val type = buffer[readPos++]
                    currentStep = when (type) {
                        TYPE_SIMPLE_STRING,
                        TYPE_ERROR,
                        TYPE_INTEGER,
                        TYPE_BULK_STRING,
                        TYPE_ARRAY,
                        TYPE_NULL,
                        TYPE_BOOLEAN,
                        TYPE_DOUBLE,
                        TYPE_BIG_NUMBER,
                        TYPE_VERBATIM,
                        TYPE_SET,
                        TYPE_MAP,
                        TYPE_PUSH,
                        TYPE_BLOB_ERROR,
                        -> Step.Line(type)

                        else -> throw RespProtocolException(
                            "Unknown RESP type byte: 0x${(type.toInt() and 0xFF).toString(16)}",
                            raw = byteArrayOf(type),
                        )
                    }
                }

                is Step.Line -> {
                    if (!readLine(step)) return null
                    currentStep = Step.ExpectType
                    val completed = buildFromLine(step)
                    if (completed != null) {
                        val top = deliver(completed)
                        if (top != null) return top
                    }
                }

                is Step.Payload -> {
                    val value = readPayload(step) ?: return null
                    currentStep = Step.ExpectType
                    val top = deliver(value)
                    if (top != null) return top
                }
            }
        }
    }

    /** Сбросить состояние. Соединение умерло — недоразобранный хвост бессмысленен. */
    fun reset() {
        readPos = 0
        writePos = 0
        currentStep = Step.ExpectType
        stack.clear()
    }

    private fun ensureCapacity(required: Int) {
        if (required <= buffer.size) return
        var capacity = buffer.size
        while (capacity < required) {
            capacity = capacity shl 1
        }
        buffer = buffer.copyOf(capacity)
    }

    /**
     * Копит строку до CRLF. CR остаётся в неразобранном буфере, пока не
     * пришёл LF: поэтому CRLF, разрезанный между двумя [feed], не теряется.
     */
    private fun readLine(step: Step.Line): Boolean {
        var index = readPos
        while (index < writePos) {
            if (buffer[index] == CR) {
                if (index + 1 >= writePos) {
                    appendLine(step, readPos, index)
                    readPos = index
                    return false
                }
                if (buffer[index + 1] != LF) {
                    throw RespProtocolException("Expected LF after CR in RESP line")
                }
                appendLine(step, readPos, index)
                readPos = index + 2
                return true
            }
            index++
        }
        appendLine(step, readPos, writePos)
        readPos = writePos
        return false
    }

    private fun appendLine(step: Step.Line, start: Int, end: Int) {
        if (end > start) {
            step.buf.write(buffer, start, end - start)
        }
        if (step.buf.size > maxLineLength) {
            throw RespProtocolException(
                "RESP line exceeds maxLineLength=$maxLineLength",
                raw = step.buf.toByteArray(),
            )
        }
    }

    private fun buildFromLine(step: Step.Line): RespValue? {
        val lineBytes = step.buf.toByteArray()
        val line = lineBytes.decodeToString()
        return when (step.type) {
            TYPE_SIMPLE_STRING -> RespValue.SimpleString(line)
            TYPE_ERROR -> RespValue.Error(line)
            TYPE_INTEGER -> RespValue.Integer(parseLong(line, step.type))
            TYPE_DOUBLE -> RespValue.DoubleValue(parseDouble(line))
            TYPE_BOOLEAN -> RespValue.BooleanValue(parseBoolean(line))
            TYPE_BIG_NUMBER -> RespValue.BulkString(lineBytes)
            TYPE_NULL -> {
                if (line.isNotEmpty()) {
                    throw RespProtocolException("RESP null must be empty, got: $line")
                }
                RespValue.Null
            }

            TYPE_BULK_STRING -> {
                val length = parseLength(line, step.type)
                when {
                    length == -1L -> RespValue.Null
                    length < -1L -> throw RespProtocolException("Invalid bulk length: $length")
                    length > maxBulkLength -> throw RespProtocolException(
                        "Bulk length $length exceeds maxBulkLength=$maxBulkLength",
                    )

                    else -> {
                        currentStep = Step.Payload(step.type, length.toInt())
                        null
                    }
                }
            }

            TYPE_VERBATIM, TYPE_BLOB_ERROR -> {
                val length = parseLength(line, step.type)
                if (length < 0) {
                    throw RespProtocolException("Invalid ${step.type.toInt().toChar()} length: $length")
                }
                if (length > maxBulkLength) {
                    throw RespProtocolException(
                        "Payload length $length exceeds maxBulkLength=$maxBulkLength",
                    )
                }
                if (step.type == TYPE_VERBATIM && length < 4) {
                    throw RespProtocolException("Verbatim length $length is too small")
                }
                currentStep = Step.Payload(step.type, length.toInt())
                null
            }

            TYPE_ARRAY, TYPE_SET, TYPE_MAP, TYPE_PUSH -> {
                val count = parseLength(line, step.type)
                when {
                    count == -1L -> RespValue.Null
                    count < -1L -> throw RespProtocolException(
                        "Invalid aggregate count: $count",
                    )

                    count > maxAggregateElements -> throw RespProtocolException(
                        "Aggregate count $count exceeds maxAggregateElements=$maxAggregateElements",
                    )

                    count == 0L -> emptyAggregate(step.type)
                    else -> {
                        stack.add(newFrame(step.type, count.toInt()))
                        null
                    }
                }
            }

            else -> throw RespProtocolException("Unsupported RESP type: ${step.type}")
        }
    }

    private fun readPayload(step: Step.Payload): RespValue? {
        if (step.filled < step.total) {
            val available = writePos - readPos
            val toCopy = minOf(step.total - step.filled, available)
            if (toCopy > 0) {
                buffer.copyInto(step.buf, step.filled, readPos, readPos + toCopy)
                step.filled += toCopy
                readPos += toCopy
            }
            if (step.filled < step.total) return null
        }

        if (writePos - readPos < 2) return null
        if (buffer[readPos] != CR || buffer[readPos + 1] != LF) {
            throw RespProtocolException("Expected CRLF after RESP payload")
        }
        readPos += 2

        return when (step.type) {
            TYPE_BULK_STRING -> RespValue.BulkString(step.buf)
            TYPE_BLOB_ERROR -> RespValue.BlobError(step.buf)
            TYPE_VERBATIM -> {
                if (step.buf.size < 4 || step.buf[3] != ':'.code.toByte()) {
                    throw RespProtocolException("Malformed verbatim string prefix")
                }
                val format = step.buf.copyOfRange(0, 3).decodeToString()
                val payload = step.buf.copyOfRange(4, step.buf.size)
                RespValue.VerbatimString(format, payload)
            }

            else -> throw RespProtocolException("Unsupported payload type: ${step.type}")
        }
    }

    /**
     * Пристраивает готовое значение в кадр на вершине стека. Когда кадр
     * набран, он сам становится значением и пристраивается в следующий.
     * Возвращает значение только когда стек пуст (целое верхнеуровневое).
     */
    private fun deliver(value0: RespValue): RespValue? {
        var value = value0
        while (true) {
            val top = stack.lastOrNull() ?: return value
            when (top) {
                is MapFrame -> {
                    val key = top.pendingKey
                    if (key == null) {
                        top.pendingKey = value
                        return null
                    }
                    top.entries.add(key to value)
                    top.pendingKey = null
                }

                is ArrayFrame -> top.items.add(value)
                is SetFrame -> top.items.add(value)
                is PushFrame -> top.items.add(value)
            }

            val complete = when (top) {
                is MapFrame -> top.entries.size == top.expectedCount
                is ArrayFrame -> top.items.size == top.expectedCount
                is SetFrame -> top.items.size == top.expectedCount
                is PushFrame -> top.items.size == top.expectedCount
            }
            if (!complete) return null

            stack.removeAt(stack.size - 1)
            value = top.toValue()
        }
    }

    private fun newFrame(type: Byte, count: Int): Frame = when (type) {
        TYPE_ARRAY -> ArrayFrame(count)
        TYPE_SET -> SetFrame(count)
        TYPE_MAP -> MapFrame(count)
        TYPE_PUSH -> PushFrame(count)
        else -> throw RespProtocolException("Not an aggregate type: $type")
    }

    private fun emptyAggregate(type: Byte): RespValue = when (type) {
        TYPE_ARRAY -> RespValue.ArrayValue(emptyList())
        TYPE_SET -> RespValue.SetValue(emptyList())
        TYPE_MAP -> RespValue.MapValue(emptyList())
        TYPE_PUSH -> RespValue.Push(emptyList())
        else -> throw RespProtocolException("Not an aggregate type: $type")
    }

    private fun parseLong(line: String, type: Byte): Long =
        line.toLongOrNull() ?: throw RespProtocolException(
            "Invalid integer for ${type.toInt().toChar()}: '$line'",
        )

    private fun parseLength(line: String, type: Byte): Long =
        line.toLongOrNull() ?: throw RespProtocolException(
            "Invalid length/count for ${type.toInt().toChar()}: '$line'",
        )

    private fun parseDouble(line: String): Double = when (line) {
        "inf" -> Double.POSITIVE_INFINITY
        "-inf" -> Double.NEGATIVE_INFINITY
        "nan" -> Double.NaN
        else -> line.toDoubleOrNull()
            ?: throw RespProtocolException("Invalid double: '$line'")
    }

    private fun parseBoolean(line: String): Boolean = when (line) {
        "t" -> true
        "f" -> false
        else -> throw RespProtocolException("Invalid boolean: '$line'")
    }

    private companion object {
        val TYPE_SIMPLE_STRING: Byte = '+'.code.toByte()
        val TYPE_ERROR: Byte = '-'.code.toByte()
        val TYPE_INTEGER: Byte = ':'.code.toByte()
        val TYPE_BULK_STRING: Byte = '$'.code.toByte()
        val TYPE_ARRAY: Byte = '*'.code.toByte()
        val TYPE_NULL: Byte = '_'.code.toByte()
        val TYPE_BOOLEAN: Byte = '#'.code.toByte()
        val TYPE_DOUBLE: Byte = ','.code.toByte()
        val TYPE_BIG_NUMBER: Byte = '('.code.toByte()
        val TYPE_VERBATIM: Byte = '='.code.toByte()
        val TYPE_SET: Byte = '~'.code.toByte()
        val TYPE_MAP: Byte = '%'.code.toByte()
        val TYPE_PUSH: Byte = '>'.code.toByte()
        val TYPE_BLOB_ERROR: Byte = '!'.code.toByte()

        val CR: Byte = '\r'.code.toByte()
        val LF: Byte = '\n'.code.toByte()
    }
}

private sealed interface Step {
    data object ExpectType : Step

    class Line(val type: Byte) : Step {
        val buf = ByteArrayBuilder()
    }

    class Payload(val type: Byte, val total: Int) : Step {
        val buf = ByteArray(total)
        var filled = 0
    }
}

private sealed interface Frame {
    val expectedCount: Int
    fun toValue(): RespValue
}

private class ArrayFrame(override val expectedCount: Int) : Frame {
    val items = ArrayList<RespValue>()
    override fun toValue(): RespValue = RespValue.ArrayValue(items.toList())
}

private class SetFrame(override val expectedCount: Int) : Frame {
    val items = ArrayList<RespValue>()
    override fun toValue(): RespValue = RespValue.SetValue(items.toList())
}

private class PushFrame(override val expectedCount: Int) : Frame {
    val items = ArrayList<RespValue>()
    override fun toValue(): RespValue = RespValue.Push(items.toList())
}

private class MapFrame(override val expectedCount: Int) : Frame {
    val entries = ArrayList<Pair<RespValue, RespValue>>()
    var pendingKey: RespValue? = null
    override fun toValue(): RespValue = RespValue.MapValue(entries.toList())
}
