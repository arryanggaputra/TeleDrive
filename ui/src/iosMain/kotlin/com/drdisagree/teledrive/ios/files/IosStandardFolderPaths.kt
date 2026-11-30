package com.drdisagree.teledrive.ios.files

import com.drdisagree.teledrive.ios.photos.PhotoLibraryExporter
import com.drdisagree.teledrive.presentation.platform.StandardFolderPaths

/** The photo library has no folder, so backup reads the copies the exporter keeps in sync. */
class IosStandardFolderPaths : StandardFolderPaths {
    override val camera: String? = PhotoLibraryExporter.cameraDir.toString()
    override val pictures: String? = null
    override val movies: String? = null
}
