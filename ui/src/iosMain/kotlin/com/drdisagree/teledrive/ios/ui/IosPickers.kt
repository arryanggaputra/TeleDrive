package com.drdisagree.teledrive.ios.ui

import com.drdisagree.teledrive.core.files.FileNameUtils
import com.drdisagree.teledrive.core.io.exists
import com.drdisagree.teledrive.core.io.mkdirs
import com.drdisagree.teledrive.core.io.pathOf
import com.drdisagree.teledrive.core.common.randomUuidString
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.PhotosUI.PHPickerConfiguration
import platform.PhotosUI.PHPickerConfigurationAssetRepresentationModeCurrent
import platform.PhotosUI.PHPickerFilter
import platform.PhotosUI.PHPickerResult
import platform.PhotosUI.PHPickerViewController
import platform.PhotosUI.PHPickerViewControllerDelegateProtocol
import platform.UIKit.UIAlertAction
import platform.UIKit.UIAlertActionStyleCancel
import platform.UIKit.UIAlertActionStyleDefault
import platform.UIKit.UIAlertController
import platform.UIKit.UIAlertControllerStyleActionSheet
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UniformTypeIdentifiers.UTTypeFolder
import platform.UniformTypeIdentifiers.UTTypeItem
import platform.darwin.NSObject
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_group_create
import platform.darwin.dispatch_group_enter
import platform.darwin.dispatch_group_leave
import platform.darwin.dispatch_group_notify

/**
 * UIKit holds picker delegates weakly, so each live delegate is parked here until its callback
 * fires.
 */
private val liveDelegates = mutableSetOf<NSObject>()

internal object IosPickers {

    /** Copies picked files into the app (asCopy), so they stay readable after the picker closes. */
    fun pickDocuments(multiple: Boolean, onPicked: (List<String>) -> Unit) {
        val picker = UIDocumentPickerViewController(
            forOpeningContentTypes = listOf(UTTypeItem),
            asCopy = true
        )
        picker.allowsMultipleSelection = multiple
        val delegate = DocumentDelegate(security = false) { urls ->
            onPicked(urls.mapNotNull { it.path })
        }
        liveDelegates += delegate
        picker.delegate = delegate
        IosPresenter.present(picker)
    }

    /** A folder stays reachable for this run of the app through its security scope. */
    fun pickFolder(onPicked: (String?) -> Unit) {
        val picker = UIDocumentPickerViewController(
            forOpeningContentTypes = listOf(UTTypeFolder),
            asCopy = false
        )
        val delegate = DocumentDelegate(security = true) { urls -> onPicked(urls.firstOrNull()?.path) }
        liveDelegates += delegate
        picker.delegate = delegate
        IosPresenter.present(picker)
    }

    fun pickMedia(onPicked: (List<String>) -> Unit) = presentMediaPicker(imagesOnly = false, onPicked)

    /** One still image from the photo library, for a drive picture. */
    fun pickImage(onPicked: (String?) -> Unit) =
        presentMediaPicker(imagesOnly = true) { paths -> onPicked(paths.firstOrNull()) }

    private fun presentMediaPicker(imagesOnly: Boolean, onPicked: (List<String>) -> Unit) {
        val configuration = PHPickerConfiguration().apply {
            selectionLimit = if (imagesOnly) 1 else 0
            if (imagesOnly) filter = PHPickerFilter.imagesFilter
            preferredAssetRepresentationMode = PHPickerConfigurationAssetRepresentationModeCurrent
        }
        val picker = PHPickerViewController(configuration = configuration)
        val delegate = MediaDelegate(onPicked)
        liveDelegates += delegate
        picker.delegate = delegate
        IosPresenter.present(picker)
    }

    /** Uploads can come from the photo library, which the Files picker cannot reach. */
    fun pickUploadSource(
        photosLabel: String,
        filesLabel: String,
        cancelLabel: String,
        onPicked: (List<String>) -> Unit
    ) {
        val sheet = UIAlertController.alertControllerWithTitle(
            title = null,
            message = null,
            preferredStyle = UIAlertControllerStyleActionSheet
        )
        sheet.addAction(UIAlertAction.actionWithTitle(photosLabel, UIAlertActionStyleDefault) { _ ->
            pickMedia(onPicked)
        })
        sheet.addAction(UIAlertAction.actionWithTitle(filesLabel, UIAlertActionStyleDefault) { _ ->
            pickDocuments(multiple = true, onPicked = onPicked)
        })
        sheet.addAction(UIAlertAction.actionWithTitle(cancelLabel, UIAlertActionStyleCancel) { _ ->
            onPicked(emptyList())
        })
        IosPresenter.present(sheet)
    }

    private class DocumentDelegate(
        private val security: Boolean,
        private val onDone: (List<NSURL>) -> Unit
    ) : NSObject(), UIDocumentPickerDelegateProtocol {

        override fun documentPicker(
            controller: UIDocumentPickerViewController,
            didPickDocumentsAtURLs: List<*>
        ) {
            val urls = didPickDocumentsAtURLs.filterIsInstance<NSURL>()
            if (security) urls.forEach { it.startAccessingSecurityScopedResource() }
            liveDelegates -= this
            onDone(urls)
        }

        override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
            liveDelegates -= this
            onDone(emptyList())
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    private class MediaDelegate(
        private val onDone: (List<String>) -> Unit
    ) : NSObject(), PHPickerViewControllerDelegateProtocol {

        override fun picker(picker: PHPickerViewController, didFinishPicking: List<*>) {
            picker.dismissViewControllerAnimated(true, completion = null)
            val results = didFinishPicking.filterIsInstance<PHPickerResult>()
            if (results.isEmpty()) {
                liveDelegates -= this
                onDone(emptyList())
                return
            }
            val dir = pathOf(NSTemporaryDirectory()) / "picked-${randomUuidString()}"
            dir.mkdirs()
            val group = dispatch_group_create()
            val paths = mutableListOf<String>()
            for (result in results) {
                val provider = result.itemProvider
                val type = provider.registeredTypeIdentifiers.filterIsInstance<String>().firstOrNull()
                    ?: continue
                dispatch_group_enter(group)
                // The provided file is deleted when this callback returns, so it is copied first.
                provider.loadFileRepresentationForTypeIdentifier(type) { url, _ ->
                    val source = url
                    if (source != null) {
                        val fileName = FileNameUtils.uniqueName(
                            FileNameUtils.sanitize(source.lastPathComponent ?: "item")
                        ) { (dir / it).exists() }
                        val target = dir / fileName
                        val copied = NSFileManager.defaultManager.copyItemAtURL(
                            source,
                            toURL = NSURL.fileURLWithPath(target.toString()),
                            error = null
                        )
                        if (copied) synchronizedAdd(paths, target.toString())
                    }
                    dispatch_group_leave(group)
                }
            }
            dispatch_group_notify(group, dispatch_get_main_queue()) {
                liveDelegates -= this
                onDone(paths.toList())
            }
        }

        private fun synchronizedAdd(paths: MutableList<String>, path: String) {
            kotlinx.atomicfu.locks.synchronized(lock) { paths += path }
        }

        private val lock = kotlinx.atomicfu.locks.SynchronizedObject()
    }
}
