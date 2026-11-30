package com.drdisagree.teledrive.ios.media

import com.drdisagree.teledrive.core.common.SafeLog
import com.drdisagree.teledrive.core.dispatchers.ioDispatcher
import com.drdisagree.teledrive.core.media.MediaByteSource
import com.drdisagree.teledrive.ios.crypto.toNSData
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import platform.AVFoundation.AVAssetResourceLoader
import platform.AVFoundation.AVAssetResourceLoaderDelegateProtocol
import platform.AVFoundation.AVAssetResourceLoadingRequest
import platform.AVFoundation.AVURLAsset
import platform.Foundation.NSCharacterSet
import platform.Foundation.NSError
import platform.Foundation.NSString
import platform.AVFoundation.resourceLoader
import platform.Foundation.NSURL
import platform.Foundation.URLPathAllowedCharacterSet
import platform.Foundation.stringByAddingPercentEncodingWithAllowedCharacters
import platform.UniformTypeIdentifiers.UTType
import platform.darwin.NSObject
import platform.darwin.dispatch_queue_create

/**
 * Streams a Telegram file into AVPlayer without a local server: the player asks a resource loader
 * for byte ranges of a custom-scheme URL, and the loader answers from the [MediaByteSource].
 *
 * Mirrors the desktop server's contract: one active stream, reads serialized, because separate
 * sources would fight over TDLib's single ranged download.
 */
class MediaStreamServer {

    private val lock = SynchronizedObject()
    private var active: StreamLoader? = null

    fun serve(fileName: String, fileMimeType: String, factory: () -> MediaByteSource): String =
        synchronized(lock) {
            active?.shutdown()
            val loader = StreamLoader(factory(), fileMimeType.ifBlank { FALLBACK_MIME })
            active = loader
            @Suppress("CAST_NEVER_SUCCEEDS")
            val encoded = (fileName as NSString)
                .stringByAddingPercentEncodingWithAllowedCharacters(NSCharacterSet.URLPathAllowedCharacterSet)
                ?: "media"
            "$SCHEME://stream/${loader.id}/$encoded"
        }

    /** An asset for [url]: streamed ones get the loader; anything else is opened directly. */
    fun assetFor(url: String): AVURLAsset {
        if (!url.startsWith("$SCHEME://")) {
            val nsUrl = if (url.startsWith("/")) NSURL.fileURLWithPath(url) else NSURL.URLWithString(url)!!
            return AVURLAsset(uRL = nsUrl, options = null)
        }
        val asset = AVURLAsset(uRL = NSURL.URLWithString(url)!!, options = null)
        val loader = synchronized(lock) { active }
        if (loader != null) {
            // The delegate is held weakly by AVFoundation; the server keeps it alive.
            asset.resourceLoader.setDelegate(loader, queue = loader.queue)
        }
        return asset
    }

    fun stop() = synchronized(lock) {
        active?.shutdown()
        active = null
    }

    private companion object {
        const val SCHEME = "teledrive-stream"
        const val FALLBACK_MIME = "application/octet-stream"
    }
}

@OptIn(ExperimentalForeignApi::class)
private class StreamLoader(
    private val source: MediaByteSource,
    private val mimeType: String
) : NSObject(), AVAssetResourceLoaderDelegateProtocol {

    val id = streamIds.getAndIncrement()
    val queue = dispatch_queue_create("teledrive.stream", null)
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val readLock = Mutex()
    private val jobsLock = SynchronizedObject()
    private val jobs = mutableMapOf<AVAssetResourceLoadingRequest, Job>()

    @kotlinx.cinterop.ObjCSignatureOverride
    override fun resourceLoader(
        resourceLoader: AVAssetResourceLoader,
        shouldWaitForLoadingOfRequestedResource: AVAssetResourceLoadingRequest
    ): Boolean {
        val request = shouldWaitForLoadingOfRequestedResource
        val job = scope.launch {
            try {
                val size = readLock.withLock { source.size() }
                request.contentInformationRequest?.let { info ->
                    info.contentType = UTType.typeWithMIMEType(mimeType)?.identifier ?: "public.movie"
                    info.contentLength = size
                    info.byteRangeAccessSupported = true
                }
                request.dataRequest?.let { data ->
                    var offset = data.currentOffset
                    val end = if (data.requestsAllDataToEndOfResource) {
                        size
                    } else {
                        minOf(size, data.requestedOffset + data.requestedLength)
                    }
                    while (isActive && offset < end) {
                        val count = minOf(CHUNK_BYTES.toLong(), end - offset).toInt()
                        val chunk = readLock.withLock { source.read(offset, count) }
                        if (chunk.isEmpty()) break
                        data.respondWithData(chunk.toNSData())
                        offset += chunk.size
                    }
                }
                if (isActive) request.finishLoading()
            } catch (e: Throwable) {
                if (isActive) {
                    SafeLog.d(TAG, "Stream request failed: ${e.message}")
                    request.finishLoadingWithError(
                        NSError.errorWithDomain("TeleDriveStream", code = -1, userInfo = null)
                    )
                }
            } finally {
                synchronized(jobsLock) { jobs.remove(request) }
            }
        }
        synchronized(jobsLock) { jobs[request] = job }
        return true
    }

    @kotlinx.cinterop.ObjCSignatureOverride
    override fun resourceLoader(
        resourceLoader: AVAssetResourceLoader,
        didCancelLoadingRequest: AVAssetResourceLoadingRequest
    ) {
        synchronized(jobsLock) { jobs.remove(didCancelLoadingRequest) }?.cancel()
    }

    fun shutdown() {
        scope.cancel()
        runCatching { source.close() }
    }

}

private const val TAG = "MediaStreamServer"
private const val CHUNK_BYTES = 512 * 1024
private val streamIds = kotlinx.atomicfu.atomic(1)
