# kredis

> **Язык**: Русский | [English](./README.md)

Клиент Redis для Kotlin Multiplatform. Говорит на протоколе передачи данных,
а не на языке конкретного сервера: **Redis**, **Valkey** и любой
RESP-совместимый форк (KeyDB, Dragonfly, ElastiCache, прокси с тем же
протоколом) работают через один и тот же API.

Кодек реализует **RESP2 и RESP3** по спецификации — без вендорного
Java-клиента, без OkHttp, без Netty, без сторонних Redis-библиотек.

Статус: **alpha**. Ядро и слой соединения проверены на живых Redis 7.4 и
Valkey 8.1; набор команд пополняется.

## Подключение

Опубликовано в Maven Central, группа `pw.binom.db`. Два модуля:

```kotlin
dependencies {
    // Только кодек: модель RESP, парсер, сериализатор — без транспорта.
    // Для тестового сервера, прокси, рекордера трафика, отладчика.
    implementation("pw.binom.db:kredis-core:VERSION")

    // Клиент: соединение и команды. kredis-core тянется транзитивно.
    implementation("pw.binom.db:kredis-client:VERSION")
}
```

Таргетные артефакты (`-jvm`, `-android`, `-linuxx64`, `-linuxarm64`,
`-mingwx64`, `-macosx64`, `-macosarm64`, `-iosarm64`, `-iossimulatorarm64`,
`-tvosarm64`, `-watchosarm64`, `-androidnativearm64`, …) резолвятся из
metadata-артефакта сами — **вручную их не прописывать**.

`VERSION` — текущий релиз; список версий лежит в реестре:

```bash
curl -s "https://repo1.maven.org/maven2/pw/binom/db/kredis-core/maven-metadata.xml" | tail -12
```

> Локальные сборки уходят в домашний Nexus (`caffeine`,
> `http://nexus.xx/repository/caffeine/`, `isAllowInsecureProtocol = true`);
> релизы — в Maven Central.

## Использование

```kotlin
import pw.binom.db.kredis.client.*
import kotlin.time.Duration.Companion.seconds

val config = RedisConfig(
    address = RedisAddress(host = "127.0.0.1", port = 6379),
    credentials = RedisCredentials(password = "secret", database = 0),
    useResp3 = true,
)

openRedisConnection(config).use { connection ->
    connection.execute("SET", "key", "value")
    val reply = connection.execute("GET", "key")   // RespValue.BulkString
    println(reply.stringOrNull)                    // "value"
}
```

Бинарная безопасность по конструкции: `BulkString` несёт `ByteArray`, а не
`String`, поэтому значения с `\0` или `\r\n` проходят через сокет без
порчи.

## Зачем кодек отдельным модулем

В `kredis-core` нет ни сокетов, ни корутин, ни `kotlinx-io`. Парсер RESP —
это автомат над байтами; если он зависит от транспорта, его можно проверить
только с сервером. Здесь он проверяется массивами байт — включая bulk на
4 МБ, скормленный по 4 КБ. Такой тест валит любой парсер, который
перезапускается с начала буфера.

## Транспорт и TLS

`kredis-client` работает через **ktor-network** — сырой TCP во всех
таргетах, плюс TLS.

⚠️ **Ограничение TLS на не-JVM таргетах**: там `ktor-network-tls` даёт
только `serverName` — ни своего `TrustManager`, ни клиентских сертификатов.
Практически: публичные CA и проверка имени хоста работают везде;
**самоподписанные сертификаты кластера и mTLS сейчас только на
JVM/Android**. Свой X.509 trust требует отдельного модуля со своим
TLS-движком — его нет, и KDoc не делает вид, что есть.

## Платформы

| Платформа | Кодек | Клиент | Примечание |
|---|---|---|---|
| JVM | ✓ | ✓ | проверено |
| Android (JVM/ART) | ✓ | ✓ | AAR, `minSdk 24` |
| linuxX64 / linuxArm64 | ✓ | ✓ | серверный Kotlin |
| mingwX64 | ✓ | ✓ | Windows |
| macosX64 / macosArm64 | ✓ | ✓ | |
| iOS / tvOS / watchOS | ✓ | ✓ | |
| Android Native (arm32/arm64/x86/x64) | ✓ | ✓ | |

JS и Wasm нет — намеренно: там нет сырого сокета, а клиент только поверх
WebSocket был бы другой библиотекой с другим контрактом.

## Тестирование

```bash
# Юнит-тесты: парсер, энкодер, валидация конфигов. Сервер не нужен.
./gradlew :kredis-core:jvmTest :kredis-client:jvmTest

# Интеграция с живым сервером. Сначала поднять его:
#   podman run -d -p 6379:6379 docker.io/library/redis:7-alpine
./gradlew :kredis-client:jvmTest -Dkredis.integration=true

# Против Valkey на другом порту:
./gradlew :kredis-client:jvmTest -Dkredis.integration=true -Dkredis.valkey.port=6380
```

Нативные таргеты: `./gradlew :kredis-core:linuxX64Test` (исполняется;
остальные нативные таргеты на Linux-хосте компилируются и линкуются, но
запускаются только на своей ОС).

## Лицензия

Apache License 2.0 — см. [LICENSE](./LICENSE).
