package io.github.kdroidfilter.composemediaplayer

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.ContentScale
import io.github.kdroidfilter.composemediaplayer.jsinterop.HLS_JS_CDN_URL
import io.github.kdroidfilter.composemediaplayer.jsinterop.HLS_MIME_TYPE
import io.github.kdroidfilter.composemediaplayer.jsinterop.HlsHandle
import io.github.kdroidfilter.composemediaplayer.jsinterop.MediaError
import io.github.kdroidfilter.composemediaplayer.jsinterop.attachHlsJs
import io.github.kdroidfilter.composemediaplayer.jsinterop.ensureHlsJsLoaded
import io.github.kdroidfilter.composemediaplayer.jsinterop.isHlsJsLoaded
import io.github.kdroidfilter.composemediaplayer.jsinterop.isHlsJsSupported
import io.github.kdroidfilter.composemediaplayer.jsinterop.isHlsSource
import io.github.kdroidfilter.composemediaplayer.jsinterop.supportsNativeHls
import io.github.kdroidfilter.composemediaplayer.subtitle.ComposeSubtitleLayer
import io.github.kdroidfilter.composemediaplayer.util.FullScreenLayout
import io.github.kdroidfilter.composemediaplayer.util.TaggedLogger
import io.github.kdroidfilter.composemediaplayer.util.toTimeMs
import kotlinx.browser.document
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLVideoElement
import org.w3c.dom.events.Event
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.math.abs

internal val webVideoLogger = TaggedLogger("WebVideoPlayerSurface")

// Cache mime type mappings for better performance
internal val EXTENSION_TO_MIME_TYPE =
    mapOf(
        "mp4" to "video/mp4",
        "webm" to "video/webm",
        "ogg" to "video/ogg",
        "mov" to "video/quicktime",
        "avi" to "video/x-msvideo",
        "mkv" to "video/x-matroska",
        "m3u8" to "application/x-mpegURL",
    )

// Helper functions for common operations
@OptIn(ExperimentalWasmJsInterop::class)
internal fun HTMLVideoElement.safePlay() {
    try {
        play()
    } catch (e: Exception) {
        webVideoLogger.e { "Error playing video: ${e.message}" }
    }
}

internal fun HTMLVideoElement.safePause() {
    try {
        pause()
    } catch (e: Exception) {
        webVideoLogger.e { "Error pausing video: ${e.message}" }
    }
}

internal fun HTMLVideoElement.safeSetPlaybackRate(rate: Float) {
    try {
        playbackRate = rate.toDouble()
    } catch (e: Exception) {
        webVideoLogger.e { "Error setting playback rate: ${e.message}" }
    }
}

internal fun HTMLVideoElement.safeSetCurrentTime(time: Double) {
    try {
        currentTime = time
    } catch (e: Exception) {
        webVideoLogger.e { "Error seeking to ${time}s: ${e.message}" }
    }
}

internal fun HTMLVideoElement.addEventListeners(
    scope: CoroutineScope,
    playerState: VideoPlayerState,
    events: Map<String, (Event) -> Unit>,
    loadingEvents: Map<String, Boolean> = emptyMap(),
) {
    events.forEach { (event, handler) ->
        addEventListener(event, handler)
    }

    loadingEvents.forEach { (event, isLoading) ->
        if (playerState is DefaultVideoPlayerState) {
            addEventListener(event) {
                scope.launch { playerState._isLoading = isLoading }
            }
        }
    }
}

internal fun mapHlsError(
    type: String,
    details: String,
): VideoPlayerError {
    val suffix = if (details.isNotEmpty()) " ($details)" else ""
    return when (type) {
        "networkError" -> VideoPlayerError.NetworkError("HLS network error$suffix")
        "mediaError", "muxError" -> VideoPlayerError.CodecError("HLS media error$suffix")
        else -> VideoPlayerError.UnknownError("HLS error: $type$suffix")
    }
}

fun Modifier.videoRatioClip(
    videoRatio: Float?,
    contentScale: ContentScale = ContentScale.Fit,
): Modifier = drawBehind { videoRatio?.let { drawVideoRatioRect(it, contentScale) } }

