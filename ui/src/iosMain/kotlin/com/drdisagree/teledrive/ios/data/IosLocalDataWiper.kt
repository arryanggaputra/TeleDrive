package com.drdisagree.teledrive.ios.data

import com.drdisagree.teledrive.core.files.AppStoragePaths
import com.drdisagree.teledrive.core.io.delete
import com.drdisagree.teledrive.core.io.deleteRecursively
import com.drdisagree.teledrive.core.io.isFile
import com.drdisagree.teledrive.core.io.listFiles
import com.drdisagree.teledrive.data.local.database.TeleDriveDatabase
import com.drdisagree.teledrive.data.repository.LocalDataWiper
import com.drdisagree.teledrive.ios.crypto.KeychainCredentialCipher
import com.drdisagree.teledrive.ios.photos.PhotoLibraryExporter

class IosLocalDataWiper(
    private val database: TeleDriveDatabase,
    private val storagePaths: AppStoragePaths,
    private val credentialCipher: KeychainCredentialCipher
) : LocalDataWiper {

    override suspend fun wipe() {
        runCatching { database.close() }
        val files = storagePaths.filesDir
        for (name in WIPED_DIRS) {
            runCatching { (files / name).deleteRecursively() }
        }
        files.listFiles()?.forEach { file ->
            if (file.isFile && file.name.startsWith(DATABASE_PREFIX)) {
                runCatching { file.delete() }
            }
        }
        runCatching { storagePaths.cacheDir.deleteRecursively() }
        runCatching { PhotoLibraryExporter.reset() }
        runCatching { credentialCipher.wipe() }
    }

    private companion object {
        val WIPED_DIRS = listOf("tdlib", "keys", "datastore", "notes", "imports")
        const val DATABASE_PREFIX = "teledrive.db"
    }
}
