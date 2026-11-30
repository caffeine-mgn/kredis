package pw.binom.db.kredis.client

import kotlinx.coroutines.runBlocking

/**
 * Общие помощники интеграционных тестов.
 *
 * ## Почему `runBlocking`, а не `runTest`
 *
 * Здесь тестируется настоящий сокет: `runTest` подменяет диспетчер
 * виртуальным временем и не даёт реальному вводу-выводу работать как надо.
 * Блокирующий мост — то, что нужно, и он исполняется на JVM, где проблемы
 * `runBlocking` на нативе (дедлок `BlockingEventLoop`) не действуют.
 */
internal fun runBlockingTest(block: suspend () -> Unit) {
    runBlocking { block() }
}

/**
 * Гейт интеграционных тестов.
 *
 * Проверка внутри тела, а не аннотацией на классе: `@EnabledIfSystemProperty`
 * из JUnit не действует на методах, помеченных `kotlin.test.Test`, и молча
 * даёт SKIPPED даже при `-Dkredis.integration=true`. Проверено.
 */
internal fun assumeIntegrationEnabled() {
    org.junit.Assume.assumeTrue(
        "kredis.integration=true требуется: поднимает контейнеры Testcontainers",
        System.getProperty("kredis.integration") == "true",
    )
}

/** Уникальный ключ теста: прогоны не мешают друг другу даже на общем сервере. */
internal fun uniqueKey(scope: String) = "kredis:it:$scope:${kotlin.random.Random.nextLong()}"