// Optimized drawing function to reduce calculations during rendering
private fun DrawScope.drawVideoRatioRect(
    ratio: Float,
    contentScale: ContentScale,
) {
    val containerWidth = size.width
    val containerHeight = size.height
    val containerRatio = containerWidth / containerHeight

    when (contentScale) {
        ContentScale.Fit, ContentScale.Inside -> {
            val (rectWidth, rectHeight) =
                if (containerRatio > ratio) {
                    val height = containerHeight
                    val width = height * ratio
                    width to height
                } else {
                    val width = containerWidth
                    val height = width / ratio
                    width to height
                }
            val xOffset = (containerWidth - rectWidth) / 2f
            val yOffset = (containerHeight - rectHeight) / 2f
            drawRect(
                color = Color.Transparent,
                blendMode = BlendMode.Clear,
                topLeft = Offset(xOffset, yOffset),
                size = Size(rectWidth, rectHeight),
            )
        }
        ContentScale.Crop -> {
            val (rectWidth, rectHeight) =
                if (containerRatio < ratio) {
                    val height = containerHeight
                    val width = height * ratio
                    width to height
                } else {
                    val width = containerWidth
                    val height = width / ratio
                    width to height
                }
            val xOffset = (containerWidth - rectWidth) / 2f
            val yOffset = (containerHeight - rectHeight) / 2f
            drawRect(
                color = Color.Transparent,
                blendMode = BlendMode.Clear,
                topLeft = Offset(xOffset, yOffset),
                size = Size(rectWidth, rectHeight),
            )
        }
        ContentScale.FillWidth -> {
            val width = containerWidth
            val height = width / ratio
            val yOffset = (containerHeight - height) / 2f
            drawRect(
                color = Color.Transparent,
                blendMode = BlendMode.Clear,
                topLeft = Offset(0f, yOffset),
                size = Size(width, height),
            )
        }
        ContentScale.FillHeight -> {
            val height = containerHeight
            val width = height * ratio
            val xOffset = (containerWidth - width) / 2f
            drawRect(
                color = Color.Transparent,
                blendMode = BlendMode.Clear,
                topLeft = Offset(xOffset, 0f),
                size = Size(width, height),
            )
        }
        ContentScale.FillBounds -> {
            drawRect(
                color = Color.Transparent,
                blendMode = BlendMode.Clear,
                topLeft = Offset(0f, 0f),
                size = Size(containerWidth, containerHeight),
            )
        }
        else -> {
            val (rectWidth, rectHeight) =
                if (containerRatio > ratio) {
                    val height = containerHeight
                    val width = height * ratio
                    width to height
                } else {
                    val width = containerWidth
                    val height = width / ratio
                    width to height
                }
            val xOffset = (containerWidth - rectWidth) / 2f
            val yOffset = (containerHeight - rectHeight) / 2f
            drawRect(
                color = Color.Transparent,
                blendMode = BlendMode.Clear,
                topLeft = Offset(xOffset, yOffset),
                size = Size(rectWidth, rectHeight),
            )
        }
    }
}

@Composable
internal fun SubtitleOverlay(playerState: VideoPlayerState) {
    if (!playerState.subtitlesEnabled || playerState.currentSubtitleTrack == null) {
        return
    }

    val durationMs =
        remember(playerState.durationText) {
            playerState.durationText.toTimeMs()
        }

    val currentTimeMs =
        remember(playerState.sliderPos, durationMs) {
            ((playerState.sliderPos / 1000f) * durationMs).toLong()
        }

    ComposeSubtitleLayer(
        currentTimeMs = currentTimeMs,
        durationMs = durationMs,
        isPlaying = playerState.isPlaying,
        subtitleTrack = playerState.currentSubtitleTrack,
        subtitlesEnabled = true,
        textStyle = playerState.subtitleTextStyle,
        backgroundColor = playerState.subtitleBackgroundColor,
    )
}

@Composable
internal fun VideoBox(
    playerState: VideoPlayerState,
    videoRatio: Float?,
    contentScale: ContentScale,
    isFullscreenMode: Boolean,
    overlay: @Composable () -> Unit,
) {
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(if (isFullscreenMode) Color.Black else Color.Transparent)
                .videoRatioClip(videoRatio, contentScale),
    ) {
        SubtitleOverlay(playerState)
        Box(modifier = Modifier.fillMaxSize()) {
            overlay()
        }
    }
}

