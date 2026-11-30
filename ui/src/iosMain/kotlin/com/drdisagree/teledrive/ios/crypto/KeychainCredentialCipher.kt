package com.drdisagree.teledrive.ios.crypto

import com.drdisagree.teledrive.core.crypto.CredentialCipher
import com.drdisagree.teledrive.core.crypto.CryptoPrimitives
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Foundation.create
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecValueData
import platform.posix.memcpy

/**
 * The master key lives in the keychain, readable after first unlock so background backups work,
 * and never leaves this device. Each blob is nonce || AES-GCM(ciphertext || tag).
 *
 * Read on every use for the same reason as the desktop cipher: a wipe removes the key, and a cached
 * copy would keep sealing credentials nobody can open later.
 */
@OptIn(ExperimentalForeignApi::class)
class KeychainCredentialCipher : CredentialCipher {

    private val lock = SynchronizedObject()

    override fun encrypt(plaintext: ByteArray): ByteArray {
        val nonce = CryptoPrimitives.randomBytes(NONCE_SIZE)
        val sealed = CryptoPrimitives.aesGcmSeal(masterKey(), nonce, null, plaintext)
        return nonce + sealed
    }

    override fun decrypt(ciphertext: ByteArray): ByteArray {
        require(ciphertext.size > NONCE_SIZE) { "Ciphertext too short" }
        val nonce = ciphertext.copyOfRange(0, NONCE_SIZE)
        return CryptoPrimitives.aesGcmOpen(masterKey(), nonce, null, ciphertext, NONCE_SIZE)
    }

    /**
     * A new key is made only when none exists. Any other keychain failure, such as a read before
     * first unlock, is an error: replacing the key then would orphan every sealed credential.
     */
    private fun masterKey(): ByteArray = synchronized(lock) {
        val (status, stored) = read()
        when {
            status == errSecSuccess && stored?.size == KEY_SIZE -> stored
            status == errSecItemNotFound || (status == errSecSuccess && stored?.size != KEY_SIZE) ->
                CryptoPrimitives.randomBytes(KEY_SIZE).also { fresh ->
                    delete()
                    check(store(fresh)) { "Could not store the credential key in the keychain" }
                }

            else -> error("Keychain unavailable (status $status)")
        }
    }

    private fun read(): Pair<Int, ByteArray?> = memScoped {
        val query = baseQuery()
        CFDictionaryAddValue(query, kSecReturnData, kCFBooleanTrue)
        CFDictionaryAddValue(query, kSecMatchLimit, kSecMatchLimitOne)
        val result = alloc<CFTypeRefVar>()
        val status = SecItemCopyMatching(query, result.ptr)
        CFRelease(query)
        if (status != errSecSuccess) return@memScoped status to null
        status to (CFBridgingRelease(result.value) as? NSData)?.toByteArray()
    }

    private fun store(key: ByteArray): Boolean {
        val query = baseQuery()
        val data = key.toNSData()
        val retained = CFBridgingRetain(data)
        CFDictionaryAddValue(query, kSecValueData, retained)
        CFDictionaryAddValue(query, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
        val status = SecItemAdd(query, null)
        CFRelease(retained)
        CFRelease(query)
        return status == errSecSuccess
    }

    private fun delete() {
        val query = baseQuery()
        SecItemDelete(query)
        CFRelease(query)
    }

    private fun baseQuery(): CFMutableDictionaryRef {
        val query = CFDictionaryCreateMutable(
            null,
            0,
            kCFTypeDictionaryKeyCallBacks.ptr,
            kCFTypeDictionaryValueCallBacks.ptr
        )!!
        CFDictionaryAddValue(query, kSecClass, kSecClassGenericPassword)
        val service = CFBridgingRetain(SERVICE)
        val account = CFBridgingRetain(ACCOUNT)
        CFDictionaryAddValue(query, kSecAttrService, service)
        CFDictionaryAddValue(query, kSecAttrAccount, account)
        CFRelease(service)
        CFRelease(account)
        return query
    }

    /** Removes the key so a wiped install starts over. */
    fun wipe() = synchronized(lock) { delete() }

    private companion object {
        const val SERVICE = "com.drdisagree.teledrive.credentials"
        const val ACCOUNT = "master-key"
        const val KEY_SIZE = 32
        const val NONCE_SIZE = 12
    }
}

@OptIn(ExperimentalForeignApi::class)
internal fun NSData.toByteArray(): ByteArray {
    val size = length.toInt()
    if (size == 0) return ByteArray(0)
    return ByteArray(size).also { bytes ->
        bytes.usePinned { memcpy(it.addressOf(0), this.bytes, length) }
    }
}

@OptIn(ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)
internal fun ByteArray.toNSData(): NSData = if (isEmpty()) {
    NSData()
} else {
    usePinned { NSData.create(bytes = it.addressOf(0), length = size.toULong()) }
}
