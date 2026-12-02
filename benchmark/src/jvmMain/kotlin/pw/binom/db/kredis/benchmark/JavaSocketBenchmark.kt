package pw.binom.db.kredis.benchmark

import kotlinx.benchmark.Benchmark
import kotlinx.benchmark.BenchmarkMode
import kotlinx.benchmark.BenchmarkTimeUnit
import kotlinx.benchmark.Mode
import kotlinx.benchmark.OutputTimeUnit
import kotlinx.benchmark.Scope
import kotlinx.benchmark.Setup
import kotlinx.benchmark.State
import kotlinx.benchmark.TearDown
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Голый `java.net.Socket` — транспорт, на котором работает Jedis.
 *
 * ## Что этот замер решает
 *
 * Он отвечает, стоит ли переписывать транспорт kredis на JVM. Если
 * `java.net.Socket` даёт ~20 мкс (как Jedis), а ktor — ~37, значит разрыв
 * целиком в ktor-network, и лечится он сменой транспорта, а не оптимизацией
 * `execute`. Если и здесь ~37 — виноват не транспорт, и переписывать нечего.
 *
 * Без этого замера «давайте перейдём на java.nio» — это ставка, а не решение.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(BenchmarkTimeUnit.MICROSECONDS)
class JavaSocketBenchmark {

    private lateinit var socket: Socket
    private lateinit var input: BufferedInputStream
    private lateinit var output: BufferedOutputStream
    private lateinit var pingCommand: ByteArray
    private val buffer = ByteArray(256)

    @Setup
    fun setup() {
        socket = Socket().apply {
            tcpNoDelay = true
            connect(InetSocketAddress(BenchmarkEnv.host(), BenchmarkEnv.port()), 5_000)
        }
        input = BufferedInputStream(socket.getInputStream())
        output = BufferedOutputStream(socket.getOutputStream())
        pingCommand = "*1\r\n\$4\r\nPING\r\n".encodeToByteArray()
    }

    @TearDown
    fun tearDown() {
        runCatching { socket.close() }
    }

    /** Тот же PING, минимум слоёв: запись в буфер, flush, чтение. */
    @Benchmark
    fun pingJavaSocket(): Int {
        output.write(pingCommand)
        output.flush()
        var total = 0
        while (total == 0) {
            val n = input.read(buffer)
            if (n <= 0) break
            total = n
        }
        return total
    }
}
