package com.drdisagree.teledrive.ios.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitViewController
import com.drdisagree.teledrive.ios.media.MediaStreamServer
import kotlinx.cinterop.ExperimentalForeignApi
import org.koin.compose.koinInject
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.setActive
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVKit.AVPlayerViewController

/**
 * AVPlayerViewController brings the system controls, Picture in Picture and AirPlay; it also offers
 * audio and subtitle selection, so the preferred-language callbacks are not needed here.
 */
@OptIn(ExperimentalForeignApi::class)
@Composable
fun IosMediaPlayer(
    mrl: String,
    isAudio: Boolean,
    preferredAudioLanguage: String,
    preferredSubtitleLanguage: String,
    onPreferredAudioLanguage: (String) -> Unit,
    onPreferredSubtitleLanguage: (String) -> Unit,
    onControlsVisibilityChange: (Boolean) -> Unit
) {
    val streams = koinInject<MediaStreamServer>()
    val player = remember(mrl) {
        AVPlayer(playerItem = AVPlayerItem(asset = streams.assetFor(mrl)))
    }
    DisposableEffect(player) {
        runCatching {
            AVAudioSession.sharedInstance().setCategory(AVAudioSessionCategoryPlayback, error = null)
            AVAudioSession.sharedInstance().setActive(true, error = null)
        }
        player.play()
        onDispose { player.pause() }
    }
    UIKitViewController(
        factory = {
            AVPlayerViewController().apply {
                this.player = player
                allowsPictureInPicturePlayback = !isAudio
                showsPlaybackControls = true
            }
        },
        modifier = Modifier.fillMaxSize(),
        update = { controller -> if (controller.player != player) controller.player = player }
    )
}
