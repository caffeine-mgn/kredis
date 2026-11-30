package pw.binom.db.kredis.client

import pw.binom.db.kredis.core.RespProtocolException
import pw.binom.db.kredis.core.RespValue
import pw.binom.db.kredis.core.longOrNull
import pw.binom.db.kredis.core.stringOrNull

/** Элементы массивного ответа; `array` или RESP3-`set`. Иначе — ошибка формы. */
internal fun RespValue.arrayItems(command: String): List<RespValue> = when (this) {
    is RespValue.ArrayValue -> items
    is RespValue.SetValue -> items
    else -> throw RespProtocolException("$command вернул не массив: ${describe()}")
}

/**
 * Список строк из массивного ответа. Не-строковые элементы (включая
 * RESP-null) отбрасываются: для строгих случаев есть [requireStringList].
 */
internal fun RespValue.asStringList(): List<String> = when (this) {
    is RespValue.ArrayValue -> items.mapNotNull { it.stringOrNull }
    is RespValue.SetValue -> items.mapNotNull { it.stringOrNull }
    else -> throw RespProtocolException("Ожидался массив строк, пришло: ${describe()}")
}

/** Строгий вариант: любой не-строковый элемент — [RespProtocolException]. */
internal fun RespValue.requireStringList(command: String): List<String> =
    arrayItems(command).map { it.requireString(command) }

/** `Long` из ответа, с внятной ошибкой вместо `ClassCastException`. */
internal fun RespValue.requireLong(command: String): Long =
    longOrNull ?: throw RespProtocolException("$command вернул не целое: ${describe()}")

/** Строка из bulk/simple/verbatim-ответа. */
internal fun RespValue.requireString(command: String): String =
    stringOrNull ?: throw RespProtocolException("$command вернул не строку: ${describe()}")

/** Проверка `+OK`; любая другая форма — [RespProtocolException]. */
internal fun RespValue.requireStatusOk(command: String): Boolean {
    if (this is RespValue.SimpleString && value == "OK") return true
    throw RespProtocolException("$command не вернул OK: ${describe()}")
}

private fun RespValue.describe(): String = when (this) {
    is RespValue.SimpleString -> "SimpleString(\"$value\")"
    is RespValue.BulkString -> "BulkString(${bytes.size} байт)"
    is RespValue.Integer -> "Integer($value)"
    is RespValue.BooleanValue -> "BooleanValue($value)"
    is RespValue.DoubleValue -> "DoubleValue($value)"
    is RespValue.ArrayValue -> "ArrayValue(${items.size})"
    is RespValue.SetValue -> "SetValue(${items.size})"
    is RespValue.MapValue -> "MapValue(${entries.size})"
    RespValue.Null -> "Null"
    is RespValue.Error -> "Error($message)"
    is RespValue.VerbatimString -> "VerbatimString($format, ${bytes.size} байт)"
    is RespValue.Push -> "Push(${items.size})"
    is RespValue.BlobError -> "BlobError(${bytes.size} байт)"
}