@Composable
internal fun VideoContentLayout(
    playerState: VideoPlayerState,
    modifier: Modifier,
    videoRatio: Float?,
    contentScale: ContentScale,
    overlay: @Composable () -> Unit,
    videoElementContent: @Composable () -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        if (playerState.isFullscreen) {
            FullScreenLayout(onDismissRequest = { playerState.isFullscreen = false }) {
                Box(
                    modifier = Modifier.fillMaxSize().background(Color.Black),
                    contentAlignment = Alignment.Center,
                ) {
                    VideoBox(playerState, videoRatio, contentScale, true, overlay)
                }
            }
        } else {
            Box(modifier = modifier) {
                VideoBox(playerState, videoRatio, contentScale, false, overlay)
            }
        }
        videoElementContent()
    }
}

internal fun HTMLVideoElement.applyInteropBehindCanvas() {
    val wrapper = parentElement as? HTMLElement ?: return
    wrapper.style.apply {
        zIndex = "-1"
        setProperty("pointer-events", "none")
        backgroundColor = "transparent"
        display = "flex"
        alignItems = "center"
        justifyContent = "center"
    }
}

internal fun HTMLVideoElement.applyContentScale(
    contentScale: ContentScale,
    videoRatio: Float?,
) {
    style.apply {
        backgroundColor = "black"
        setProperty("pointer-events", "none")
        display = "block"

        when (contentScale) {
            ContentScale.Crop -> {
                width = "100%"
                height = "100%"
                objectFit = "cover"
            }
            ContentScale.FillBounds -> {
                width = "100%"
                height = "100%"
                objectFit = "fill"
            }
            ContentScale.FillWidth -> {
                objectFit = "contain"
                if (videoRatio != null) {
                    width = "100%"
                    height = "auto"
                } else {
                    width = "100%"
                    height = "100%"
                }
            }
            ContentScale.FillHeight -> {
                objectFit = "contain"
                if (videoRatio != null) {
                    width = "auto"
                    height = "100%"
                } else {
                    width = "100%"
                    height = "100%"
                }
            }
            else -> {
                width = "100%"
                height = "100%"
                objectFit = "contain"
            }
        }
    }
}

internal fun createVideoElement(useCors: Boolean = true): HTMLVideoElement =
    (document.createElement("video") as HTMLVideoElement).apply {
        controls = false
        style.width = "100%"
        style.height = "100%"
        style.backgroundColor = "black"
        style.setProperty("pointer-events", "none")
        style.display = "block"

        if (useCors) {
            crossOrigin = "anonymous"
        } else {
            removeAttribute("crossorigin")
        }

        setAttribute("playsinline", "")
        setAttribute("webkit-playsinline", "")
        setAttribute("preload", "auto")
        setAttribute("x-webkit-airplay", "allow")
    }

internal fun setupVideoElement(
    video: HTMLVideoElement,
    playerState: VideoPlayerState,
    scope: CoroutineScope,
    useCors: Boolean = true,
    onCorsError: () -> Unit = {},
) {
    var corsErrorDetected = false

    playerState.clearError()
    playerState.metadata.audioChannels = null
    playerState.metadata.audioSampleRate = null

    if (playerState is DefaultVideoPlayerState) {
        video.addEventListeners(
            scope = scope,
            playerState = playerState,
            events =
                mapOf(
                    "timeupdate" to { event -> playerState.onTimeUpdateEvent(event) },
                    "ended" to {
                        scope.launch {
                            if (playerState.loop) {
                                video.safeSetCurrentTime(0.0)
                                video.safePlay()
                                playerState.sliderPos = 0f
                                playerState.onRestart?.invoke()
                            } else {
                                playerState.pause()
                                playerState.onPlaybackEnded?.invoke()
                            }
                        }
                    },
                ),
            loadingEvents =
                mapOf(
                    "seeking" to true,
                    "waiting" to true,
                    "playing" to false,
                    "seeked" to false,
                    "canplaythrough" to false,
                    "canplay" to false,
                ),
        )
    }

    val conditionalLoadingEvents =
        mapOf(
            "suspend" to { video.readyState >= 3 },
            "loadedmetadata" to { true },
        )

    conditionalLoadingEvents.forEach { (event, condition) ->
        video.addEventListener(event) {
            scope.launch {
                if (playerState is DefaultVideoPlayerState && condition()) {
                    playerState._isLoading = false
                }

                if (event == "loadedmetadata") {
                    if (playerState.isPlaying) {
                        video.safePlay()
                    }
                }
            }
        }
    }

    video.addEventListener("error") {
        scope.launch {
            if (playerState is DefaultVideoPlayerState) {
                playerState._isLoading = false
            }
            corsErrorDetected = true

            val error = video.error
            val sourceIsHls =
                playerState is DefaultVideoPlayerState && isHlsSource(playerState.sourceUri ?: "")
            if (error != null) {
                if (useCors && !sourceIsHls) {
                    // CORS retry doesn't apply to HLS — hls.js does its own segment fetching,
                    // and re-creating the video element would invalidate the active HLS handle.
                    playerState.clearError()
                    onCorsError()
                } else {
                    val errorMsg =
                        if (error.code == MediaError.MEDIA_ERR_SRC_NOT_SUPPORTED) {
                            "Failed to load because the video format is not supported"
                        } else {
                            "Failed to load because no supported source was found"
                        }
                    if (playerState is DefaultVideoPlayerState) {
                        playerState.setError(VideoPlayerError.SourceError(errorMsg))
                    }
                }
            }
        }
    }

    video.loop = playerState.loop

    if (video.src.isNotEmpty() && playerState.isPlaying) {
        video.safePlay()
    }
}

