@file:OptIn(ExperimentalWasmJsInterop::class)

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

private fun installHlsNative(
    video: HTMLMediaElement,
    url: String,
    onManifestParsed: () -> Unit,
    onFatalError: (String, String) -> Unit,
): JsAny? =
    js(
        """(function(){
            try {
                var g = (typeof globalThis !== 'undefined' ? globalThis : window);
                if (!g.Hls) return null;
                var hls = new g.Hls({ enableWorker: true });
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
                onFatalError('internal', String((err && err.message) || err));
                return null;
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

internal actual fun ensureHlsJsLoaded(onReady: (Boolean) -> Unit) {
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
    onFatalError: (String, String) -> Unit,
): HlsHandle? {
    val raw = installHlsNative(video, url, onManifestParsed, onFatalError) ?: return null
    return HlsHandle(raw)
}
