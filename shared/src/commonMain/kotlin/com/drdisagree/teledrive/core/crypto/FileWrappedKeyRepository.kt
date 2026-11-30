package com.drdisagree.teledrive.core.crypto

import com.drdisagree.teledrive.core.common.SafeLog
import com.drdisagree.teledrive.core.files.AppStoragePaths
import com.drdisagree.teledrive.core.io.delete
import com.drdisagree.teledrive.core.io.exists
import com.drdisagree.teledrive.core.io.mkdirs
import com.drdisagree.teledrive.core.io.parentFile
import com.drdisagree.teledrive.core.io.readBytes
import com.drdisagree.teledrive.core.io.writeBytes
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import okio.Path

class FileWrappedKeyRepository(
    private val storagePaths: AppStoragePaths,
    private val cipher: CredentialCipher
) : WrappedKeyRepository {

    private val cache = mutableMapOf<String, ByteArray>()
    private val recreated = mutableSetOf<String>()
    private val lock = SynchronizedObject()

    /**
     * The Keystore cannot unwrap keys of a restored copy; disposable keys are minted again, the
     * content key never is.
     */
    override fun getOrCreate(name: String, sizeBytes: Int): ByteArray = synchronized(lock) {
        cachedOrNull(name)?.let { return it }
        val file = keyFile(name)
        if (file.exists()) {
            val stored = runCatching { cipher.decrypt(file.readBytes()) }.getOrNull()
            if (stored != null) {
                cache[name] = stored
                return stored
            }
            SafeLog.w(TAG, "Wrapped key $name cannot be unwrapped on this device")
            if (name !in RECREATABLE) throw KeyUnavailableException(name)
            file.delete()
            recreated += name
        }
        val fresh = CryptoPrimitives.randomBytes(sizeBytes)
        file.parentFile?.mkdirs()
        file.writeBytes(cipher.encrypt(fresh))
        cache[name] = fresh
        return fresh
    }

    /** True when [name] had to be replaced, so whatever it guarded is now junk. */
    override fun wasRecreated(name: String): Boolean = synchronized(lock) { name in recreated }

    /**
     * Never creates a key: minting one on a decryption path would make existing data unreadable.
     */
    override fun get(name: String): ByteArray? = synchronized(lock) { getLocked(name) }

    private fun getLocked(name: String): ByteArray? {
        cachedOrNull(name)?.let { return it }
        val file = keyFile(name)
        if (!file.exists()) return null
        return runCatching { cipher.decrypt(file.readBytes()) }
            .onFailure { SafeLog.w(TAG, "Wrapped key $name cannot be unwrapped") }
            .getOrNull()
            ?.also { cache[name] = it }
    }

    /**
     * The cache must never outlive its file: wiping the keys directory (sign
     * out) deletes the wrapped keys, and reusing a cached copy would encrypt
     * the new session database with a key that is no longer on disk.
     */
    private fun cachedOrNull(name: String): ByteArray? {
        val cached = cache[name] ?: return null
        if (keyFile(name).exists()) return cached
        cache.remove(name)
        return null
    }

    override fun exists(name: String): Boolean = synchronized(lock) { getLocked(name) != null }

    override fun store(name: String, key: ByteArray) = synchronized(lock) {
        val file = keyFile(name)
        file.parentFile?.mkdirs()
        file.writeBytes(cipher.encrypt(key))
        cache[name] = key
    }

    private fun keyFile(name: String): Path = storagePaths.filesDir / "keys" / "$name.bin"

    private companion object {
        const val TAG = "WrappedKeyRepository"
        val RECREATABLE = setOf(
            CryptoKeys.TDLIB_DATABASE,
            CryptoKeys.THUMBNAIL,
            CryptoKeys.CACHE
        )
    }
}