internal fun DefaultVideoPlayerState.onTimeUpdateEvent(event: Event) {
    (event.target as? HTMLVideoElement)?.let {
        onTimeUpdate(it.currentTime.toFloat(), it.duration.toFloat())
    }
}

internal fun HTMLVideoElement.setupMetadataListener(
    playerState: VideoPlayerState,
    onVideoRatioChange: (Float) -> Unit,
) {
    // Tracks the last src for which filename/title were extracted, so we re-extract on source
    // change but skip the work when the same src fires multiple dimension-bearing events.
    // The aspect ratio is reported on every event because adaptive HLS renditions can switch
    // intrinsic dimensions mid-stream; Compose state dedupes equal values.
    var titleExtractedFor: String? = null

    val syncDimensions: () -> Unit = {
        val width = videoWidth
        val height = videoHeight
        if (height != 0 && width != 0) {
            onVideoRatioChange(width.toFloat() / height.toFloat())

            with(playerState.metadata) {
                this.width = width
                this.height = height
                val rawDuration = this@setupMetadataListener.duration
                duration = if (rawDuration.isFinite()) (rawDuration * 1000).toLong() else 0L

                val src = this@setupMetadataListener.src
                if (src.isNotEmpty() && titleExtractedFor != src) {
                    titleExtractedFor = src
                    val lastDotIndex = src.lastIndexOf('.')
                    if (lastDotIndex > 0 && lastDotIndex < src.length - 1) {
                        val extension = src.substring(lastDotIndex + 1).lowercase()
                        // Only override mimeType when the extension is recognized; otherwise keep
                        // whatever the source-attach effect already set (e.g. HLS_MIME_TYPE).
                        EXTENSION_TO_MIME_TYPE[extension]?.let { mimeType = it }
                    }

                    try {
                        val lastSlashIndex = src.lastIndexOf('/')
                        val lastBackslashIndex = src.lastIndexOf('\\')
                        val startIndex = maxOf(lastSlashIndex, lastBackslashIndex) + 1

                        if (startIndex > 0 && startIndex < src.length) {
                            val endIndex = if (lastDotIndex > startIndex) lastDotIndex else src.length
                            val filename = src.substring(startIndex, endIndex)
                            if (filename.isNotEmpty()) {
                                title = filename
                            }
                        }
                    } catch (e: Exception) {
                        webVideoLogger.w { "Failed to extract title from filename: ${e.message}" }
                    }
                }
            }
        }
    }

    // Safari often fires `loadedmetadata` for HLS before `videoWidth`/`videoHeight` are populated.
    // The dimensions only become valid after the first frame is decoded (`loadeddata`) or when
    // the intrinsic size changes (`resize`). Without a non-zero ratio, `videoRatioClip` does not
    // punch a transparent cutout in the Compose canvas and the player renders as a black square
    // even though playback is happening. Listen on every event that can deliver the dimensions.
    listOf("loadedmetadata", "loadeddata", "resize", "canplay").forEach { event ->
        addEventListener(event) { syncDimensions() }
    }
}

