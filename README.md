# kredis

> **Language**: English | [Русский](./README.ru.md)

Redis client for Kotlin Multiplatform. Speaks the wire protocol, not a
particular server: **Redis**, **Valkey**, and every RESP-compatible fork
(KeyDB, Dragonfly, ElastiCache, Redis-compatible proxies) work through the
same API.

The codec implements **RESP2 and RESP3** from the specification — no vendored
Java client, no OkHttp, no Netty, no third-party Redis library.

Status: **alpha**. Core codec and connection layer are tested against real
Redis 7.4 and Valkey 8.1; the command surface is still growing.

## Installation

Published to Maven Central under `pw.binom.db`. Two modules:

```kotlin
dependencies {
    // Codec only: RESPVALUES + parser + serializer, no transport.
    // For a test server, proxy, traffic recorder or debugger.
    implementation("pw.binom.db:kredis-core:VERSION")

    // Client: connection, commands. Pulls kredis-core transitively.
    implementation("pw.binom.db:kredis-client:VERSION")
}
```

Target artifacts (`-jvm`, `-android`, `-linuxx64`, `-linuxarm64`, `-mingwx64`,
`-macosx64`, `-macosarm64`, `-iosarm64`, `-iossimulatorarm64`, `-tvosarm64`,
`-watchosarm64`, `-androidnativearm64`, …) are resolved from the metadata
artifact automatically — **do not declare them by hand**.

`VERSION` — the current release; the list lives in the registry:

```bash
curl -s "https://repo1.maven.org/maven2/pw/binom/db/kredis-core/maven-metadata.xml" | tail -12
```

> Local builds go to the home Nexus (`caffeine`, `http://nexus.xx/repository/caffeine/`,
> `isAllowInsecureProtocol = true`); releases are published to Maven Central.

## Usage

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

Binary-safe by construction: `BulkString` carries `ByteArray`, never a
`String`, so values containing `\0` or `\r\n` survive the round trip.

## Why the codec is a separate module

`kredis-core` has no sockets, no coroutines, no `kotlinx-io`. A RESP parser is
a state machine over bytes; making it depend on a transport means it can only
be tested with a server. Here it is tested with byte arrays — including a
4 MB bulk delivered in 4 KB chunks, which fails any parser that restarts from
the beginning of its buffer.

## Transport and TLS

`kredis-client` uses **ktor-network** — raw TCP in every target, plus TLS.

⚠️ **TLS limitation on non-JVM targets**: `ktor-network-tls` exposes only
`serverName` there — no custom `TrustManager`, no client certificates. So:
public CAs and standard hostname verification work everywhere; **self-signed
cluster certificates and mTLS currently work on JVM/Android only**. Custom
X.509 trust requires a separate module with its own TLS engine — not shipped
yet, and the KDoc does not pretend otherwise.

## Platforms

| Platform | Codec | Client | Note |
|---|---|---|---|
| JVM | ✓ | ✓ | tested |
| Android (JVM/ART) | ✓ | ✓ | AAR, `minSdk 24` |
| linuxX64 / linuxArm64 | ✓ | ✓ | server-side Kotlin |
| mingwX64 | ✓ | ✓ | Windows |
| macosX64 / macosArm64 | ✓ | ✓ | |
| iOS / tvOS / watchOS | ✓ | ✓ | |
| Android Native (arm32/arm64/x86/x64) | ✓ | ✓ | |

No JS, no Wasm — deliberate: there is no raw socket on those targets, and a
WebSocket-only client would be a different library with a different contract.

## Testing

```bash
# Unit tests: parser, encoder, config validation. No server needed.
./gradlew :kredis-core:jvmTest :kredis-client:jvmTest

# Integration: real server. Start one first:
#   podman run -d -p 6379:6379 docker.io/library/redis:7-alpine
./gradlew :kredis-client:jvmTest -Dkredis.integration=true

# Against Valkey on another port:
./gradlew :kredis-client:jvmTest -Dkredis.integration=true -Dkredis.valkey.port=6380
```

Native targets: `./gradlew :kredis-core:linuxX64Test` (runs; other native
targets compile and link on a Linux host but execute only on their own OS).

## License

Apache License 2.0 — see [LICENSE](./LICENSE).
