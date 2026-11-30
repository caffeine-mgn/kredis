package pw.binom.db.kredis.benchmark

/**
 * Адрес сервера для замеров, задаваемый платформенно.
 *
 * ## Порядок источников
 *
 * 1. `BENCHMARK_HOST` / `BENCHMARK_PORT` — переменные окружения (ручной запуск).
 * 2. Файл `BENCHMARK_PORT_FILE` — туда пишет Gradle-задача `benchmarkUp`.
 *    Это ОСНОВНОЙ канал для `./gradlew :benchmark:jvmBenchmark`: JMH-форк
 *    системные свойства родителя не наследует, а плагин нативного бенчмарка
 *    не даёт задать окружение вовсе (проверено).
 * 3. LOCALHOST:6379 — если ничего не задано (сервер уже поднят вручную).
 */
expect object BenchmarkEnv {
    fun host(): String
    fun port(): Int
}

/**
 * Разбор содержимого файла `<host>:<port>`.
 *
 * Общий код для обеих платформ: чтение файла — единственное, что различается,
 * а формат должен трактоваться одинаково, иначе JVM и натив поедут на разные
 * порты.
 */
internal fun parseServerFile(content: String): Pair<String, Int>? {
    val trimmed = content.trim()
    val colon = trimmed.lastIndexOf(':')
    if (colon <= 0) return null
    val host = trimmed.substring(0, colon)
    val port = trimmed.substring(colon + 1).toIntOrNull() ?: return null
    return host to port
}
