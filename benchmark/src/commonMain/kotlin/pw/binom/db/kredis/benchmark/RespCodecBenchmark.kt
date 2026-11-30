package pw.binom.db.kredis.benchmark

import kotlinx.benchmark.Benchmark
import kotlinx.benchmark.BenchmarkMode
import kotlinx.benchmark.BenchmarkTimeUnit
import kotlinx.benchmark.Measurement
import kotlinx.benchmark.Mode
import kotlinx.benchmark.OutputTimeUnit
import kotlinx.benchmark.Scope
import kotlinx.benchmark.Setup
import kotlinx.benchmark.State
import pw.binom.db.kredis.core.RespDecoder
import pw.binom.db.kredis.core.RespValue
import pw.binom.db.kredis.core.encodeCommandStrings
import pw.binom.db.kredis.core.encodeValue

/**
 * Кодек RESP: то, что работает БЕЗ сети.
 *
 * ## Зачем это отдельно от сетевых бенчмарков
 *
 * Сетевой бенчмарк измеряет сумму: наш кодек + ktor + ядро ОС + сам Redis.
 * Разница между клиентами там тонет в задержке сокета, и «мы быстрее на 5%»
 * ничего не значит. Кодек — единственная часть, где наша работа видна
 * целиком, поэтому его надо мерить отдельно и на одинаковых данных.
 *
 * ## Почему данные одинаковые для всех методов
 *
 * Все бенчмарки в этом классе едят один и тот же провод (`wire`): массив на
 * 100 bulk-значений с payload 32 байта. Если каждый метод строил бы свой
 * вход, сравнение «декодер vs энкодер» было бы бессмысленным.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(BenchmarkTimeUnit.MICROSECONDS)
class RespCodecBenchmark {

    /** Провод: `*100` из bulk-строк по 32 байта — типичный ответ MGET. */
    private lateinit var wire: ByteArray

    /** Готовые аргументы команды — чтобы измерять энкодер, а не сборку списка. */
    private lateinit var commandArgs: List<String>

    /** Значение для сериализации: массив из 100 bulk-строк. */
    private lateinit var valueToEncode: RespValue

    @Setup
    fun setup() {
        val items = 100
        val payload = "0123456789abcdef0123456789abcdef"
        val sb = StringBuilder()
        sb.append("*$items\r\n")
        repeat(items) { sb.append("\$${payload.length}\r\n$payload\r\n") }
        wire = sb.toString().encodeToByteArray()

        commandArgs = listOf("SET", "benchmark:key", "0123456789abcdef0123456789abcdef")
        valueToEncode = RespValue.ArrayValue(
            List(items) { RespValue.BulkString(payload.encodeToByteArray()) },
        )
    }

    /**
     * Разбор всего провода. Главный замер: именно это делается на каждый
     * ответ сервера.
     */
    @Benchmark
    fun decodeArrayOfBulk(): Int {
        val decoder = RespDecoder()
        decoder.feed(wire)
        var count = 0
        while (true) {
            val value = decoder.next() ?: break
            count += (value as RespValue.ArrayValue).items.size
        }
        return count
    }

    /**
     * Построение команды `SET`. Замер аллокаций и склейки: энкодер обязан
     * писать в один буфер, а не конкатенировать строки.
     */
    @Benchmark
    fun encodeSetCommand(): Int = encodeCommandStrings(commandArgs).size

    /** Сериализация значения — обратная операция к `decodeArrayOfBulk`. */
    @Benchmark
    fun encodeArrayValue(): Int = encodeValue(valueToEncode).size

    /**
     * Разбор по 4 КБ кусками: проверяет, что инкрементальность не стоит
     * дороже целого разбора. Если этот замер кратно хуже `decodeArrayOfBulk`,
     * значит компакция буфера сделана квадратично.
     */
    @Benchmark
    fun decodeInChunks(): Int {
        val decoder = RespDecoder()
        val chunk = 4096
        var offset = 0
        var count = 0
        while (offset < wire.size) {
            val n = minOf(chunk, wire.size - offset)
            decoder.feed(wire, offset, n)
            offset += n
            while (true) {
                val value = decoder.next() ?: break
                count += (value as RespValue.ArrayValue).items.size
            }
        }
        return count
    }
}
