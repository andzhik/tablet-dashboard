package dev.tabletdashboard

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

object Pins {
    private const val ITERATIONS = 20_000

    fun isValid(pin: String) = pin.length in 6..12 && pin.all { it in '0'..'9' }

    fun hash(pin: String): String {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        return "${hex(salt)}:${hex(derive(pin, salt))}"
    }

    fun verify(pin: String, stored: String): Boolean {
        if (pin.isEmpty()) return false
        val (salt, hash) = stored.split(':').map(::bytes)
        return same(derive(pin, salt), hash)
    }

    fun same(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    // SHA-1 is the only PBKDF2 variant on Android 7.0.
    private fun derive(pin: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
            .generateSecret(PBEKeySpec(pin.toCharArray(), salt, ITERATIONS, 160)).encoded
}
