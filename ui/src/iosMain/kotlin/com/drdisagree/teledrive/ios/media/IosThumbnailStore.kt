package com.drdisagree.teledrive.ios.media

import com.drdisagree.teledrive.core.common.currentTimeMillis
import com.drdisagree.teledrive.core.crypto.CryptoKeys
import com.drdisagree.teledrive.core.crypto.StreamCrypto
import com.drdisagree.teledrive.core.crypto.WrappedKeyRepository
import com.drdisagree.teledrive.core.files.AppStoragePaths
import com.drdisagree.teledrive.core.files.MimeTypes
import com.drdisagree.teledrive.core.files.Urls
import com.drdisagree.teledrive.core.io.exists
import com.drdisagree.teledrive.core.io.length
import com.drdisagree.teledrive.core.io.mkdirs
import com.drdisagree.teledrive.core.io.pathOf
import com.drdisagree.teledrive.core.io.readBytes
import com.drdisagree.teledrive.core.io.readText
import com.drdisagree.teledrive.core.io.writeBytes
import com.drdisagree.teledrive.core.media.ApkIconExtractor
import com.drdisagree.teledrive.core.media.MediaPart
import com.drdisagree.teledrive.core.media.ThumbnailStore
import com.drdisagree.teledrive.core.telegram.TelegramClient
import com.drdisagree.teledrive.core.telegram.TelegramDownloadEvent
import com.drdisagree.teledrive.data.local.dao.FileDao
import com.drdisagree.teledrive.data.local.dao.ThumbnailDao
import com.drdisagree.teledrive.data.local.entity.FileEntity
import com.drdisagree.teledrive.data.local.entity.ThumbnailEntity
import com.drdisagree.teledrive.domain.repository.SettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okio.Path

