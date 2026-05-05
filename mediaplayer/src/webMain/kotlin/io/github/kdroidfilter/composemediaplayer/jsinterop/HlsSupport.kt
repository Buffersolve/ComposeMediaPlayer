package io.github.kdroidfilter.composemediaplayer.jsinterop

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
 * True when the browser's HTMLMediaElement can play HLS natively (Safari/iOS).
 *
 * Implemented by checking that `canPlayType("application/vnd.apple.mpegurl")` returns
 * something other than `EMPTY` (i.e. either `MAYBE` or `PROBABLY`).
 */
internal fun HTMLMediaElement.supportsNativeHls(): Boolean = canPlayType(HLS_MIME_TYPE) != CanPlayTypeResult.EMPTY

internal const val HLS_MIME_TYPE = "application/vnd.apple.mpegurl"
