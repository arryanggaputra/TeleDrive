package com.drdisagree.teledrive.core.crypto

import dev.whyoleg.cryptography.BinarySize.Companion.bits
import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.DelicateCryptographyApi
import dev.whyoleg.cryptography.algorithms.AES
import dev.whyoleg.cryptography.algorithms.PBKDF2
import dev.whyoleg.cryptography.algorithms.SHA256
import dev.whyoleg.cryptography.random.CryptographyRandom

@OptIn(DelicateCryptographyApi::class)
actual object CryptoPrimitives {

    private val provider = CryptographyProvider.Default
    private val aesGcm = provider.get(AES.GCM)
    private val pbkdf2 = provider.get(PBKDF2)

    actual fun randomBytes(size: Int): ByteArray = CryptographyRandom.nextBytes(size)

    actual fun aesGcmSeal(
        key: ByteArray,
        nonce: ByteArray,
        aad: ByteArray?,
        plaintext: ByteArray,
        offset: Int,
        length: Int
    ): ByteArray = cipher(key).encryptWithIvBlocking(
        iv = nonce,
        plaintext = slice(plaintext, offset, length),
        associatedData = aad
    )

    actual fun aesGcmOpen(
        key: ByteArray,
        nonce: ByteArray,
        aad: ByteArray?,
        sealed: ByteArray,
        offset: Int,
        length: Int
    ): ByteArray = cipher(key).decryptWithIvBlocking(
        iv = nonce,
        ciphertext = slice(sealed, offset, length),
        associatedData = aad
    )

    actual fun pbkdf2HmacSha256(
        password: CharArray,
        salt: ByteArray,
        iterations: Int,
        keyBits: Int
    ): ByteArray {
        val passwordBytes = password.concatToString().encodeToByteArray()
        return try {
            pbkdf2.secretDerivation(
                digest = SHA256,
                iterations = iterations,
                outputSize = keyBits.bits,
                salt = salt
            ).deriveSecretToByteArrayBlocking(passwordBytes)
        } finally {
            passwordBytes.fill(0)
        }
    }

    private fun cipher(key: ByteArray) =
        aesGcm.keyDecoder().decodeFromByteArrayBlocking(AES.Key.Format.RAW, key).cipher()

    private fun slice(bytes: ByteArray, offset: Int, length: Int): ByteArray =
        if (offset == 0 && length == bytes.size) bytes else bytes.copyOfRange(offset, offset + length)
}
