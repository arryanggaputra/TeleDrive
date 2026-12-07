package com.drdisagree.teledrive.ios.di

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.drdisagree.teledrive.core.crypto.CredentialCipher
import com.drdisagree.teledrive.core.crypto.FileWrappedKeyRepository
import com.drdisagree.teledrive.core.crypto.KeyBackupCodec
import com.drdisagree.teledrive.core.crypto.PassphraseKdf
import com.drdisagree.teledrive.core.crypto.SecureFileDeleter
import com.drdisagree.teledrive.core.crypto.StreamCrypto
import com.drdisagree.teledrive.core.crypto.TdlibDatabaseKeyProviderImpl
import com.drdisagree.teledrive.core.crypto.WrappedKeyRepository
import com.drdisagree.teledrive.core.dispatchers.DefaultDispatcherProvider
import com.drdisagree.teledrive.core.dispatchers.DispatcherProvider
import com.drdisagree.teledrive.core.dispatchers.ioDispatcher
import com.drdisagree.teledrive.core.files.AppStoragePaths
import com.drdisagree.teledrive.core.files.DownloadWriter
import com.drdisagree.teledrive.core.files.FileImporter
import com.drdisagree.teledrive.core.files.LocalCopyDeleter
import com.drdisagree.teledrive.core.files.PendingShare
import com.drdisagree.teledrive.core.files.sharedFilesModule
import com.drdisagree.teledrive.core.io.mkdirs
import com.drdisagree.teledrive.core.logging.debugLogModule
import com.drdisagree.teledrive.core.media.MediaMetadataExtractor
import com.drdisagree.teledrive.core.media.ThumbnailMemoryCache
import com.drdisagree.teledrive.core.media.ThumbnailStore
import com.drdisagree.teledrive.core.network.NetworkMonitor
import com.drdisagree.teledrive.core.permissions.PermissionChecker
import com.drdisagree.teledrive.core.power.PowerMonitor
import com.drdisagree.teledrive.core.proxy.ProxyProbe
import com.drdisagree.teledrive.core.publish.PublishOutboxDrainer
import com.drdisagree.teledrive.core.publish.PublishScheduler
import com.drdisagree.teledrive.core.security.AppLockManager
import com.drdisagree.teledrive.core.telegram.TdlibDatabaseKeyProvider
import com.drdisagree.teledrive.core.telegram.TelegramClient
import com.drdisagree.teledrive.core.telegram.TelegramPacer
import com.drdisagree.teledrive.core.telegram.tdjson.TdDeviceInfo
import com.drdisagree.teledrive.core.telegram.tdjson.TdJsonTelegramClient
import com.drdisagree.teledrive.core.telegram.tdjson.TdJsonTransport
import com.drdisagree.teledrive.core.transfer.BackupResumeScheduler
import com.drdisagree.teledrive.core.transfer.BackupSessionTracker
import com.drdisagree.teledrive.core.transfer.CountingBackupSessionTracker
import com.drdisagree.teledrive.core.transfer.DamagedUploadNotifier
import com.drdisagree.teledrive.core.transfer.MaintenanceScheduler
import com.drdisagree.teledrive.core.transfer.TransferErrorMessages
import com.drdisagree.teledrive.core.transfer.TransferScheduler
import com.drdisagree.teledrive.core.transfer.transferEngineModule
import com.drdisagree.teledrive.core.update.UpdateChecker
import com.drdisagree.teledrive.data.local.database.MIGRATION_10_11
import com.drdisagree.teledrive.data.local.database.MIGRATION_11_12
import com.drdisagree.teledrive.data.local.database.MIGRATION_12_13
import com.drdisagree.teledrive.data.local.database.MIGRATION_13_14
import com.drdisagree.teledrive.data.local.database.MIGRATION_14_15
import com.drdisagree.teledrive.data.local.database.MIGRATION_15_16
import com.drdisagree.teledrive.data.local.database.MIGRATION_16_17
import com.drdisagree.teledrive.data.local.database.MIGRATION_17_18
import com.drdisagree.teledrive.data.local.database.MIGRATION_18_19
import com.drdisagree.teledrive.data.local.database.MIGRATION_1_2
import com.drdisagree.teledrive.data.local.database.MIGRATION_2_3
import com.drdisagree.teledrive.data.local.database.MIGRATION_3_4
import com.drdisagree.teledrive.data.local.database.MIGRATION_4_5
import com.drdisagree.teledrive.data.local.database.MIGRATION_5_6
import com.drdisagree.teledrive.data.local.database.MIGRATION_6_7
import com.drdisagree.teledrive.data.local.database.MIGRATION_7_8
import com.drdisagree.teledrive.data.local.database.MIGRATION_8_9
import com.drdisagree.teledrive.data.local.database.MIGRATION_9_10
import com.drdisagree.teledrive.data.local.database.TeleDriveDatabase
import com.drdisagree.teledrive.data.local.database.daosModule
import com.drdisagree.teledrive.data.repository.BackupSourcePreparer
import com.drdisagree.teledrive.data.repository.LocalDataWiper
import com.drdisagree.teledrive.data.repository.repositoryModule
import com.drdisagree.teledrive.domain.usecase.useCaseModule
import com.drdisagree.teledrive.ios.IosPlatformCapabilities
import com.drdisagree.teledrive.ios.crypto.KeychainCredentialCipher
import com.drdisagree.teledrive.ios.data.IosLocalDataWiper
import com.drdisagree.teledrive.ios.files.IosDownloadWriter
import com.drdisagree.teledrive.ios.files.IosFileImporter
import com.drdisagree.teledrive.ios.files.IosLocalCopyDeleter
import com.drdisagree.teledrive.ios.files.IosPendingShare
import com.drdisagree.teledrive.ios.files.IosStandardFolderPaths
import com.drdisagree.teledrive.ios.files.IosStoragePaths
import com.drdisagree.teledrive.ios.media.IosMediaMetadataExtractor
import com.drdisagree.teledrive.ios.media.IosThumbnailStore
import com.drdisagree.teledrive.ios.media.MediaStreamServer
import com.drdisagree.teledrive.ios.media.NoopThumbnailMemoryCache
import com.drdisagree.teledrive.ios.network.IosNetworkMonitor
import com.drdisagree.teledrive.ios.permissions.IosPermissionChecker
import com.drdisagree.teledrive.ios.photos.PhotoLibrarySourcePreparer
import com.drdisagree.teledrive.ios.power.IosPowerMonitor
import com.drdisagree.teledrive.ios.transfer.IosBackupResumeScheduler
import com.drdisagree.teledrive.ios.transfer.IosDamagedUploadNotifier
import com.drdisagree.teledrive.ios.transfer.IosMaintenanceScheduler
import com.drdisagree.teledrive.ios.transfer.IosPublishScheduler
import com.drdisagree.teledrive.ios.transfer.IosTransferErrorMessages
import com.drdisagree.teledrive.ios.transfer.IosTransferScheduler
import com.drdisagree.teledrive.presentation.di.sharedUiModule
import com.drdisagree.teledrive.presentation.platform.PlatformCapabilities
import com.drdisagree.teledrive.presentation.platform.StandardFolderPaths
import com.drdisagree.teledrive.core.files.SpaceCleanupScheduler
import com.drdisagree.teledrive.core.media.ChannelPhotoPreparer
import com.drdisagree.teledrive.ios.files.IosSpaceCleanupScheduler
import com.drdisagree.teledrive.ios.media.IosChannelPhotoPreparer
import org.koin.core.module.Module
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.bind
import org.koin.dsl.module

