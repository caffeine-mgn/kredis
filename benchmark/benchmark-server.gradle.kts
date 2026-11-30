/*
 * Подъём сервера для бенчмарков — прямо из Gradle.
 *
 * ## Зачем в Gradle, а не снаружи
 *
 * Бенчмарк обязан быть воспроизводимым: `./gradlew :benchmark:jvmBenchmark`
 * должен работать на чистой машине, без «а сначала поднимите Redis». Иначе
 * его перестанут запускать через неделю, и числа будут из головы.
 *
 * ## Почему один сервер на все замеры
 *
 * Все клиенты (kredis jvm, kredis linuxX64, Jedis) меряются против ОДНОГО
 * экземпляра с одинаковыми настройками: иначе разница в конфигурации сервера
 * (maxmemory, политика, persist) перевесит разницу в клиентах.
 *
 * ## Как адрес доходит до бенчмарка
 *
 * Через ФАЙЛ, а не переменную окружения.
 *
 * Проверено, что переменные до `NativeBenchmarkExec` не доходят: ни
 * `doFirst { environment(...) }`, ни `withType<Exec>`, ни приведение к
 * `ProcessForkOptions` в `configureEach` не срабатывают — плагин запускает
 * kexe своим способом, и натив идёт на дефолтный 6379 при сервере на 6390.
 * JMH-форк системные свойства родителя тоже не наследует.
 *
 * Файл `build/benchmark-server.txt` читают оба `actual`-реализации
 * `BenchmarkEnv`. Это единственный канал, не зависящий от внутренностей
 * плагина.
 */

val benchmarkPort = 6390
val benchmarkContainer = "kredis-bench"

val serverPortFile = layout.buildDirectory.file("benchmark-server.txt")

/** Какая CLI доступна: podman приоритетнее (он есть на этой машине). */
fun containerCli(): String {
    for (cli in listOf("podman", "docker")) {
        val ok = try {
            ProcessBuilder(cli, "--version").redirectErrorStream(true).start()
                .apply { waitFor() }.exitValue() == 0
        } catch (_: Exception) {
            false
        }
        if (ok) return cli
    }
    throw GradleException("Нужен podman или docker: бенчмарк поднимает сервер сам.")
}

fun runCli(vararg args: String): String {
    val process = ProcessBuilder(*args).redirectErrorStream(true).start()
    val output = process.inputStream.bufferedReader().readText()
    val code = process.waitFor()
    if (code != 0) throw GradleException("${args.joinToString(" ")} → код $code\n$output")
    return output
}

/** Ждать, пока сервер начнёт отвечать на PING. */
fun awaitServer(port: Int, timeoutSeconds: Int = 60) {
    val deadline = System.currentTimeMillis() + timeoutSeconds * 1000
    while (System.currentTimeMillis() < deadline) {
        try {
            java.net.Socket("127.0.0.1", port).use { socket ->
                socket.getOutputStream().write("PING\r\n".encodeToByteArray())
                socket.getOutputStream().flush()
                val reply = ByteArray(64)
                val n = socket.getInputStream().read(reply)
                if (n > 0 && reply.decodeToString(0, n).contains("PONG")) return
            }
        } catch (_: Exception) {
            Thread.sleep(300)
        }
    }
    throw GradleException("Сервер на порту $port не ответил за $timeoutSeconds с")
}

val benchmarkUp by tasks.registering {
    group = "benchmark"
    description = "Поднять Redis для бенчмарков (порт $benchmarkPort)"
    outputs.file(serverPortFile)
    doLast {
        val cli = containerCli()
        runCatching { runCli(cli, "rm", "-f", benchmarkContainer) }
        runCli(
            cli, "run", "-d", "--name", benchmarkContainer,
            "-p", "$benchmarkPort:6379",
            "docker.io/library/redis:7-alpine",
            "redis-server", "--save", "", "--appendonly", "no",
        )
        awaitServer(benchmarkPort)
        val file = serverPortFile.get().asFile
        file.parentFile.mkdirs()
        file.writeText("127.0.0.1:$benchmarkPort")
        logger.lifecycle("[benchmark] сервер поднят: 127.0.0.1:$benchmarkPort")
    }
}

val benchmarkDown by tasks.registering {
    group = "benchmark"
    description = "Убрать контейнер бенчмарка"
    doLast {
        val cli = containerCli()
        runCatching { runCli(cli, "rm", "-f", benchmarkContainer) }
        runCatching { serverPortFile.get().asFile.delete() }
        logger.lifecycle("[benchmark] контейнер убран")
    }
}

/*
 * Связка: поднять сервер → замеры → убрать контейнер.
 * `finalizedBy` срабатывает и при падении замера, поэтому контейнер не
 * останется висеть после неудачного прогона.
 */
tasks.matching { it.name.endsWith("Benchmark") && it.name != "benchmarkDown" }.configureEach {
    dependsOn(benchmarkUp)
    finalizedBy(benchmarkDown)
    doFirst {
        (this as? org.gradle.process.ProcessForkOptions)?.let { fork ->
            fork.environment("BENCHMARK_PORT_FILE", serverPortFile.get().asFile.absolutePath)
        }
    }
}
