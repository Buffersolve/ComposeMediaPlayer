package io.github.kdroidfilter.composemediaplayer.jsinterop

import io.github.kdroidfilter.composemediaplayer.MediaSourceOptions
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
    options: MediaSourceOptions,
    onManifestParsed: () -> Unit,
    onFatalError: (errorType: String, details: String) -> Unit,
): HlsHandle? {
    val ctor = globalHls() ?: return null
    val cfg = options.toHlsJsConfig()
    return try {
        // Build hls.js config dynamically: enable workers, attach xhrSetup for custom headers,
        // and configure DRM (drmSystems + emeEnabled) when a key system is set.
        val hlsConfig: dynamic = js("{ enableWorker: true }")

        if (cfg.headerNames.isNotEmpty()) {
            hlsConfig.xhrSetup =
                { xhr: dynamic, _: dynamic ->
                    cfg.headerNames.forEachIndexed { idx, name ->
                        try {
                            xhr.setRequestHeader(name, cfg.headerValues[idx])
                        } catch (_: Throwable) {
                            // Ignore — some headers (e.g. forbidden header names) cannot be set.
                        }
                    }
                }
        }

        if (cfg.emeEnabled) {
            hlsConfig.emeEnabled = true
            // Install every advertised key system. hls.js probes them with
            // `requestMediaKeySystemAccess` and uses whichever the browser supports.
            val systems: dynamic = js("{}")
            cfg.keySystemNames.forEachIndexed { idx, keySystem ->
                val systemCfg: dynamic = js("{}")
                systemCfg.licenseUrl = cfg.keySystemLicenseUrls[idx]
                systems[keySystem] = systemCfg
            }
            hlsConfig.drmSystems = systems

            // hls.js's `drmSystems` per-key-system schema does NOT include a header map.
            // The documented hook for mutating license-only XHRs is the top-level
            // `licenseXhrSetup` callback; it fires for license requests only (vs `xhrSetup`
            // which fires for every XHR — segments, keys, etc.). Apply DRM headers there so
            // they reach the license server without leaking onto unrelated requests.
            //
            // Critical: hls.js calls `licenseXhrSetup` BEFORE `xhr.open()` so consumers may
            // override method/url. setRequestHeader before open throws InvalidStateError,
            // so we MUST open first. hls.js skips its own auto-open if readyState is non-zero.
            if (cfg.licenseHeaderNames.isNotEmpty()) {
                hlsConfig.licenseXhrSetup =
                    { xhr: dynamic, url: dynamic, _: dynamic, _: dynamic ->
                        xhr.open("POST", url, true)
                        cfg.licenseHeaderNames.forEachIndexed { idx, name ->
                            try {
                                xhr.setRequestHeader(name, cfg.licenseHeaderValues[idx])
                            } catch (_: Throwable) {
                                // Forbidden header names — ignore.
                            }
                        }
                    }
            }
        }

        val instance = js("new ctor(hlsConfig)")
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
