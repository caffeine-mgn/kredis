# TASK-03: kredis-client — соединение поверх ktor-network

## Границы заказа

Файлы только в `kredis-client/src/commonMain/kotlin/pw/binom/db/kredis/client/`
и тесты в `kredis-client/src/commonTest/kotlin/...` + `kredis-client/src/jvmTest/kotlin/...`.
Зависит от `kredis-core` (уже подключён как `api(project(":kredis-core"))`).
НЕ менять `build.gradle.kts` (ktor-network, ktor-network-tls, coroutines уже в
зависимостях). НЕ менять `kredis-core`.

## Что делает этот заказ

Соединение: TCP (и TLS) через `ktor-network`, поверх него —
`RespDecoder`/`encodeCommand` из ядра. Команды — следующим заказом.

## 1. `RedisAddress.kt` — адрес

```kotlin
package pw.binom.db.kredis.client

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Адрес сервера Redis/Valkey.
 *
 * `useTls` по умолчанию false: REDIS в контейнере или в LAN — почти всегда
 * без TLS, а публичный TLS-порт требует сертификата. Явное включение лучше
 * молчаливого падения на handshake.
 *
 * ⚠️ Ограничение TLS в KMP: на не-JVM `ktor-network-tls` даёт только
 * `serverName`, без trustManager и клиентских сертификатов. Свои CA и mTLS
 * появятся отдельным модулем. Не обещать в KDoc того, чего нет.
 */
data class RedisAddress(
    val host: String,
    val port: Int = 6379,
    val useTls: Boolean = false,
) {
    init {
        require(host.isNotBlank()) { "host не может быть пустым" }
        require(port in 1..65535) { "port вне диапазона 1..65535: $port" }
    }
}
```

## 2. `RedisCredentials.kt` — аутентификация

```kotlin
/**
 * Параметры аутентификации.
 *
 * Различать три случая обязательно:
 *  - нет аутентификации (`null`) — открытый сервер (dev, локальный);
 *  - только пароль — классический `AUTH <pass>` из redis.conf `requirepass`;
 *  - ACL-пользователь — Redis 6+ `AUTH <user> <pass>`; Valkey и форки так же.
 *
 * `SELECT` — номер базы (0..15 по умолчанию). Redis Cluster базу не
 * поддерживает: там всегда 0, и клиент не должен молча слать SELECT.
 */
data class RedisCredentials(
    val username: String? = null,
    val password: String? = null,
    val database: Int = 0,
) {
    init {
        require(password == null || username == null || username.isNotBlank()) {
            "username пустой: либо null (только пароль), либо непустая строка"
        }
        require(database >= 0) { "database не может быть отрицательной" }
    }
}
```

## 3. `RedisConfig.kt` — настройки соединения

```kotlin
/**
 * Настройки одного соединения.
 *
 * Никаких таймаутов «на всё»: у подключения, у команды и у закрытия разные
 * причины и разные разумные значения.
 */
data class RedisConfig(
    val address: RedisAddress,
    val credentials: RedisCredentials = RedisCredentials(),
    /** Таймаут установки TCP+TLS. */
    val connectTimeout: Duration = 10.seconds,
    /** Таймаут одной команды (запись + чтение ответа). */
    val commandTimeout: Duration = 30.seconds,
    /** Ждать ли ответа `PING` при открытии. `false` — ленивая проверка. */
    val validateOnOpen: Boolean = true,
    /** Клиентское имя в `CLIENT SETNAME` — видно в `CLIENT LIST`. */
    val clientName: String? = null,
    /**
     * Писать ли `HELLO 3` при открытии.
     *
     * RESP3 нужен для push-сообщений (pub/sub без отдельного соединения),
     * клиентского кеша и типов map/set/double. `false` — остаться на RESP2,
     * например для старого прокси или чтобы не ломать контракт тестов.
     */
    val useResp3: Boolean = true,
) {
    init {
        require(connectTimeout.isPositive()) { "connectTimeout должен быть > 0" }
        require(commandTimeout.isPositive()) { "commandTimeout должен быть > 0" }
    }
}
```

## 4. `RedisConnection.kt` — соединение и его состояния

```kotlin
/**
 * Одно соединение с сервером.
 *
 * ## Почему одно соединение = один «диалог»
 *
 * RESP не имеет идентификаторов запросов: ответы идут строго в порядке
 * запросов. Значит на одном сокете нельзя параллельно ждать два ответа —
 * их нечем различить. Поэтому в соединении ровно один «в полёте»:
 * операция берёт блокировку, пишет команду, читает ответ, отпускает.
 * Параллелизм достигается ПУЛОМ соединений, а не мультиплексированием
 * (мультиплексирование есть только в RESP3 push и в кластерных прокси —
 * это отдельная история, не для базового клиента).
 *
 * ## Состояние
 *
 * `open()` — установить сокет, пройти AUTH/SELECT/HELLO. `close()` —
 * закрыть. После `close()` любой вызов бросает [RedisConnectionException].
 * Повторный `close()` — no-op (не бросать: `use {}` вызывает его дважды при
 * исключении внутри блока).
 */
class RedisConnection internal constructor(...) : AutoCloseable {

    /** Готово принимать команды. */
    val isOpen: Boolean

    /** Версия сервера из `HELLO`, если RESP3 включён и сервер её отдал. */
    val serverVersion: String?

    /** Выбранная база. */
    val database: Int

    /** Отправить готовый набор аргументов и вернуть разобранный ответ. */
    suspend fun execute(args: List<ByteArray>): RespValue

    /** То же, но команда задаётся строками (UTF-8). */
    suspend fun execute(vararg args: String): RespValue

    override fun close()
}
```

