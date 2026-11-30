package pw.binom.db.kredis.benchmark

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.refTo
import kotlinx.cinterop.toKString
import platform.posix.fclose
import platform.posix.fgets
import platform.posix.fopen
import platform.posix.getenv

/**
 * Натив: окружение → файл от Gradle → дефолт.
 *
 * `System.getProperty` здесь нет, а `NativeBenchmarkExec` не даёт задать
 * окружение из Gradle (проверено), поэтому основной канал — файл
 * `build/benchmark-server.txt`, путь к которому приходит в
 * `BENCHMARK_PORT_FILE`.
 */
@OptIn(ExperimentalForeignApi::class)
actual object BenchmarkEnv {

    private val fromFile: Pair<String, Int>? by lazy {
        val path = getenv("BENCHMARK_PORT_FILE")?.toKString() ?: return@lazy null
        readFirstLine(path)?.let { parseServerFile(it) }
    }

    actual fun host(): String =
        getenv("BENCHMARK_HOST")?.toKString() ?: fromFile?.first ?: "127.0.0.1"

    actual fun port(): Int =
        getenv("BENCHMARK_PORT")?.toKString()?.toIntOrNull()
            ?: fromFile?.second
            ?: 6379

    /** Первая строка файла. `fopen`/`fgets` — переносимо для всех нативных целей. */
    private fun readFirstLine(path: String): String? {
        val file = fopen(path, "r") ?: return null
        try {
            val buffer = ByteArray(256)
            val read = fgets(buffer.refTo(0), buffer.size, file) ?: return null
            return read.toKString()
        } finally {
            fclose(file)
        }
    }
}
