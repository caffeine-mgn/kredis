package pw.binom.db.kredis.client

import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class RedisConfigValidationTest {

    @Test
    fun addressRejectsBlankHost() {
        assertFailsWith<IllegalArgumentException> { RedisAddress(host = "") }
        assertFailsWith<IllegalArgumentException> { RedisAddress(host = "   ") }
    }

    @Test
    fun addressRejectsPortBelowRange() {
        assertFailsWith<IllegalArgumentException> { RedisAddress(host = "localhost", port = 0) }
    }

    @Test
    fun addressRejectsPortAboveRange() {
        assertFailsWith<IllegalArgumentException> { RedisAddress(host = "localhost", port = 65536) }
    }

    @Test
    fun addressAcceptsValidValues() {
        RedisAddress(host = "localhost", port = 6379)
        RedisAddress(host = "redis.local", port = 1, useTls = true)
        RedisAddress(host = "redis.local", port = 65535)
    }

    @Test
    fun credentialsRejectBlankUsername() {
        assertFailsWith<IllegalArgumentException> {
            RedisCredentials(username = "", password = "secret")
        }
        assertFailsWith<IllegalArgumentException> {
            RedisCredentials(username = "   ", password = "secret")
        }
    }

    @Test
    fun credentialsAllowUsernameOnlyWhenPasswordAbsent() {
        RedisCredentials(username = null, password = "secret")
        RedisCredentials(username = "default", password = "secret")
        RedisCredentials()
    }

    @Test
    fun credentialsRejectNegativeDatabase() {
        assertFailsWith<IllegalArgumentException> {
            RedisCredentials(database = -1)
        }
    }

    @Test
    fun configRejectsNonPositiveTimeouts() {
        assertFailsWith<IllegalArgumentException> {
            RedisConfig(
                address = RedisAddress("localhost"),
                connectTimeout = Duration.ZERO,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            RedisConfig(
                address = RedisAddress("localhost"),
                commandTimeout = Duration.ZERO,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            RedisConfig(
                address = RedisAddress("localhost"),
                connectTimeout = (-1).seconds,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            RedisConfig(
                address = RedisAddress("localhost"),
                commandTimeout = (-1).seconds,
            )
        }
    }

    @Test
    fun configAcceptsPositiveTimeouts() {
        RedisConfig(
            address = RedisAddress("localhost"),
            connectTimeout = 1.seconds,
            commandTimeout = 5.seconds,
        )
    }
}