fun iosModule(
    transport: TdJsonTransport,
    appVersion: String,
    device: TdDeviceInfo
): Module = module {
    includes(
        daosModule,
        repositoryModule,
        useCaseModule,
        sharedFilesModule,
        debugLogModule,
        transferEngineModule,
        sharedUiModule
    )

    singleOf(::IosStoragePaths) bind AppStoragePaths::class
    singleOf(::KeychainCredentialCipher) bind CredentialCipher::class
    singleOf(::FileWrappedKeyRepository) bind WrappedKeyRepository::class
    singleOf(::TdlibDatabaseKeyProviderImpl) bind TdlibDatabaseKeyProvider::class
    singleOf(::DefaultDispatcherProvider) bind DispatcherProvider::class
    singleOf(::StreamCrypto)
    singleOf(::SecureFileDeleter)
    singleOf(::PassphraseKdf)
    singleOf(::KeyBackupCodec)
    singleOf(::TelegramPacer)
    singleOf(::ProxyProbe)
    singleOf(::AppLockManager)
    single { UpdateChecker(appVersion) }
    singleOf(::IosPermissionChecker) bind PermissionChecker::class
    singleOf(::IosStandardFolderPaths) bind StandardFolderPaths::class
    singleOf(::IosPlatformCapabilities) bind PlatformCapabilities::class
    singleOf(::PublishOutboxDrainer)
    singleOf(::IosNetworkMonitor) bind NetworkMonitor::class
    singleOf(::IosPowerMonitor) bind PowerMonitor::class
    singleOf(::IosTransferErrorMessages) bind TransferErrorMessages::class
    singleOf(::IosDamagedUploadNotifier) bind DamagedUploadNotifier::class
    singleOf(::IosDownloadWriter) bind DownloadWriter::class
    singleOf(::MediaStreamServer)
    singleOf(::IosFileImporter) bind FileImporter::class
    single { IosPendingShare() }
    single<PendingShare> { get<IosPendingShare>() }
    singleOf(::IosLocalCopyDeleter) bind LocalCopyDeleter::class
    singleOf(::IosSpaceCleanupScheduler) bind SpaceCleanupScheduler::class
    singleOf(::IosChannelPhotoPreparer) bind ChannelPhotoPreparer::class
    singleOf(::IosMediaMetadataExtractor) bind MediaMetadataExtractor::class
    singleOf(::IosThumbnailStore) bind ThumbnailStore::class
    singleOf(::NoopThumbnailMemoryCache) bind ThumbnailMemoryCache::class
    singleOf(::CountingBackupSessionTracker) bind BackupSessionTracker::class
    singleOf(::IosTransferScheduler) bind TransferScheduler::class
    singleOf(::IosBackupResumeScheduler) bind BackupResumeScheduler::class
    singleOf(::IosMaintenanceScheduler) bind MaintenanceScheduler::class
    singleOf(::IosLocalDataWiper) bind LocalDataWiper::class
    singleOf(::IosPublishScheduler) bind PublishScheduler::class
    singleOf(::PhotoLibrarySourcePreparer) bind BackupSourcePreparer::class
    single<TelegramClient> {
        TdJsonTelegramClient(
            transport = transport,
            storagePaths = get(),
            databaseKeyProvider = get(),
            pacer = get(),
            device = device
        )
    }
    single<DataStore<Preferences>> {
        val storagePaths = get<AppStoragePaths>()
        PreferenceDataStoreFactory.createWithPath {
            (storagePaths.filesDir / "datastore").also { it.mkdirs() } / "settings.preferences_pb"
        }
    }
    single<TeleDriveDatabase> {
        val storagePaths = get<AppStoragePaths>()
        Room.databaseBuilder<TeleDriveDatabase>(
            name = (storagePaths.filesDir / "teledrive.db").toString()
        )
            .addMigrations(
                MIGRATION_1_2,
                MIGRATION_2_3,
                MIGRATION_3_4,
                MIGRATION_4_5,
                MIGRATION_5_6,
                MIGRATION_6_7,
                MIGRATION_7_8,
                MIGRATION_8_9,
                MIGRATION_9_10,
                MIGRATION_10_11,
                MIGRATION_11_12,
                MIGRATION_12_13,
                MIGRATION_13_14,
                MIGRATION_14_15,
                MIGRATION_15_16,
                MIGRATION_16_17,
                MIGRATION_17_18,
                MIGRATION_18_19
            )
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(ioDispatcher)
            .build()
    }
}