@Composable
internal fun VideoPlayerEffects(
    playerState: VideoPlayerState,
    videoElement: HTMLVideoElement?,
    scope: CoroutineScope,
    useCors: Boolean,
    onCorsRetryNeeded: () -> Unit,
    onLastPositionChange: (Double) -> Unit,
    onWasPlayingChange: (Boolean) -> Unit,
    lastPosition: Double,
    wasPlaying: Boolean,
) {
    // Handle fullscreen
    LaunchedEffect(playerState.isFullscreen) {
        try {
            if (!playerState.isFullscreen) {
                FullscreenManager.exitFullscreen()
            }
        } catch (e: Exception) {
            webVideoLogger.e { "Error handling fullscreen: ${e.message}" }
        }
    }

    // Listen for fullscreen change events
    DisposableEffect(Unit) {
        val fullscreenChangeListener: (Event) -> Unit = {
            videoElement?.let { video ->
                val isDocumentFullscreen = video.ownerDocument?.fullscreenElement != null
                if (!isDocumentFullscreen && playerState.isFullscreen) {
                    playerState.isFullscreen = false
                }
            }
        }

        val fullscreenEvents =
            listOf(
                "fullscreenchange",
                "webkitfullscreenchange",
                "mozfullscreenchange",
                "MSFullscreenChange",
            )

        fullscreenEvents.forEach { event ->
            document.addEventListener(event, fullscreenChangeListener)
        }

        onDispose {
            fullscreenEvents.forEach { event ->
                document.removeEventListener(event, fullscreenChangeListener)
            }
        }
    }

    // Handle source change effect — branches between native playback and hls.js for `.m3u8` URLs.
    // Uses DisposableEffect so the previous hls.js handle is destroyed before a new attach
    // and on element disposal.

    if (playerState is DefaultVideoPlayerState) {
        DisposableEffect(videoElement, playerState.sourceUri) {
            val video = videoElement
            val sourceUri = playerState.sourceUri ?: ""

            var hlsHandle: HlsHandle? = null
            var cancelled = false

            if (video != null && sourceUri.isNotEmpty()) {
                playerState.clearError()

                val sourceIsHls = isHlsSource(sourceUri)
                val nativeHls = video.supportsNativeHls()

                // Safari renders a black frame (audio-only) when an HLS source is loaded into a
                // <video crossorigin="anonymous"> whose segments don't return CORS headers. Unlike a
                // CORS failure on a regular MP4, no `error` event fires — playback "succeeds" but the
                // frame is hidden as tainted. Force the element to be recreated without crossOrigin
                // and let the next effect run attach the source on the fresh element.
                if (sourceIsHls && nativeHls && useCors) {
                    onCorsRetryNeeded()
                    return@DisposableEffect onDispose { cancelled = true }
                }

                val needsHlsJs = sourceIsHls && !nativeHls

                if (needsHlsJs) {
                    val attach: () -> Unit = attach@{
                        if (cancelled) return@attach
                        if (!isHlsJsSupported()) {
                            playerState.setError(
                                VideoPlayerError.SourceError("HLS is not supported in this browser"),
                            )
                            return@attach
                        }
                        playerState.metadata.mimeType = HLS_MIME_TYPE
                        val handle =
                            attachHlsJs(
                                video = video,
                                url = sourceUri,
                                onManifestParsed = { /* element fires `loadedmetadata` separately */ },
                                onFatalError = { type, details ->
                                    scope.launch {
                                        if (!cancelled) {
                                            playerState.setError(mapHlsError(type, details))
                                        }
                                    }
                                },
                            )
                        if (handle == null) {
                            playerState.setError(
                                VideoPlayerError.SourceError("Failed to initialize HLS playback"),
                            )
                            return@attach
                        }
                        hlsHandle = handle
                        if (playerState.isPlaying) video.safePlay() else video.safePause()
                    }

                    if (isHlsJsLoaded()) {
                        attach()
                    } else {
                        ensureHlsJsLoaded { loaded ->
                            if (cancelled) return@ensureHlsJsLoaded
                            if (!loaded) {
                                playerState.setError(
                                    VideoPlayerError.NetworkError(
                                        "Failed to load HLS support library from $HLS_JS_CDN_URL",
                                    ),
                                )
                            } else {
                                attach()
                            }
                        }
                    }
                } else {
                    if (isHlsSource(sourceUri)) {
                        playerState.metadata.mimeType = HLS_MIME_TYPE
                    }
                    video.src = sourceUri
                    video.load()
                    if (playerState.isPlaying) video.safePlay() else video.safePause()
                }
            }

            onDispose {
                cancelled = true
                hlsHandle?.destroy()
                hlsHandle = null
            }
        }
    }
    // Handle play/pause
    LaunchedEffect(videoElement, playerState.isPlaying) {
        videoElement?.let { video ->
            if (playerState.isPlaying) video.safePlay() else video.safePause()
        }
    }

    // Loop is handled manually via the "ended" event to support the onRestart callback

    // Store state before video element recreation
    LaunchedEffect(useCors) {
        videoElement?.let {
            onLastPositionChange(it.currentTime)
            onWasPlayingChange(playerState.isPlaying)
        }
    }

    // Restore state after video element recreation
    LaunchedEffect(videoElement, useCors) {
        videoElement?.let { video ->
            if (lastPosition > 0) {
                video.safeSetCurrentTime(lastPosition)
                onLastPositionChange(0.0)
            }

            if (wasPlaying) {
                video.safePlay()
                onWasPlayingChange(false)
            }
        }
    }

    // Handle seeking — react to both sliderPos changes and drag end (userDragging → false)
    LaunchedEffect(playerState.sliderPos, playerState.userDragging) {
        if (playerState is DefaultVideoPlayerState && !playerState.userDragging && playerState.hasMedia) {
            playerState.seekJob?.cancel()

            videoElement?.let { video ->
                val duration = video.duration.toFloat()
                if (duration > 0f) {
                    val newTime = (playerState.sliderPos / DefaultVideoPlayerState.PERCENTAGE_MULTIPLIER) * duration
                    val currentTime = video.currentTime

                    if (abs(currentTime - newTime) > 0.5) {
                        playerState.seekJob =
                            scope.launch {
                                video.safeSetCurrentTime(newTime.toDouble())
                            }
                    }
                }
            }
        }
    }

    // Listen for external play/pause events
    DisposableEffect(videoElement) {
        val video = videoElement ?: return@DisposableEffect onDispose {}

        val playListener: (Event) -> Unit = {
            if (!playerState.isPlaying) scope.launch { playerState.play() }
        }

        val pauseListener: (Event) -> Unit = {
            if (playerState.isPlaying) scope.launch { playerState.pause() }
        }

        video.addEventListener("play", playListener)
        video.addEventListener("pause", pauseListener)

        onDispose {
            video.removeEventListener("play", playListener)
            video.removeEventListener("pause", pauseListener)
        }
    }
}

