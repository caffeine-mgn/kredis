package pw.binom.db.kredis.client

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
