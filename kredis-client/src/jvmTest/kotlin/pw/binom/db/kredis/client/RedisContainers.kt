package pw.binom.db.kredis.client

import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.utility.DockerImageName
import java.time.Duration

/**
 * Redis и Valkey в контейнерах, поднимаемых ИЗ JVM-теста (Testcontainers).
 *
 * ## Зачем контейнеры, а не внешний сервер
 *
 * Тесты лежат в `jvmTest`, но проверяют код из `commonMain` — тот самый,
 * что компилируется в нативные таргеты. JVM здесь исполняющая среда, а не
 * цель проверки: раз общего кода больше негде запустить, интеграция идёт
 * через JVM-цель. Контейнер делает прогон самодостаточным: `./gradlew
 * :kredis-client:jvmTest` не требует ни `podman-compose up`, ни заранее
 * поднятого сервера, ни угадывания портов.
 *
 * ## Один контейнер на весь набор
 *
 * `object` в Kotlin инициализируется лениво и один раз на classloader:
 * `redis()` поднимает контейнер при первом обращении, дальше все тестовые
 * классы получают тот же экземпляр. Дальше `testcontainers.reuse` не нужен —
 * переиспользование внутри прогона делает сам object.
 *
 * Порт НЕ маппится на хост фиксированным номером: Testcontainers выдаёт
 * свободный и отдаёт его через `getMappedPort`. Так прогон не конфликтует
 * с Redis, который уже слушает 6379 на машине разработчика.
 */
object RedisContainers {

    /**
     * Остановка — через shutdown hook Testcontainers (Ryuk): контейнер
     * убирается после выхода JVM, даже если тесты упали. Явный `stop()`
     * в `@AfterAll` ломает переиспользование между классами.
     */

    /** Redis 7 — эталонное поведение протокола. */
    val redis: RedisEndpoint by lazy { start("docker.io/library/redis:7-alpine", REDIS_VERSION) }

    /**
     * Valkey 8 — форк с тем же RESP. Один набор тестов обязан пройти на обоих.
     *
     * ⚠️ Имя образа — `docker.io/valkey/valkey`, БЕЗ `/library/`:
     * у Valkey своя организация. С `library/` Docker отвечает 403
     * `requested access to the resource is denied`.
     */
    val valkey: RedisEndpoint by lazy { start("docker.io/valkey/valkey:8-alpine", VALKEY_VERSION) }

    private const val REDIS_VERSION = "7.4.12"
    private const val VALKEY_VERSION = "8.1.12"

    private fun start(image: String, expectedVersion: String): RedisEndpoint {
        val container = GenericContainer(DockerImageName.parse(image))
            .withExposedPorts(6379)
            // Без персистентности: тесты пишут мусорные ключи.
            .withCommand("redis-server", "--save", "", "--appendonly", "no")
            .waitingFor(Wait.forLogMessage(".*Ready to accept connections.*\\n", 1))
            .withStartupTimeout(Duration.ofSeconds(90))

        container.start()

        val endpoint = RedisEndpoint(
            host = container.host,
            port = container.getMappedPort(6379),
            container = container,
        )
        checkVersion(endpoint, expectedVersion)
        return endpoint
    }

    /**
     * Сверить, что поднялся именно ожидаемый сервер.
     *
     * Имя тега — не гарантия: локальный кеш образов может отдать старый
     * `redis:7-alpine`. Если версия не совпала, лучше упасть здесь, чем
     * получить «зелёные» тесты не на том сервере.
     */
    private fun checkVersion(endpoint: RedisEndpoint, expected: String) {
        val raw = endpoint.rawCommand("INFO", "server")
        /*
         * `valkey_version` — ПЕРВЫМ: Valkey для совместимости отдаёт ещё и
         * `redis_version:7.2.4` (номер, на котором он форкнулся). Жадный
         * поиск `(?:redis|valkey)_version` ловит именно redis-строку и
         * объявляет живой Valkey «старым Redis».
         */
        val actual = Regex("""valkey_version:(\S+)""").find(raw)?.groupValues?.get(1)
            ?: Regex("""redis_version:(\S+)""").find(raw)?.groupValues?.get(1)
        require(actual == expected) {
            "Ожидался сервер версии $expected, поднялся ${actual ?: "неизвестный"} " +
                "(${endpoint.host}:${endpoint.port}). Проверь образ: локальный кеш мог отдать старый."
        }
    }
}

/** Адрес живого контейнера. */
data class RedisEndpoint(
    val host: String,
    val port: Int,
    val container: GenericContainer<*>,
) {
    /**
     * Сырой ответ команды — для служебных проверок (версия).
     *
     * Через сокет, а не через `execInContainer`: лишний процесс внутри
     * контейнера не нужен, а ответ приходит уже разобранным кодеком.
     */
    fun rawCommand(vararg args: String): String {
        val socket = java.net.Socket(host, port)
        return socket.use { s ->
            val out = s.getOutputStream()
            val command = buildString {
                append("*${args.size}\r\n")
                args.forEach { append("$${it.encodeToByteArray().size}\r\n$it\r\n") }
            }
            out.write(command.encodeToByteArray())
            out.flush()
            val input = s.getInputStream()
            val buffer = ByteArray(65536)
            val read = input.read(buffer)
            if (read <= 0) "" else buffer.decodeToString(0, read)
        }
    }
}
