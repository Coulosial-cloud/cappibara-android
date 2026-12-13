package com.msb.browser.web

import com.msb.browser.model.FingerprintProfile
import org.json.JSONObject

object FingerprintInjector {

    fun buildScript(profile: FingerprintProfile?): String {
        if (profile == null) return ""
        val ua = JSONObject.quote(profile.userAgent)
        val appVer = JSONObject.quote(profile.userAgent.removePrefix("Mozilla/"))
        val vendor = JSONObject.quote(profile.webglVendor.ifBlank { "Google Inc. (ARM)" })
        val renderer = JSONObject.quote(profile.webglRenderer.ifBlank { "ANGLE (ARM, Mali-G78, OpenGL ES 3.2)" })
        val webrtcMode = JSONObject.quote(profile.webrtc)
        val tzMode = JSONObject.quote(profile.timezone)
        val lat = JSONObject.quote(profile.latitude)
        val lon = JSONObject.quote(profile.longitude)

        return """
            (function() {
              if (window.__msbAntiDetectLoaded) return;
              window.__msbAntiDetectLoaded = true;

              const targetUA = $ua;
              if (targetUA) {
                try {
                  Object.defineProperty(navigator, 'userAgent', { get: () => targetUA, configurable: true });
                  Object.defineProperty(navigator, 'appVersion', { get: () => $appVer, configurable: true });
                } catch (e) {}
              }

              if (${profile.canvasNoise}) {
                try {
                  const origGetImageData = CanvasRenderingContext2D.prototype.getImageData;
                  CanvasRenderingContext2D.prototype.getImageData = function() {
                    const imgData = origGetImageData.apply(this, arguments);
                    for (let i = 0; i < imgData.data.length; i += 4) {
                      imgData.data[i] = (imgData.data[i] + 1) % 256;
                      imgData.data[i + 1] = (imgData.data[i + 1] + 255) % 256;
                    }
                    return imgData;
                  };
                  const origToDataURL = HTMLCanvasElement.prototype.toDataURL;
                  HTMLCanvasElement.prototype.toDataURL = function() {
                    const ctx = this.getContext('2d');
                    if (ctx) {
                      const imgData = ctx.getImageData(0, 0, 1, 1);
                      ctx.putImageData(imgData, 0, 0);
                    }
                    return origToDataURL.apply(this, arguments);
                  };
                } catch (e) {}
              }

              if (${profile.webglNoise} || ${profile.webglVendor.isNotBlank() || profile.webglRenderer.isNotBlank()}) {
                try {
                  const v = $vendor;
                  const r = $renderer;
                  const origGetParam = WebGLRenderingContext.prototype.getParameter;
                  WebGLRenderingContext.prototype.getParameter = function(p) {
                    if (p === 0x9245) return v;
                    if (p === 0x9246) return r;
                    return origGetParam.apply(this, arguments);
                  };
                  if (window.WebGL2RenderingContext) {
                    const origGetParam2 = WebGL2RenderingContext.prototype.getParameter;
                    WebGL2RenderingContext.prototype.getParameter = function(p) {
                      if (p === 0x9245) return v;
                      if (p === 0x9246) return r;
                      return origGetParam2.apply(this, arguments);
                    };
                  }
                } catch (e) {}
              }

              if ($webrtcMode === "disable") {
                try {
                  window.RTCPeerConnection = undefined;
                  window.webkitRTCPeerConnection = undefined;
                } catch (e) {}
              }

              let activeTz = ($tzMode && $tzMode !== "auto") ? $tzMode : null;
              let activeLat = parseFloat($lat) || null;
              let activeLon = parseFloat($lon) || null;

              if ($tzMode === "auto") {
                fetch('https://ipwho.is/')
                  .then(res => res.json())
                  .then(d => {
                    if (d && d.success) {
                      if (d.timezone && d.timezone.id) activeTz = d.timezone.id;
                      if (d.latitude) activeLat = d.latitude;
                      if (d.longitude) activeLon = d.longitude;
                    }
                  }).catch(() => {});
              }

              try {
                const origResolved = Intl.DateTimeFormat.prototype.resolvedOptions;
                Intl.DateTimeFormat.prototype.resolvedOptions = function() {
                  const opts = origResolved.apply(this, arguments);
                  if (activeTz) {
                    Object.defineProperty(opts, 'timeZone', { get: () => activeTz, configurable: true });
                  }
                  return opts;
                };
              } catch (e) {}

              if (navigator.geolocation) {
                const origGeo = navigator.geolocation.getCurrentPosition.bind(navigator.geolocation);
                navigator.geolocation.getCurrentPosition = function(success, error, opts) {
                  if (activeLat && activeLon) {
                    success({
                      coords: { latitude: activeLat, longitude: activeLon, accuracy: 25 },
                      timestamp: Date.now()
                    });
                  } else {
                    origGeo(success, error, opts);
                  }
                };
              }
            })();
        """.trimIndent()
    }
}
