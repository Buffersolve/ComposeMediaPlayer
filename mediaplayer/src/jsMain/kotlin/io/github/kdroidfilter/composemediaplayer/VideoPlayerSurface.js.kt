@file:OptIn(ExperimentalComposeUiApi::class)

package io.github.kdroidfilter.composemediaplayer

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.viewinterop.WebElementView
import io.github.kdroidfilter.composemediaplayer.jsinterop.resolveCorsMode
import org.w3c.dom.HTMLVideoElement

@Composable
actual fun VideoPlayerSurface(
    playerState: VideoPlayerState,
    modifier: Modifier,
    contentScale: ContentScale,
    overlay: @Composable () -> Unit,
) {
    if (playerState.hasMedia) {
        var videoElement by remember { mutableStateOf<HTMLVideoElement?>(null) }
        var videoRatio by remember { mutableStateOf<Float?>(null) }
        val scope = rememberCoroutineScope()

        // Per-source CORS state. Resolved from the player's current MediaSourceOptions; falls
        // back to None on auto-mode CORS errors via [overrideCorsMode]. Keyed off this state so
        // changing the value re-creates the <video> with the new crossOrigin.
        val sourceUri = (playerState as? DefaultVideoPlayerState)?.sourceUri ?: ""
        val requestedCorsMode = (playerState as? DefaultVideoPlayerState)?.options?.corsMode ?: CorsMode.Auto
        val resolvedCorsMode = resolveCorsMode(requestedCorsMode, sourceUri)
        var overrideCorsMode by remember { mutableStateOf<CorsMode?>(null) }
        // Reset the override every time the source URI changes — the override only applies to
        // the source it was triggered for.
        LaunchedEffect(sourceUri) { overrideCorsMode = null }
        val effectiveCorsMode = overrideCorsMode ?: resolvedCorsMode

        // State for CORS mode changes
        var lastPosition by remember { mutableStateOf(0.0) }
        var wasPlaying by remember { mutableStateOf(false) }

        // Shared effects
        VideoPlayerEffects(
            playerState = playerState,
            videoElement = videoElement,
            scope = scope,
            corsMode = effectiveCorsMode,
            onLastPositionChange = { lastPosition = it },
            onWasPlayingChange = { wasPlaying = it },
            lastPosition = lastPosition,
            wasPlaying = wasPlaying,
        )

        VideoVolumeAndSpeedEffects(
            playerState = playerState,
            videoElement = videoElement,
        )

        // Video content layout with WebElementView
        VideoContentLayout(
            playerState = playerState,
            modifier = modifier,
            videoRatio = videoRatio,
            contentScale = contentScale,
            overlay = overlay,
        ) {
            key(effectiveCorsMode) {
                WebElementView(
                    factory = {
                        createVideoElement(effectiveCorsMode).apply {
                            setupMetadataListener(playerState) { ratio ->
                                videoRatio = ratio
                            }
                            setupVideoElement(
                                video = this,
                                playerState = playerState,
                                scope = scope,
                                corsMode = effectiveCorsMode,
                                requestedCorsMode = requestedCorsMode,
                                onCorsError = { overrideCorsMode = CorsMode.None },
                            )
                        }
                    },
                    modifier = if (playerState.isFullscreen) Modifier.fillMaxSize() else modifier,
                    update = { video ->
                        videoElement = video
                        video.applyInteropBehindCanvas()
                        video.applyContentScale(contentScale, videoRatio)
                    },
                    onRelease = { video ->
                        video.safePause()
                        videoElement = null
                    },
                )
            }
        }
    }
}