### Фабрика

```kotlin
/**
 * Открыть соединение.
 *
 * suspend, потому что TCP-коннект и TLS-handshake — suspend-операции.
 * Конструктор suspend быть не может, поэтому точка входа — эта функция.
 */
suspend fun openRedisConnection(config: RedisConfig): RedisConnection
```

## Требования к реализации

### Транспорт

```kotlin
val selector = SelectorManager()           // или переданный снаружи — см. ниже
val socket = aSocket(selector).tcp().connect(host, port)   // с таймаутом
// TLS: socket.tls { serverName = host }
```

- **Таймаут коннекта** — `withTimeout(config.connectTimeout)`. Обязательно
  закрывать сокет при таймауте/исключении, иначе утечка дескрипторов.
- **Чтение и запись** — `socket.openReadChannel()` / `openWriteChannel()`
  (`ByteReadChannel`/`ByteWriteChannel` из `io.ktor.utils.io`). Читать в
  буфер (`ByteArray(8192)`), скармливать `RespDecoder.feed`, забирать
  `next()` до получения одного значения.
- **Запись** — `writeFully(encodeCommand(args))`, затем `flush()`.
- `SelectorManager` инжектировать параметром с дефолтом
  `SelectorManager()`: в тестах это позволяет управлять жизненным циклом,
  а на нативе — не плодить менеджеры. Закрывать менеджер, только если он
  создан внутри (флаг владения).

### Открытие (порядок)

1. TCP (и TLS, если `useTls`).
2. `AUTH` — если `credentials.password != null`. С `username` — три
   аргумента, без него — два.
3. `HELLO 3` — если `useResp3`. Ответ — map; взять оттуда `version`
   (ключ `version`, значение — bulk/simple строка) в `serverVersion`.
   ⚠️ `HELLO` сам делает AUTH, если передать `AUTH user pass` — но проще
   и надёжнее: `HELLO 3` без кредов, затем `AUTH`, если нужно. Порядок
   должен работать и на сервере с `requirepass`, и без.
   Если сервер ответил ошибкой «unknown command» — это RESP2-only сервер
   (или прокси): не падать, остаться на RESP2, `useResp3` считать
   несостоявшимся. Это норма, а не сбой.
4. `SELECT <db>` — если `database != 0`.
5. `CLIENT SETNAME <name>` — если `clientName != null`.
6. `PING` — если `validateOnOpen`.

Любая ошибка на шагах 1–6 → закрыть сокет и бросить
[RedisConnectionException] (для сетевых) либо [RedisCommandException] (для
`-ERR`/`-NOAUTH`), не оставляя открытых дескрипторов.

### Чтение ответа

```
suspend fun readValue(): RespValue {
    // цикл: пробуем next(); если null — читаем из канала; если канал EOF —
    // RedisConnectionException("соединение закрыто сервером")
}
```

- **Push-сообщения.** В RESP3 `>` может прийти ВНЕ ответа (pub/sub). Пока
  подписки нет, при разборе ответа на команду `Push` — это ошибка
  протокола («неожиданный push»), а не тихий сброс: иначе ответ команды
  потеряется и следующий вызов прочитает чужой ответ. Явно и с текстом.
- **`-` (Error) в ответ на команду** → `RedisCommandException(code, detail)`.
  Разбор: `code` — до первого пробела, `detail` — остаток. Если пробела
  нет — весь текст в `code`, `detail` пустой.
- **Таймаут команды** — `withTimeout(config.commandTimeout)` вокруг
  write+read. При таймауте соединение НЕИСПРАВНО (в сокете может остаться
  полуответ): пометить битым и закрыть, бросить
  [RedisConnectionException]. Не отдавать сокет в пул «как есть».

### Запреты

- Никаких глобальных `Mutex`/`runBlocking` в публичном API.
- Не использовать `Dispatchers.IO` (internal на native). Только
  `Dispatchers.Default` или диспетчер вызывающего.
- `close()` синхронный: внутри `selector.close()`/`socket.close()` —
  они не suspend. Не звать suspend-функции из `close()`.

## Тесты этого заказа

`commonTest` — без сети, только валидация:
1. `RedisAddress` бросает на пустом host, порт 0, порт 65536.
2. `RedisCredentials` бросает на пустом username (не null).
3. `RedisConfig` бросает на нулевых таймаутах.

`jvmTest` — интеграция с настоящим сервером (Testcontainers **не**
использовать: podman на хосте, `docker-java` капризен; берём внешний
адрес из системного свойства):

```kotlin
@EnabledIfSystemProperty(named = "kredis.integration", matches = "true")
class RedisIntegrationTest {
    private val host = System.getProperty("kredis.host", "127.0.0.1")
    private val port = System.getProperty("kredis.port", "6379").toInt()

    @Test
    fun ping() = runBlocking {
        val cfg = RedisConfig(RedisAddress(host, port), useResp3 = false)
        openRedisConnection(cfg).use { c ->
            assertEquals(RespValue.SimpleString("PONG"), c.execute("PING"))
        }
    }

    @Test
    fun hello3GivesVersion() = runBlocking { ... serverVersion != null ... }

    @Test
    fun unknownCommandGivesRedisCommandException() = runBlocking {
        // execute("NOSUCHCOMMAND") → RedisCommandException, code == "ERR"
    }
}
```

Запуск: `./gradlew :kredis-client:jvmTest -Dkredis.integration=true`.
