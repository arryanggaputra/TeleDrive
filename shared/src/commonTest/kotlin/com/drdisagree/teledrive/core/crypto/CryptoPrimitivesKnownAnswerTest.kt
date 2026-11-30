package com.drdisagree.teledrive.core.crypto

import com.drdisagree.teledrive.core.io.toHex
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails

/**
 * Vectors produced by javax.crypto on the JVM. Every platform must match them byte for byte, or a
 * drive encrypted on Android could not be opened on iOS.
 */
class CryptoPrimitivesKnownAnswerTest {

    private val key = ByteArray(32) { it.toByte() }
    private val nonce = ByteArray(12) { (0xA0 + it).toByte() }
    private val aad = "teledrive-aad".encodeToByteArray()
    private val plaintext = "The quick brown fox jumps over the lazy dog".encodeToByteArray()

    @Test
    fun aesGcmWithAadMatchesJvm() {
        val sealed = CryptoPrimitives.aesGcmSeal(key, nonce, aad, plaintext)
        assertEquals(GCM_WITH_AAD, sealed.toHex())
        assertContentEquals(plaintext, CryptoPrimitives.aesGcmOpen(key, nonce, aad, sealed))
    }

    @Test
    fun aesGcmWithoutAadMatchesJvm() {
        assertEquals(GCM_WITHOUT_AAD, CryptoPrimitives.aesGcmSeal(key, nonce, null, plaintext).toHex())
    }

    @Test
    fun aesGcmHonoursOffsetAndLength() {
        val padded = byteArrayOf(9, 9, 9) + plaintext + byteArrayOf(7)
        val sealed = CryptoPrimitives.aesGcmSeal(key, nonce, aad, padded, 3, plaintext.size)
        assertEquals(GCM_WITH_AAD, sealed.toHex())
        val framed = byteArrayOf(1, 2) + sealed
        assertContentEquals(
            plaintext,
            CryptoPrimitives.aesGcmOpen(key, nonce, aad, framed, 2, sealed.size)
        )
    }

    @Test
    fun aesGcmRejectsTamperedData() {
        val sealed = CryptoPrimitives.aesGcmSeal(key, nonce, aad, plaintext)
        sealed[5] = (sealed[5] + 1).toByte()
        assertFails { CryptoPrimitives.aesGcmOpen(key, nonce, aad, sealed) }
    }

    @Test
    fun pbkdf2EncodesPasswordAsUtf8LikeTheJvm() {
        val derived = CryptoPrimitives.pbkdf2HmacSha256(
            "pässwörd".toCharArray(),
            "NaCl-salt".encodeToByteArray(),
            iterations = 1000,
            keyBits = 256
        )
        assertEquals(PBKDF2, derived.toHex())
    }

    @Test
    fun streamCryptoRoundTripsAcrossChunks() {
        val crypto = StreamCrypto()
        val data = ByteArray(StreamCrypto.CHUNK_SIZE * 2 + 17) { (it * 31).toByte() }
        val encrypted = okio.Buffer()
        crypto.encryptStream(key, okio.Buffer().write(data), encrypted)
        assertEquals(crypto.storedSize(data.size.toLong()), encrypted.size)
        val decrypted = okio.Buffer()
        crypto.decryptStream(key, encrypted, decrypted)
        assertContentEquals(data, decrypted.readByteArray())
    }

    private companion object {
        const val GCM_WITH_AAD =
            "b270190d34be6bdc0945e5a1680daefe16c32130f8c22f1cef2e49f01ad95575ba136793ce582a1d3bf363" +
                "7d015401912cd7289a489ea7177c6f1f"
        const val GCM_WITHOUT_AAD =
            "b270190d34be6bdc0945e5a1680daefe16c32130f8c22f1cef2e49f01ad95575ba136793ce582a1d3bf363" +
                "af25a0aa0a8f7eef17336963402c1511"
        const val PBKDF2 = "e6a1304313b7a551c4bf9e0bbe64a21aeeabce6e9426830d3b03ff9a1dd0b72c"
    }
}
