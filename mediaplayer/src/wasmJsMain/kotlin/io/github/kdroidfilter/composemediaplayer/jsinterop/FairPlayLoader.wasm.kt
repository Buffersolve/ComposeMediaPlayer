@file:OptIn(ExperimentalWasmJsInterop::class)
@file:Suppress("UNUSED_PARAMETER")

package io.github.kdroidfilter.composemediaplayer.jsinterop

import io.github.kdroidfilter.composemediaplayer.DrmConfig
import kotlinx.coroutines.CoroutineScope
import org.w3c.dom.HTMLMediaElement
import kotlin.js.ExperimentalWasmJsInterop

internal actual fun installFairPlayKeySession(
    video: HTMLMediaElement,
    config: DrmConfig.FairPlay,
    scope: CoroutineScope,
    onError: (String) -> Unit,
) {
    fairPlayInstallJs(
        video = video,
        certificateUrl = config.certificateUrl,
        licenseUrl = config.licenseServerUrl,
        licenseHeadersJson = config.headers.toJsonHeaders(),
        onError = onError,
    )
}

private fun fairPlayInstallJs(
    video: HTMLMediaElement,
    certificateUrl: String,
    licenseUrl: String,
    licenseHeadersJson: String,
    onError: (String) -> Unit,
) {
    js(
        """(function(){
            var fetchCert = function(){
                return fetch(certificateUrl).then(function(r){
                    if (!r.ok) throw new Error('FairPlay certificate fetch failed: ' + r.status);
                    return r.arrayBuffer();
                }).then(function(buf){ return new Uint8Array(buf); });
            };
            var extractContentId = function(initData){
                var view = new DataView(initData.buffer, initData.byteOffset, initData.byteLength);
                var s = '';
                for (var i = 0; i + 1 < initData.byteLength; i += 2) {
                    s += String.fromCharCode(view.getUint16(i, true));
                }
                var idx = s.indexOf('skd://');
                if (idx >= 0) s = s.substring(idx + 6);
                return s;
            };
            var stringToUtf16Array = function(s) {
                // Apple FPS expects content-id as UTF-16 (host-endian, LE on browser targets).
                // UTF-8 encoding here breaks SPC parsing.
                var buf = new ArrayBuffer(s.length * 2);
                var arr = new Uint16Array(buf);
                for (var i = 0; i < s.length; i++) arr[i] = s.charCodeAt(i);
                return new Uint8Array(buf);
            };
            var concatInitData = function(certificate, contentIdBytes, initData) {
                // Apple-spec SPC layout: initData (no length) || u32 LE id-bytes || id (UTF-16)
                // || u32 LE cert-bytes || cert.
                var size = initData.byteLength + 4 + contentIdBytes.byteLength + 4 + certificate.byteLength;
                var buffer = new ArrayBuffer(size);
                var view = new DataView(buffer);
                var offset = 0;
                new Uint8Array(buffer, offset, initData.byteLength).set(initData); offset += initData.byteLength;
                view.setUint32(offset, contentIdBytes.byteLength, true); offset += 4;
                new Uint8Array(buffer, offset, contentIdBytes.byteLength).set(contentIdBytes); offset += contentIdBytes.byteLength;
                view.setUint32(offset, certificate.byteLength, true); offset += 4;
                new Uint8Array(buffer, offset, certificate.byteLength).set(certificate);
                return new Uint8Array(buffer);
            };
            var sendLicense = function(spc) {
                var headers = licenseHeadersJson ? JSON.parse(licenseHeadersJson) : {};
                if (!headers['Content-Type']) headers['Content-Type'] = 'application/octet-stream';
                return fetch(licenseUrl, {
                    method: 'POST',
                    headers: headers,
                    body: spc
                }).then(function(r){
                    if (!r.ok) throw new Error('FairPlay license fetch failed: ' + r.status);
                    return r.arrayBuffer();
                }).then(function(buf){ return new Uint8Array(buf); });
            };
            video.addEventListener('webkitneedkey', function(event){
                fetchCert().then(function(certificate){
                    var initData = event.initData;
                    var contentIdStr = extractContentId(initData);
                    var contentIdBytes = stringToUtf16Array(contentIdStr);
                    var spcInitData = concatInitData(certificate, contentIdBytes, initData);
                    var keys = video.webkitKeys;
                    if (!keys) {
                        if (typeof WebKitMediaKeys === 'undefined') {
                            onError('FairPlay (WebKitMediaKeys) is not available in this browser');
                            return;
                        }
                        keys = new WebKitMediaKeys('com.apple.fps.1_0');
                        video.webkitSetMediaKeys(keys);
                    }
                    var session = keys.createSession('video/mp4', spcInitData);
                    session.addEventListener('webkitkeymessage', function(ev){
                        sendLicense(ev.message).then(function(ckc){
                            session.update(ckc);
                        }).catch(function(err){
                            onError(String((err && err.message) || err));
                        });
                    });
                    session.addEventListener('webkitkeyerror', function(){
                        onError('FairPlay key session error');
                    });
                }).catch(function(err){
                    onError(String((err && err.message) || err));
                });
            }, false);
        })()""",
    )
}

internal fun Map<String, String>.toJsonHeaders(): String =
    if (isEmpty()) {
        ""
    } else {
        entries.joinToString(",", "{", "}") { (k, v) ->
            "\"${k.escapeJsonString()}\":\"${v.escapeJsonString()}\""
        }
    }

private fun String.escapeJsonString(): String =
    buildString(length + 2) {
        for (c in this@escapeJsonString) {
            when (c) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else ->
                    if (c.code < 0x20) {
                        append("\\u")
                        append(c.code.toString(16).padStart(4, '0'))
                    } else {
                        append(c)
                    }
            }
        }
    }
