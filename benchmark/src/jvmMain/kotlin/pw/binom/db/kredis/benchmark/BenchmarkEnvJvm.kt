package pw.binom.db.kredis.benchmark

import java.io.File

/**
 * JVM: окружение → файл, который пишет Gradle → системное свойство → дефолт.
 *
 * Порядок именно такой: файл идёт ДО системного свойства, потому что
 * `-D` из Gradle до JMH-форка не доезжает (проверено), а файл доезжает.
 */
actual object BenchmarkEnv {
    private val fromFile: Pair<String, Int>? by lazy {
        val path = System.getenv("BENCHMARK_PORT_FILE") ?: return@lazy null
        val file = File(path)
        if (!file.isFile) return@lazy null
        parseServerFile(file.readText())
    }

    actual fun host(): String =
        System.getenv("BENCHMARK_HOST")
            ?: fromFile?.first
            ?: System.getProperty("benchmark.host")
            ?: "127.0.0.1"

    actual fun port(): Int =
        System.getenv("BENCHMARK_PORT")?.toIntOrNull()
            ?: fromFile?.second
            ?: System.getProperty("benchmark.port")?.toIntOrNull()
            ?: 6379
}
