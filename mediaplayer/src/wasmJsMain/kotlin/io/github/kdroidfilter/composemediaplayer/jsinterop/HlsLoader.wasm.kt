@file:OptIn(ExperimentalWasmJsInterop::class)
// The `js("...")` intrinsic references function parameters by name from the JS string body.
// Static analysis cannot see into the string and flags the params as unused — they are not.
@file:Suppress("UNUSED_PARAMETER")

package io.github.kdroidfilter.composemediaplayer.jsinterop

import kotlinx.browser.document
import org.w3c.dom.HTMLMediaElement
import org.w3c.dom.HTMLScriptElement
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny

private fun globalHlsPresent(): Boolean = js("(typeof globalThis !== 'undefined' ? globalThis : window).Hls != null")

private fun globalHlsSupported(): Boolean =
    js(
        "(function(){var H=(typeof globalThis !== 'undefined' ? globalThis : window).Hls; return !!(H && H.isSupported && H.isSupported());})()",
    )

// Throws on any failure (hls.js missing, constructor failure, attach failure). The Kotlin caller
// catches and translates to the public failure contract (returning null from attachHlsJs).
// Kotlin/Wasm cannot represent a JS-null result in a non-null `JsAny`, so we MUST not return null.
private fun installHlsNative(
    video: HTMLMediaElement,
    url: String,
    onManifestParsed: () -> Unit,
    onFatalError: (String, String) -> Unit,
): JsAny =
    js(
        """(function(){
            var g = (typeof globalThis !== 'undefined' ? globalThis : window);
            if (!g.Hls) throw new Error('hls.js is not available on globalThis');
            var hls = new g.Hls({ enableWorker: true });
            try {
                hls.on('hlsManifestParsed', function(){ onManifestParsed(); });
                hls.on('hlsError', function(e, data){
                    if (data && data.fatal) {
                        onFatalError(String(data.type || 'unknown'), String(data.details || ''));
                    }
                });
                hls.loadSource(url);
                hls.attachMedia(video);
                return hls;
            } catch (err) {
                // Tear down the partially-initialized instance so workers/buffers don't leak.
                try { hls.destroy(); } catch (_) {}
                throw err;
            }
        })()""",
    )

private fun destroyHlsNative(handle: JsAny) {
    js("try { if (handle && handle.destroy) handle.destroy(); } catch (e) {}")
}

internal actual class HlsHandle(
    private val raw: JsAny,
) {
    actual fun destroy() {
        destroyHlsNative(raw)
    }
}

internal actual fun isHlsJsLoaded(): Boolean = globalHlsPresent()

internal actual fun isHlsJsSupported(): Boolean = globalHlsSupported()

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
    script.setAttribute("crossorigin", "anonymous")
    script.setAttribute("async", "")

    val complete: (Boolean) -> Unit = { success ->
        val cbs = pendingLoadCallbacks
        pendingLoadCallbacks = null
        cbs?.forEach { it(success) }
    }

    script.addEventListener("load") { complete(true) }
    script.addEventListener("error") { complete(false) }

    document.head?.appendChild(script)
}

internal actual fun attachHlsJs(
    video: HTMLMediaElement,
    url: String,
    onManifestParsed: () -> Unit,
    onFatalError: (errorType: String, details: String) -> Unit,
): HlsHandle? =
    try {
        HlsHandle(installHlsNative(video, url, onManifestParsed, onFatalError))
    } catch (e: Throwable) {
        onFatalError("internal", e.message ?: "Failed to instantiate hls.js")
        null
    }
