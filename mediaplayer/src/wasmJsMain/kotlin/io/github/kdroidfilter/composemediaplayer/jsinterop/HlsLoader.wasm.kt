@file:OptIn(ExperimentalWasmJsInterop::class)
// The `js("...")` intrinsic references function parameters by name from the JS string body.
// Static analysis cannot see into the string and flags the params as unused — they are not.
@file:Suppress("UNUSED_PARAMETER")

package io.github.kdroidfilter.composemediaplayer.jsinterop

import io.github.kdroidfilter.composemediaplayer.MediaSourceOptions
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
//
// All structured data crosses the boundary as JSON-encoded strings because Kotlin/Wasm
// cannot easily marshal `Map<String, String>` or arrays through the `js("...")` boundary;
// the JS body parses them with `JSON.parse`. Empty string means "no entries".
//
// `keySystemsJson` shape: `{"<keySystem>": "<licenseUrl>", ...}` — installed verbatim into
// hls.js's `drmSystems` config so it can probe each one with `requestMediaKeySystemAccess`.
private fun installHlsNative(
    video: HTMLMediaElement,
    url: String,
    headersJson: String,
    keySystemsJson: String,
    licenseHeadersJson: String,
    onManifestParsed: () -> Unit,
    onFatalError: (String, String) -> Unit,
): JsAny =
    js(
        """(function(){
            var g = (typeof globalThis !== 'undefined' ? globalThis : window);
            if (!g.Hls) throw new Error('hls.js is not available on globalThis');
            var cfg = { enableWorker: true };
            var headers = headersJson ? JSON.parse(headersJson) : {};
            if (Object.keys(headers).length > 0) {
                cfg.xhrSetup = function(xhr, _u){
                    for (var k in headers) {
                        if (Object.prototype.hasOwnProperty.call(headers, k)) {
                            try { xhr.setRequestHeader(k, headers[k]); } catch (e) {}
                        }
                    }
                };
            }
            var keySystems = keySystemsJson ? JSON.parse(keySystemsJson) : {};
            if (Object.keys(keySystems).length > 0) {
                cfg.emeEnabled = true;
                var sys = {};
                for (var ks in keySystems) {
                    if (Object.prototype.hasOwnProperty.call(keySystems, ks)) {
                        sys[ks] = { licenseUrl: keySystems[ks] };
                    }
                }
                cfg.drmSystems = sys;
                // hls.js's per-key-system schema has no header map. Use the top-level
                // licenseXhrSetup hook, which fires for license requests only.
                // hls.js calls licenseXhrSetup BEFORE xhr.open(), so we must open first
                // — setRequestHeader before open throws InvalidStateError. hls.js's
                // post-callback "if (!xhr.readyState) xhr.open(...)" skips when we already did.
                var lh = licenseHeadersJson ? JSON.parse(licenseHeadersJson) : {};
                if (Object.keys(lh).length > 0) {
                    cfg.licenseXhrSetup = function(xhr, url, keysListItem, challenge) {
                        xhr.open('POST', url, true);
                        for (var k in lh) {
                            if (Object.prototype.hasOwnProperty.call(lh, k)) {
                                try { xhr.setRequestHeader(k, lh[k]); } catch (e) {}
                            }
                        }
                    };
                }
            }
            var hls = new g.Hls(cfg);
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
                try { hls.destroy(); } catch (_) {}
                throw err;
            }
        })()""",
    )

// JSON header encoding lives in FairPlayLoader.wasm.kt — same package, reused here.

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
    options: MediaSourceOptions,
    onManifestParsed: () -> Unit,
    onFatalError: (errorType: String, details: String) -> Unit,
): HlsHandle? {
    val cfg = options.toHlsJsConfig()
    val headersJson = mapFromParallelArrays(cfg.headerNames, cfg.headerValues).toJsonHeaders()
    val keySystemsJson =
        mapFromParallelArrays(cfg.keySystemNames, cfg.keySystemLicenseUrls).toJsonHeaders()
    val licenseHeadersJson =
        mapFromParallelArrays(cfg.licenseHeaderNames, cfg.licenseHeaderValues).toJsonHeaders()
    return try {
        HlsHandle(
            installHlsNative(
                video = video,
                url = url,
                headersJson = headersJson,
                keySystemsJson = keySystemsJson,
                licenseHeadersJson = licenseHeadersJson,
                onManifestParsed = onManifestParsed,
                onFatalError = onFatalError,
            ),
        )
    } catch (e: Throwable) {
        onFatalError("internal", e.message ?: "Failed to instantiate hls.js")
        null
    }
}

private fun mapFromParallelArrays(
    keys: Array<String>,
    values: Array<String>,
): Map<String, String> {
    if (keys.isEmpty()) return emptyMap()
    val result = LinkedHashMap<String, String>(keys.size)
    for (i in keys.indices) result[keys[i]] = values[i]
    return result
}
