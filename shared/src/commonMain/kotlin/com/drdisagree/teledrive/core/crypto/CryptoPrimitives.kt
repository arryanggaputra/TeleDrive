package com.drdisagree.teledrive.core.crypto

/**
 * The few primitives the drive format needs. Every platform must produce byte-identical output,
 * since files encrypted on one device are decrypted on another.
 */
expect object CryptoPrimitives {

    fun randomBytes(size: Int): ByteArray

    /** AES-256-GCM with a 128-bit tag; returns ciphertext followed by the tag. */
    fun aesGcmSeal(
        key: ByteArray,
        nonce: ByteArray,
        aad: ByteArray?,
        plaintext: ByteArray,
        offset: Int = 0,
        length: Int = plaintext.size - offset
    ): ByteArray

    /** Throws when the tag does not verify. */
    fun aesGcmOpen(
        key: ByteArray,
        nonce: ByteArray,
        aad: ByteArray?,
        sealed: ByteArray,
        offset: Int = 0,
        length: Int = sealed.size - offset
    ): ByteArray

    fun pbkdf2HmacSha256(password: CharArray, salt: ByteArray, iterations: Int, keyBits: Int): ByteArray
}
