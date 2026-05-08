package io.github.kdroidfilter.composemediaplayer.jsinterop

import io.github.kdroidfilter.composemediaplayer.DrmConfig
import kotlinx.coroutines.CoroutineScope
import org.w3c.dom.HTMLMediaElement

/**
 * Wires FairPlay Streaming on a Safari `<video>` element.
 *
 * Listens for `webkitneedkey`, fetches the application certificate from
 * [DrmConfig.FairPlay.certificateUrl], builds a Server Playback Context (SPC), POSTs it to
 * [DrmConfig.FairPlay.licenseServerUrl], and feeds the resulting Content Key Context (CKC) back
 * into the WebKit key session.
 *
 * Must be invoked **before** `video.src` is assigned — `webkitneedkey` fires synchronously when
 * the source's encrypted box is parsed, and Safari only delivers the event to listeners that
 * were registered prior.
 *
 * The default flow assumes a license server that:
 * - accepts a raw-binary SPC `POST` body, and
 * - returns a raw-binary CKC response.
 *
 * License servers that expect form-encoded `spc=<base64>&assetId=<id>` payloads, or that reply
 * with base64 CKC, must be wrapped by a proxy until the public API exposes pluggable adapters.
 *
 * No-op on browsers without WebKit FairPlay support — caller is responsible for ensuring this
 * is only invoked on Safari (i.e. when [HTMLMediaElement.supportsNativeHls] is `true`).
 */
internal expect fun installFairPlayKeySession(
    video: HTMLMediaElement,
    config: DrmConfig.FairPlay,
    scope: CoroutineScope,
    onError: (String) -> Unit,
)
