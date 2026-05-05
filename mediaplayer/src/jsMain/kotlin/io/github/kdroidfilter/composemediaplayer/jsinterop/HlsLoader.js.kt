package io.github.kdroidfilter.composemediaplayer.jsinterop

import kotlinx.browser.document
import org.w3c.dom.HTMLMediaElement
import org.w3c.dom.HTMLScriptElement

internal actual class HlsHandle(
    private val raw: dynamic,
) {
    actual fun destroy() {
        try {
            raw.destroy()
        } catch (_: Throwable) {
            // Already destroyed or never fully initialized — safe to ignore.
        }
    }
}

private fun globalHls(): dynamic = js("(typeof globalThis !== 'undefined' ? globalThis : window).Hls")

internal actual fun isHlsJsLoaded(): Boolean = globalHls() != null

internal actual fun isHlsJsSupported(): Boolean {
    val ctor = globalHls() ?: return false
    return try {
        ctor.isSupported() == true
    } catch (_: Throwable) {
        false
    }
}

private var pendingLoadCallbacks: MutableList<(Boolean) -> Unit>? = null

internal actual fun ensureHlsJsLoaded(onReady: (loaded: Boolean) -> Unit) {
    if (isHlsJsLoaded()) {
        onReady(true)
        return
    }

    val pending = pendingLoadCallbacks
    if (pending != null) {
        pending.add(onReady)
        return
    }

    val callbacks = mutableListOf<(Boolean) -> Unit>().apply { add(onReady) }
    pendingLoadCallbacks = callbacks

    val script = document.createElement("script") as HTMLScriptElement
    script.src = HLS_JS_CDN_URL
    script.asDynamic().crossOrigin = "anonymous"
    script.asDynamic().async = true

    val complete: (Boolean) -> Unit = { success ->
        val cbs = pendingLoadCallbacks
        pendingLoadCallbacks = null
        cbs?.forEach { it(success) }
    }

    script.onload = { complete(true) }
    script.onerror = { _, _, _, _, _ -> complete(false) }

    document.head?.appendChild(script)
}

internal actual fun attachHlsJs(
    video: HTMLMediaElement,
    url: String,
    onManifestParsed: () -> Unit,
    onFatalError: (errorType: String, details: String) -> Unit,
): HlsHandle? {
    val ctor = globalHls() ?: return null
    return try {
        val instance = js("new ctor({ enableWorker: true })")
        instance.on("hlsManifestParsed") { _: dynamic, _: dynamic -> onManifestParsed() }
        instance.on("hlsError") { _: dynamic, data: dynamic ->
            if (data != null && data.fatal == true) {
                val type = (data.type as? String) ?: "unknown"
                val details = (data.details as? String) ?: ""
                onFatalError(type, details)
            }
        }
        instance.loadSource(url)
        instance.attachMedia(video)
        HlsHandle(instance)
    } catch (e: Throwable) {
        onFatalError("internal", e.message ?: "Failed to instantiate hls.js")
        null
    }
}
