package com.drdisagree.teledrive.core.crypto

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

actual object CryptoPrimitives {

    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val TAG_BITS = 128
    private val secureRandom = SecureRandom()

    actual fun randomBytes(size: Int): ByteArray = ByteArray(size).also(secureRandom::nextBytes)

    actual fun aesGcmSeal(
        key: ByteArray,
        nonce: ByteArray,
        aad: ByteArray?,
        plaintext: ByteArray,
        offset: Int,
        length: Int
    ): ByteArray = cipher(Cipher.ENCRYPT_MODE, key, nonce, aad).doFinal(plaintext, offset, length)

    actual fun aesGcmOpen(
        key: ByteArray,
        nonce: ByteArray,
        aad: ByteArray?,
        sealed: ByteArray,
        offset: Int,
        length: Int
    ): ByteArray = cipher(Cipher.DECRYPT_MODE, key, nonce, aad).doFinal(sealed, offset, length)

    actual fun pbkdf2HmacSha256(
        password: CharArray,
        salt: ByteArray,
        iterations: Int,
        keyBits: Int
    ): ByteArray {
        val spec = PBEKeySpec(password, salt, iterations, keyBits)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun cipher(mode: Int, key: ByteArray, nonce: ByteArray, aad: ByteArray?): Cipher =
        Cipher.getInstance(TRANSFORMATION).apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            if (aad != null) updateAAD(aad)
        }
}