@Composable
internal fun VideoVolumeAndSpeedEffects(
    playerState: VideoPlayerState,
    videoElement: HTMLVideoElement?,
) {
    if (playerState !is DefaultVideoPlayerState) {
        webVideoLogger.e {
            """
                Expected ${DefaultVideoPlayerState::class} but found ${playerState::class}.
                Volume and speed settings won't work.
            """.trimIndent()
        }
        return
    }

    DisposableEffect(videoElement) {
        val video = videoElement ?: return@DisposableEffect onDispose {}

        // Init video element state when video is loaded
        // Volume could be changed any time but playbackRate require video to be loaded
        val videoLoadedListener: (Event) -> Unit = {
            video.volume = playerState.volume.toDouble()
            video.safeSetPlaybackRate(playerState.playbackSpeed)
        }

        video.addEventListener("canplay", videoLoadedListener)

        // They should change only `playerState` while the video is loading
        // The video element will be updated in `videoLoadedListener`
        playerState.applyVolumeCallback = { value ->
            if (!playerState.isLoading) {
                video.volume = value.toDouble()
            }
        }

        playerState.applyPlaybackSpeedCallback = { value ->
            if (!playerState.isLoading) {
                video.safeSetPlaybackRate(value)
            }
        }

        onDispose {
            video.removeEventListener("canplay", videoLoadedListener)
            playerState.applyVolumeCallback = null
            playerState.applyPlaybackSpeedCallback = null
        }
    }
}