/** Twin of DesktopThumbnailStore, decoding with UIKit instead of ImageIO. */
class IosThumbnailStore(
    private val storagePaths: AppStoragePaths,
    private val fileDao: FileDao,
    private val thumbnailDao: ThumbnailDao,
    private val telegramClient: TelegramClient,
    private val streamCrypto: StreamCrypto,
    private val wrappedKeyRepository: WrappedKeyRepository,
    private val settingsRepository: SettingsRepository
) : ThumbnailStore {

    private val generationSemaphore = Semaphore(3)

    override suspend fun thumbnailBytes(fileId: String): ByteArray? {
        if (!settingsRepository.preferences.first().linkPreviews && isNote(fileId)) {
            thumbnailDao.delete(fileId)
            return null
        }
        thumbnailDao.byFileId(fileId)?.let { cached ->
            val file = pathOf(cached.path)
            if (file.exists()) {
                thumbnailDao.touch(fileId, currentTimeMillis())
                val raw = file.readBytes()
                return if (cached.encrypted) {
                    runCatching { streamCrypto.decryptBytes(thumbnailKey(), raw) }.getOrNull()
                } else raw
            }
            thumbnailDao.delete(fileId)
        }
        return generationSemaphore.withPermit { generate(fileId) }
    }

    override suspend fun uploadThumbnailFile(fileId: String): Path? {
        val bytes = thumbnailBytes(fileId) ?: return null
        val dir = (storagePaths.cacheDir / "upload-thumbs").also { it.mkdirs() }
        val target = dir / "$fileId.jpg"
        return runCatching {
            if (!target.exists() || !target.readBytes().contentEquals(bytes)) {
                target.writeBytes(bytes)
            }
            target
        }.getOrNull()
    }

    private suspend fun isNote(fileId: String): Boolean =
        fileDao.byId(fileId)?.let { MimeTypes.isText(it.mimeType) } == true

    private suspend fun generate(fileId: String): ByteArray? {
        val entity = fileDao.byId(fileId) ?: return null
        val local = entity.localPath?.let { path ->
            val file = pathOf(path)
            when {
                !file.exists() -> null
                MimeTypes.isText(entity.mimeType) -> linkThumbnail(file)
                MimeTypes.isImage(entity.mimeType) ->
                    IosImages.thumbnailJpeg(file.toString(), MAX_DIMENSION)

                MimeTypes.isVideo(entity.mimeType) ->
                    IosImages.videoThumbnailJpeg(file.toString(), MAX_DIMENSION)

                MimeTypes.isApk(entity.mimeType, file.name) ->
                    ApkIconExtractor.extractIconBytes(file)
                        ?.let { IosImages.thumbnailJpeg(it, MAX_DIMENSION) }

                else -> null
            }
        }

        val jpegBytes = local ?: run {
            val iconFileId = entity.iconFileId
            if (iconFileId != null) {
                fetchIconBytes(entity, iconFileId) ?: fetchRemoteThumbnail(entity)
            } else {
                fetchRemoteThumbnail(entity)
            }
        } ?: return null
        return save(fileId, jpegBytes)
    }

    override suspend fun storeFromDecrypted(fileId: String, plain: Path) {
        if (thumbnailDao.byFileId(fileId)?.let { pathOf(it.path).exists() } == true) return
        val entity = fileDao.byId(fileId) ?: return
        if (!MimeTypes.isImage(entity.mimeType)) return
        generationSemaphore.withPermit {
            val jpeg = IosImages.thumbnailJpeg(plain.toString(), MAX_DIMENSION) ?: return@withPermit
            save(fileId, jpeg)
        }
    }

    override suspend fun storeFromStream(
        fileId: String,
        parts: List<MediaPart>,
        encrypted: Boolean
    ) = Unit

    private suspend fun save(fileId: String, jpegBytes: ByteArray): ByteArray {
        val encrypt = settingsRepository.preferences.first().encryptThumbnails
        val stored = if (encrypt) {
            streamCrypto.encryptBytes(thumbnailKey(), jpegBytes)
        } else jpegBytes

        val dir = (storagePaths.cacheDir / "thumbnails").also { it.mkdirs() }
        val target = dir / "$fileId.thumb"
        runCatching { target.writeBytes(stored) }.onFailure { return jpegBytes }

        val now = currentTimeMillis()
        thumbnailDao.upsert(
            ThumbnailEntity(
                fileId = fileId,
                path = target.toString(),
                encrypted = encrypt,
                width = MAX_DIMENSION,
                height = MAX_DIMENSION,
                sizeBytes = stored.size.toLong(),
                generatedAt = now,
                lastAccessAt = now
            )
        )
        return jpegBytes
    }

    private suspend fun linkThumbnail(file: Path): ByteArray? {
        if (file.length() > LINK_NOTE_LIMIT) return null
        if (!settingsRepository.preferences.first().linkPreviews) return null
        val url = Urls.sole(file.readText()) ?: return null
        val imagePath = telegramClient
            .linkPreview(Urls.normalize(url), withImage = true)
            ?.imagePath
            ?: return null
        return pathOf(imagePath).takeIf { it.exists() }
            ?.let { IosImages.thumbnailJpeg(it.toString(), MAX_DIMENSION) }
    }

    private suspend fun fetchIconBytes(entity: FileEntity, iconFileId: String): ByteArray? {
        var readyPath: String? = null
        val rawRemoteFileId = iconFileId.substringBefore(":")
        runCatching {
            telegramClient.downloadDocument(rawRemoteFileId).collect { event ->
                if (event is TelegramDownloadEvent.Completed) {
                    readyPath = event.localPath
                }
            }
        }
        val path = readyPath ?: return null
        val rawBytes = runCatching { pathOf(path).readBytes() }.getOrNull() ?: return null
        return if (entity.isEncrypted) {
            val key = wrappedKeyRepository.get(CryptoKeys.CONTENT) ?: return null
            runCatching { streamCrypto.decryptBytes(key, rawBytes) }.getOrNull()
        } else {
            rawBytes
        }
    }

    private suspend fun fetchRemoteThumbnail(entity: FileEntity): ByteArray? {
        val chatId = entity.chatId ?: return null
        val messageId = entity.messageId ?: return null
        if (MimeTypes.isText(entity.mimeType) &&
            !settingsRepository.preferences.first().linkPreviews
        ) return null
        return runCatching { telegramClient.fetchThumbnail(chatId, messageId) }.getOrNull()
    }

    private fun thumbnailKey(): ByteArray =
        wrappedKeyRepository.getOrCreate(CryptoKeys.THUMBNAIL)

    private companion object {
        const val LINK_NOTE_LIMIT = 8L * 1024
        const val MAX_DIMENSION = 512
    }
}
