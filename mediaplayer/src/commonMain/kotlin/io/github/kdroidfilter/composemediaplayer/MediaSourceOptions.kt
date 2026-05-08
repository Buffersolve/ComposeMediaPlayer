package io.github.kdroidfilter.composemediaplayer

/**
 * Cross-origin policy applied when fetching the media (and its segments / keys).
 *
 * Maps to the `<video>.crossOrigin` attribute on the web target, and is forwarded to hls.js's
 * own segment fetcher via `xhrSetup`. On non-web targets the value is currently advisory.
 */
enum class CorsMode {
    /**
     * Library picks the best mode per source. Currently:
     * - Native HLS playback (Safari) uses [None] to avoid Safari's silent black-frame issue
     *   when HLS segments lack CORS headers.
     * - Everything else uses [Anonymous].
     *
     * Default. Choose an explicit mode below to override.
     */
    Auto,

    /**
     * Send the request anonymously (no cookies, no `Authorization` header).
     * Server must respond with `Access-Control-Allow-Origin: *` (or matching origin).
     * Equivalent to `<video crossorigin="anonymous">`.
     */
    Anonymous,

    /**
     * Send credentials (cookies, `Authorization`) with each request.
     * Server must respond with both `Access-Control-Allow-Credentials: true` and a
     * specific (non-`*`) `Access-Control-Allow-Origin`. Equivalent to
     * `<video crossorigin="use-credentials">`.
     */
    UseCredentials,

    /**
     * No CORS at all — the video element has no `crossorigin` attribute. Useful for
     * cross-origin streams that don't return CORS headers (e.g. some HLS providers): playback
     * works, but the resulting media taints any `<canvas>` it is drawn to and cannot be
     * connected to a `MediaElementAudioSourceNode`.
     */
    None,
}

/**
 * DRM configuration for an encrypted media source. Pick the variant matching the key system
 * required by the stream: typically [Widevine] for Chrome / Firefox / Edge / Android,
 * [PlayReady] for Edge / Windows, [FairPlay] for Safari / iOS, [ClearKey] for testing.
 *
 * Multiple variants can be supplied per source via [MediaSourceOptions.drmSystems]; the
 * runtime picks whichever the current browser supports.
 */
sealed class DrmConfig {
    /** Endpoint that exchanges a license challenge for a license response. */
    abstract val licenseServerUrl: String

    /** Extra HTTP headers added to the license request (auth tokens, content IDs, etc.). */
    abstract val headers: Map<String, String>

    data class Widevine(
        override val licenseServerUrl: String,
        override val headers: Map<String, String> = emptyMap(),
        /** Optional service certificate used for privacy-mode license requests. */
        val serviceCertificate: ByteArray? = null,
    ) : DrmConfig() {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Widevine) return false
            return licenseServerUrl == other.licenseServerUrl &&
                headers == other.headers &&
                serviceCertificate.contentEqualsOrBothNull(other.serviceCertificate)
        }

        override fun hashCode(): Int {
            var result = licenseServerUrl.hashCode()
            result = 31 * result + headers.hashCode()
            result = 31 * result + (serviceCertificate?.contentHashCode() ?: 0)
            return result
        }
    }

    data class PlayReady(
        override val licenseServerUrl: String,
        override val headers: Map<String, String> = emptyMap(),
    ) : DrmConfig()

    /**
     * FairPlay Streaming. Requires both an application certificate (fetched once) and a
     * license server (per-key/per-session).
     */
    data class FairPlay(
        override val licenseServerUrl: String,
        /** URL serving the FairPlay application certificate (DER bytes). */
        val certificateUrl: String,
        override val headers: Map<String, String> = emptyMap(),
    ) : DrmConfig()

    /** Clear Key (W3C-spec) — intended for development / testing only. */
    data class ClearKey(
        override val licenseServerUrl: String,
        override val headers: Map<String, String> = emptyMap(),
    ) : DrmConfig()
}

private fun ByteArray?.contentEqualsOrBothNull(other: ByteArray?): Boolean =
    when {
        this == null && other == null -> true
        this == null || other == null -> false
        else -> this.contentEquals(other)
    }

/**
 * Per-source options applied when opening a media URI. Currently honored on the **web**
 * target (both Kotlin/JS and Kotlin/Wasm); other platforms accept the parameter for forward
 * compatibility but ignore it until they grow per-source CORS / DRM support.
 *
 * @property corsMode CORS policy for the `<video>` element and segment fetcher.
 *   Default [CorsMode.Auto].
 * @property headers Extra HTTP headers sent with segment / key / non-license requests.
 *   On the web target, applied via hls.js `xhrSetup` (non-Safari). Native HLS on Safari
 *   does not honor custom headers. **License-request headers belong on each [DrmConfig]
 *   entry's `headers` map**, not here — license XHRs go through `licenseXhrSetup`.
 * @property drmSystems Zero or more DRM configurations the stream advertises. Empty means
 *   clear (or basic AES-128) playback. When multiple are supplied — typical for CMAF/cbcs
 *   streams that pair Widevine + PlayReady + FairPlay against the same content keys — the
 *   runtime picks the variant matching the current browser:
 *   - **Safari / iOS**: uses [DrmConfig.FairPlay] via the native key-session pipeline.
 *   - **Chrome / Firefox / Edge / Android**: forwards every non-FairPlay entry to
 *     hls.js's `drmSystems` config and lets hls.js probe MSE-EME for whichever the UA
 *     supports.
 *   FairPlay-only configs on non-Safari browsers (or Widevine/PlayReady-only configs on
 *   Safari) will reach the playback layer and surface a key-system-not-supported error
 *   rather than silently degrade.
 */
data class MediaSourceOptions(
    val corsMode: CorsMode = CorsMode.Auto,
    val headers: Map<String, String> = emptyMap(),
    val drmSystems: List<DrmConfig> = emptyList(),
) {
    companion object {
        /** Convenience: same as `MediaSourceOptions()`. */
        val Default: MediaSourceOptions = MediaSourceOptions()
    }
}
