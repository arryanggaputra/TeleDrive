package com.drdisagree.teledrive.ios.photos

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.drdisagree.teledrive.core.common.SafeLog
import com.drdisagree.teledrive.core.security.AppLockManager
import com.drdisagree.teledrive.core.transfer.MaintenanceScheduler
import com.drdisagree.teledrive.domain.model.AppTheme
import com.drdisagree.teledrive.domain.repository.ChannelRepository
import com.drdisagree.teledrive.domain.repository.SettingsRepository
import com.drdisagree.teledrive.ios.crypto.toByteArray
import com.drdisagree.teledrive.ios.ui.openUrl
import com.drdisagree.teledrive.presentation.theme.TeleDriveTheme
import com.drdisagree.teledrive.presentation.theme.systemDarkTheme
import com.drdisagree.teledrive.resources.Res
import com.drdisagree.teledrive.resources.ios_photo_prompt_automatic
import com.drdisagree.teledrive.resources.ios_photo_prompt_body
import com.drdisagree.teledrive.resources.ios_photo_prompt_footer
import com.drdisagree.teledrive.resources.ios_photo_prompt_not_now
import com.drdisagree.teledrive.resources.ios_photo_prompt_open_settings
import com.drdisagree.teledrive.resources.ios_photo_prompt_title
import com.drdisagree.teledrive.resources.ios_photo_prompt_turn_on
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.skia.Image as SkiaImage
import org.koin.compose.koinInject
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSSortDescriptor
import platform.Foundation.NSUserDefaults
import platform.Photos.PHAsset
import platform.Photos.PHAssetMediaTypeImage
import platform.Photos.PHFetchOptions
import platform.Photos.PHImageContentModeAspectFill
import platform.Photos.PHImageManager
import platform.Photos.PHImageRequestOptions
import platform.Photos.PHImageRequestOptionsDeliveryModeHighQualityFormat
import platform.UIKit.UIApplicationOpenSettingsURLString
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation

private const val TAG = "PhotoBackupPrompt"
private const val KEY_DISMISSED = "photoBackupPrompt.dismissed"
private const val TILE_COUNT = 14
private const val SHOW_DELAY_MS = 1_200L

/**
 * A one-time invitation to back up the photo library, shown over the app once setup is done and
 * the app is unlocked, until the user turns backup on or says not now.
 */
@Composable
fun PhotoBackupPromptHost() {
    val settings = koinInject<SettingsRepository>()
    val lockManager = koinInject<AppLockManager>()
    val prefs by settings.preferences.collectAsState(initial = null)
    val included by remember { PhotoBackupCoordinator.wanted() }.collectAsState(initial = true)
    val locked by lockManager.locked.collectAsState()
    var dismissed by remember {
        mutableStateOf(NSUserDefaults.standardUserDefaults.boolForKey(KEY_DISMISSED))
    }

    // With app lock on, the lock engages shortly after launch; wait for it so the prompt, which
    // shows the user's photos, never appears in front of the lock screen.
    var lockSettled by remember { mutableStateOf(false) }
    LaunchedEffect(locked) { if (locked) lockSettled = true }

    val current = prefs
    val eligible = current != null &&
            current.onboardingComplete &&
            current.storageChatId != null &&
            !included &&
            !dismissed &&
            !locked &&
            (!current.appLockEnabled || lockSettled)

    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(eligible) {
        if (eligible) delay(SHOW_DELAY_MS)
        visible = eligible
    }

    val dismiss = {
        NSUserDefaults.standardUserDefaults.setBool(true, KEY_DISMISSED)
        dismissed = true
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + slideInVertically { it / 10 },
        exit = fadeOut()
    ) {
        val darkTheme = when (current?.theme) {
            AppTheme.LIGHT -> false
            AppTheme.DARK -> true
            else -> systemDarkTheme()
        }
        TeleDriveTheme(darkTheme = darkTheme, dynamicColor = false) {
            PhotoBackupPrompt(onDone = dismiss)
        }
    }
}

