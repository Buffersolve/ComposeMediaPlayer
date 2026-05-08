package io.github.kdroidfilter.composemediaplayer.jsinterop

import io.github.kdroidfilter.composemediaplayer.CorsMode
import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.CanPlayTypeResult
import org.w3c.dom.EMPTY
import org.w3c.dom.HTMLMediaElement

/**
 * True when [uri] looks like an HLS playlist (`.m3u8` after stripping query/fragment).
 */
internal fun isHlsSource(uri: String): Boolean {
    val cleaned =
        uri
            .substringBefore('?')
            .substringBefore('#')
            .lowercase()
    return cleaned.endsWith(".m3u8")
}

/**
 * True when the browser's HTMLMediaElement can play HLS natively (Safari/iOS, plus iOS
 * variants of Chrome/Firefox/Edge which Apple's App Store policy forces onto WebKit).
 *
 * **Why the UA gate.** `canPlayType("application/x-mpegURL")` returns `"maybe"` on some
 * Chromium-based desktop browsers even though they cannot actually play HLS. Trusting the
 * MIME probe alone routes those browsers to the native pipeline, skips hls.js entirely,
 * and feeds encrypted CMAF directly into a `<video>` element with no key system — which
 * surfaces as a generic `MEDIA_ERR_SRC_NOT_SUPPORTED` and (worse) makes
 * [selectDrmForRoute] pick the FairPlay entry on a browser that has no FairPlay CDM.
 *
 * The UA check below allowlists exactly the WebKit-based browsers and excludes
 * Chromium/Edge/Firefox desktop, which is the only signal browsers actually report
 * reliably enough to disambiguate.
 */
internal fun HTMLMediaElement.supportsNativeHls(): Boolean =
    isAppleWebKitBrowser() && canPlayType(HLS_MIME_TYPE) != CanPlayTypeResult.EMPTY

internal const val HLS_MIME_TYPE = "application/x-mpegURL"

/**
 * Identifies Apple WebKit browsers (Safari macOS / iPadOS / iOS, plus iOS-only variants of
 * other browsers — `CriOS`, `FxiOS`, `EdgiOS` — which Apple's policy forces to use WebKit
 * underneath). Excludes desktop Chromium (`Chrome/`), Edge-Chromium (`Edg/`), and desktop
 * Firefox (`Firefox/`); those browsers' iOS counterparts use different UA tokens
 * (`CriOS/`, `EdgiOS/`, `FxiOS/`) and are correctly classified as WebKit by the same rule.
 */
private fun isAppleWebKitBrowser(): Boolean =
    runCatching {
        val ua = window.navigator.userAgent
        val isWebKit = "AppleWebKit/" in ua
        val isChromeDesktop = "Chrome/" in ua
        val isEdgeDesktop = "Edg/" in ua
        val isFirefoxDesktop = "Firefox/" in ua
        isWebKit && !isChromeDesktop && !isEdgeDesktop && !isFirefoxDesktop
    }.getOrDefault(false)

/**
 * Cached browser-level "can this UA play HLS natively?" probe. Built once with a throwaway
 * `<video>` element so the answer is available before we have a real one (used by
 * [resolveCorsMode] to compute the effective [CorsMode] for [CorsMode.Auto]).
 */
internal val nativeHlsCapability: Boolean by lazy {
    runCatching {
        if (!isAppleWebKitBrowser()) return@runCatching false
        val test = document.createElement("video") as HTMLMediaElement
        test.canPlayType(HLS_MIME_TYPE) != CanPlayTypeResult.EMPTY
    }.getOrDefault(false)
}

/**
 * Resolves [CorsMode.Auto] to a concrete mode based on whether the source plays via native
 * HLS. Returns [requested] unchanged for explicit modes — the user opted out of automatic
 * fallback.
 *
 * Auto rule: HLS-on-Safari → [CorsMode.None] (avoids the silent black-frame from CORS-tainted
 * segments); everything else → [CorsMode.Anonymous].
 */
internal fun resolveCorsMode(
    requested: CorsMode,
    sourceUri: String,
): CorsMode =
    when (requested) {
        CorsMode.Auto ->
            if (sourceUri.isNotEmpty() && isHlsSource(sourceUri) && nativeHlsCapability) {
                CorsMode.None
            } else {
                CorsMode.Anonymous
            }
        else -> requested
    }
