package io.github.kdroidfilter.composemediaplayer.jsinterop

import io.github.kdroidfilter.composemediaplayer.DrmConfig
import io.github.kdroidfilter.composemediaplayer.MediaSourceOptions

/**
 * Picks the single DRM config relevant to the current playback route, so we don't ship
 * unrelated key-system entries through to hls.js or accidentally install a FairPlay handler
 * on a browser that can't run it.
 *
 * Selection rule:
 * - **Native HLS route** (Safari / iOS) → first [DrmConfig.FairPlay] in [drmList], or `null`.
 *   Other key systems are dropped because Safari's HLS pipeline only speaks FairPlay.
 * - **hls.js route** (Chrome / Firefox / Edge / Android) → first non-FairPlay entry, or
 *   `null`. FairPlay isn't reachable through hls.js's MSE-EME path, so it never qualifies.
 *
 * When multiple non-FairPlay entries are configured, **caller-supplied list order is the
 * tiebreaker**. If you want PlayReady before Widevine on Edge, list PlayReady first.
 */
internal fun selectDrmForRoute(
    drmList: List<DrmConfig>,
    nativeHlsRoute: Boolean,
): DrmConfig? =
    if (nativeHlsRoute) {
        drmList.firstOrNull { it is DrmConfig.FairPlay }
    } else {
        drmList.firstOrNull { it !is DrmConfig.FairPlay }
    }

/**
 * One row in the hls.js `drmSystems` config — a key-system identifier paired with its
 * license server URL. Multiple may be installed for a single source so hls.js can probe
 * the browser's MSE-EME and pick whichever is supported.
 *
 * @property keySystem one of `com.widevine.alpha`, `com.microsoft.playready`,
 *   `org.w3.clearkey`. FairPlay never appears here — it's handled by the native Safari path.
 * @property licenseUrl license server endpoint for this key system.
 */
internal data class HlsKeySystemConfig(
    val keySystem: String,
    val licenseUrl: String,
)

/**
 * Pre-flattened payload describing how to configure a hls.js instance for a given
 * [MediaSourceOptions]. We compute these as plain Kotlin primitives in shared web code so
 * the per-target JS bodies (`HlsLoader.js.kt` / `HlsLoader.wasm.kt`) only have to assemble a
 * JS object — no `JsAny` graph construction across the interop boundary.
 *
 * @property headerNames + [headerValues] parallel arrays of HTTP headers applied to *every*
 *   non-license XHR hls.js makes (segments, init segments, keys) via the top-level
 *   `xhrSetup` hook.
 * @property keySystemNames + [keySystemLicenseUrls] parallel arrays describing the
 *   `drmSystems` entries to install. When empty, EME is not enabled.
 * @property licenseHeaderNames + [licenseHeaderValues] parallel arrays of headers applied to
 *   *license* requests only, via hls.js's top-level `licenseXhrSetup` callback. Computed by
 *   union-merging the `headers` maps of every non-FairPlay [DrmConfig] entry — typically all
 *   key systems behind the same CMAF/cbcs stream want the same auth header (e.g. Axinom's
 *   `X-AxDRM-Message`), so unioning is the pragmatic default. (hls.js's per-key-system
 *   `drmSystems` schema does NOT have a header map — header injection has to happen at the
 *   XHR level.)
 */
internal data class HlsJsConfig(
    val headerNames: Array<String>,
    val headerValues: Array<String>,
    val keySystemNames: Array<String>,
    val keySystemLicenseUrls: Array<String>,
    val licenseHeaderNames: Array<String>,
    val licenseHeaderValues: Array<String>,
) {
    val emeEnabled: Boolean get() = keySystemNames.isNotEmpty()
}

internal fun MediaSourceOptions.toHlsJsConfig(): HlsJsConfig {
    val headerEntries = headers.entries.toList()
    val headerNames = Array(headerEntries.size) { headerEntries[it].key }
    val headerValues = Array(headerEntries.size) { headerEntries[it].value }

    // FairPlay is handled by the native Safari pipeline, NOT hls.js. Drop it here.
    val emeConfigs = drmSystems.filter { it !is DrmConfig.FairPlay }

    val keySystemEntries =
        emeConfigs.mapNotNull { config ->
            val ks =
                when (config) {
                    is DrmConfig.Widevine -> "com.widevine.alpha"
                    is DrmConfig.PlayReady -> "com.microsoft.playready"
                    is DrmConfig.ClearKey -> "org.w3.clearkey"
                    is DrmConfig.FairPlay -> null
                }
            ks?.let { HlsKeySystemConfig(it, config.licenseServerUrl) }
        }

    val keySystemNames = Array(keySystemEntries.size) { keySystemEntries[it].keySystem }
    val keySystemLicenseUrls = Array(keySystemEntries.size) { keySystemEntries[it].licenseUrl }

    // Union all per-DRM `headers` maps. `licenseXhrSetup` is global in hls.js — it doesn't
    // know which key system the request is for. For the common multi-DRM-same-token case
    // (Axinom's CMAF test vectors, every commercial DRM gateway with a single auth scheme),
    // unioning is the right behavior. If two systems supply conflicting values for the same
    // header, the last one in the list wins — explicit caller-controlled order.
    val unionedLicenseHeaders = LinkedHashMap<String, String>()
    emeConfigs.forEach { unionedLicenseHeaders.putAll(it.headers) }
    val licenseHeaderEntries = unionedLicenseHeaders.entries.toList()
    val licenseHeaderNames = Array(licenseHeaderEntries.size) { licenseHeaderEntries[it].key }
    val licenseHeaderValues = Array(licenseHeaderEntries.size) { licenseHeaderEntries[it].value }

    return HlsJsConfig(
        headerNames = headerNames,
        headerValues = headerValues,
        keySystemNames = keySystemNames,
        keySystemLicenseUrls = keySystemLicenseUrls,
        licenseHeaderNames = licenseHeaderNames,
        licenseHeaderValues = licenseHeaderValues,
    )
}
