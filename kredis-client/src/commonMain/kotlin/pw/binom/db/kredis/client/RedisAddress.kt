package pw.binom.db.kredis.client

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
