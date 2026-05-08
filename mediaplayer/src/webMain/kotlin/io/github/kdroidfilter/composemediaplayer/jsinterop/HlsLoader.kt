package io.github.kdroidfilter.composemediaplayer.jsinterop

import io.github.kdroidfilter.composemediaplayer.MediaSourceOptions
import org.w3c.dom.HTMLMediaElement

/**
 * Per-target wrapper around a hls.js instance attached to a video element.
 *
 * Always call [destroy] when the element is released or the source changes — hls.js
 * spawns workers and holds buffers that must be released explicitly.
 */
internal expect class HlsHandle {
    fun destroy()
}

/**
 * URL hls.js is fetched from when not already present on `globalThis.Hls`.
 * Pinned to a minor version to keep playback behavior stable.
 *
 * Hosting your own copy: include hls.js via a `<script>` tag in your `index.html` (or set
 * `globalThis.Hls = ...` before opening any `.m3u8` source). [isHlsJsLoaded] then returns
 * `true` and the runtime CDN fetch is skipped — useful for offline/CSP/air-gapped deployments.
 */
internal const val HLS_JS_CDN_URL = "https://cdn.jsdelivr.net/npm/hls.js@1.5/dist/hls.min.js"

/** True when hls.js is already accessible on `globalThis.Hls`. */
internal expect fun isHlsJsLoaded(): Boolean

/**
 * Reports whether hls.js (once loaded) thinks Media Source Extensions are usable
 * in this browser. Returns `false` if the script has not been loaded yet.
 */
internal expect fun isHlsJsSupported(): Boolean

/**
 * Loads hls.js from the CDN if not already present. [onReady] is invoked with `true`
 * once the script is available, or `false` if the load failed. Concurrent calls are
 * coalesced into a single `<script>` injection.
 */
internal expect fun ensureHlsJsLoaded(onReady: (loaded: Boolean) -> Unit)

/**
 * Instantiates a hls.js player, attaches it to [video], and starts loading [url].
 *
 * @param options per-source [MediaSourceOptions]. The implementation forwards
 *   `options.headers` to hls.js's `xhrSetup` and `options.drm` (Widevine, PlayReady, ClearKey)
 *   to hls.js's `emeEnabled` + `drmSystems` config. FairPlay is NOT routed through hls.js —
 *   it is handled by the native Safari path before the source attaches.
 * @param onManifestParsed fires once the manifest is parsed and playback is ready.
 * @param onFatalError fires for fatal hls.js errors with `(errorType, details)`.
 * @return a handle to call [HlsHandle.destroy] on, or `null` if hls.js is unavailable.
 */
internal expect fun attachHlsJs(
    video: HTMLMediaElement,
    url: String,
    options: MediaSourceOptions,
    onManifestParsed: () -> Unit,
    onFatalError: (errorType: String, details: String) -> Unit,
): HlsHandle?
