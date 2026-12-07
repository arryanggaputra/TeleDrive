package com.drdisagree.teledrive.core.media

import org.koin.core.module.Module
import org.koin.core.module.dsl.bind
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.module

internal actual val externalStreamServerModule: Module = module {
    singleOf(::LocalStreamServer) { bind<ExternalStreamServer>() }
}