@Composable
private fun PhotoBackupPrompt(onDone: () -> Unit) {
    val settings = koinInject<SettingsRepository>()
    val channels = koinInject<ChannelRepository>()
    val scheduler = koinInject<MaintenanceScheduler>()
    val access by PhotoBackupCoordinator.access.collectAsState()
    val scope = rememberCoroutineScope()
    var automatic by remember { mutableStateOf(true) }
    var working by remember { mutableStateOf(false) }

    val turnOn: () -> Unit = turnOn@{
        if (access == PhotoAccess.DENIED) {
            openUrl(UIApplicationOpenSettingsURLString)
            return@turnOn
        }
        working = true
        scope.launch {
            val granted = PhotoBackupCoordinator.requestAccess().granted
            if (granted) {
                runCatching {
                    val chatId = settings.preferences.first().storageChatId
                    if (chatId != null) {
                        channels.setBackupFolders(
                            chatId,
                            channels.backupFolders(chatId) + PhotoLibraryExporter.cameraDir.toString()
                        )
                    }
                    settings.update {
                        it.copy(autoBackupEnabled = true, instantBackupEnabled = automatic)
                    }
                    val prefs = settings.preferences.first()
                    scheduler.scheduleAll(
                        backupEnabled = prefs.backupIntervalHours > 0,
                        backupIntervalHours = prefs.backupIntervalHours,
                        wifiOnly = prefs.backupWifiOnly,
                        chargingOnly = prefs.backupChargingOnly,
                        instantBackup = prefs.instantBackupEnabled,
                        updateChecks = prefs.updateCheckEnabled
                    )
                }.onFailure { SafeLog.w(TAG, "Could not turn on photo backup", it) }
                PhotoBackupCoordinator.backUpSoon()
            }
            working = false
            // A refusal in the system prompt is an answer too; Settings › Backup can change it.
            onDone()
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxSize()
            // Keeps taps from reaching the app underneath.
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
    ) {
        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            IconButton(
                onClick = onDone,
                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)
            ) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(Res.string.ios_photo_prompt_not_now))
            }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxSize().padding(top = 56.dp, bottom = 16.dp)
            ) {
                Spacer(Modifier.weight(1f))
                PhotoStrip(granted = access.granted)
                Spacer(Modifier.height(40.dp))
                Text(
                    text = stringResource(Res.string.ios_photo_prompt_title),
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 32.dp)
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    text = stringResource(Res.string.ios_photo_prompt_body),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 32.dp)
                )
                Spacer(Modifier.weight(1f))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { automatic = !automatic }
                        .padding(horizontal = 32.dp, vertical = 12.dp)
                ) {
                    Text(
                        text = stringResource(Res.string.ios_photo_prompt_automatic),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(16.dp))
                    Switch(checked = automatic, onCheckedChange = { automatic = it })
                }
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = turnOn,
                    enabled = !working,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).height(56.dp)
                ) {
                    if (working) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(20.dp)
                        )
                    } else {
                        Text(
                            stringResource(
                                if (access == PhotoAccess.DENIED) {
                                    Res.string.ios_photo_prompt_open_settings
                                } else {
                                    Res.string.ios_photo_prompt_turn_on
                                }
                            ),
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    text = stringResource(Res.string.ios_photo_prompt_footer),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 32.dp)
                )
            }
        }
    }
}

/**
 * Two slowly drifting rows of the newest photos, each marked as not backed up yet. iOS shows the app
 * no photos before access is granted, so until then the tiles are placeholders.
 */
@Composable
private fun PhotoStrip(granted: Boolean) {
    val photos = remember { mutableStateListOf<ImageBitmap>() }
    LaunchedEffect(granted) {
        if (granted && photos.isEmpty()) photos.addAll(recentPhotos(TILE_COUNT))
    }
    val tiles: List<ImageBitmap?> = if (photos.isEmpty()) List(TILE_COUNT) { null } else photos
    val half = (tiles.size + 1) / 2
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TileRow(tiles.take(half), velocity = 18)
        TileRow(tiles.drop(half).ifEmpty { tiles }, velocity = 24)
    }
}

@Composable
private fun TileRow(tiles: List<ImageBitmap?>, velocity: Int) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .basicMarquee(
                iterations = Int.MAX_VALUE,
                initialDelayMillis = 0,
                repeatDelayMillis = 0,
                velocity = velocity.dp
            )
    ) {
        tiles.forEachIndexed { index, image -> Tile(image, index) }
    }
}

@Composable
private fun Tile(image: ImageBitmap?, index: Int) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier = Modifier
            .size(116.dp)
            .clip(shape)
            .background(placeholderColor(index))
    ) {
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                Icons.Outlined.Image,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.align(Alignment.Center).size(36.dp)
            )
        }
        Icon(
            Icons.Filled.CloudOff,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(8.dp)
                .size(20.dp)
                .shadow(elevation = 2.dp, shape = RoundedCornerShape(50))
        )
    }
}

@Composable
private fun placeholderColor(index: Int): Color {
    val scheme = MaterialTheme.colorScheme
    return when (index % 4) {
        0 -> scheme.primaryContainer
        1 -> scheme.secondaryContainer
        2 -> scheme.tertiaryContainer
        else -> scheme.surfaceVariant
    }
}

/** The newest photos as small bitmaps, newest first. */
private suspend fun recentPhotos(count: Int): List<ImageBitmap> {
    val options = PHFetchOptions().apply {
        sortDescriptors = listOf(NSSortDescriptor(key = "creationDate", ascending = false))
        fetchLimit = count.toULong()
    }
    val assets = PHAsset.fetchAssetsWithMediaType(PHAssetMediaTypeImage, options)
    return (0 until assets.count.toInt()).mapNotNull { index ->
        val asset = assets.objectAtIndex(index.toULong()) as? PHAsset ?: return@mapNotNull null
        thumbnail(asset)
    }
}

private suspend fun thumbnail(asset: PHAsset): ImageBitmap? = suspendCancellableCoroutine { continuation ->
    val options = PHImageRequestOptions().apply {
        // One callback with the final image, rather than a blurry one first.
        deliveryMode = PHImageRequestOptionsDeliveryModeHighQualityFormat
        networkAccessAllowed = false
    }
    PHImageManager.defaultManager().requestImageForAsset(
        asset,
        targetSize = CGSizeMake(300.0, 300.0),
        contentMode = PHImageContentModeAspectFill,
        options = options
    ) { image: UIImage?, _ ->
        val bitmap = image
            ?.let { UIImageJPEGRepresentation(it, 0.8) }
            ?.toByteArray()
            ?.let { runCatching { SkiaImage.makeFromEncoded(it).toComposeImageBitmap() }.getOrNull() }
        if (continuation.isActive) continuation.resume(bitmap)
    }
}
