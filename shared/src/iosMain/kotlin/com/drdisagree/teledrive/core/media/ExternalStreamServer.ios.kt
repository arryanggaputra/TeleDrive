package com.drdisagree.teledrive.core.media

import org.koin.core.module.Module
import org.koin.dsl.module

internal actual val externalStreamServerModule: Module = module {
    single<ExternalStreamServer> { UnsupportedExternalStreamServer }
}

private object UnsupportedExternalStreamServer : ExternalStreamServer {

    override fun serve(fileName: String, mimeType: String, source: MediaByteSource): String? {
        source.close()
        return null
    }
}
