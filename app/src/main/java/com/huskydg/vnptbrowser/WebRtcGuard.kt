package com.huskydg.vnptbrowser

/**
 * WebRTC sends UDP straight from the phone (STUN / ICE), outside the WebView proxy, so it leaks the real local and public IPs.
 * Workers can't relay UDP, so a real STUN server behind the Worker is impossible. This script, injected at document start,
 * keeps WebRTC from touching the network and shows pages what a proxied browser would show:
 *  - no STUN/TURN servers + relay-only policy: the browser gathers nothing and sends no UDP;
 *  - a fake host candidate with a random mDNS name (<uuid>.local), like Chrome does to hide local IPs;
 *  - a fake srflx candidate carrying the exit IP (the IP websites see through the Worker), when it is known.
 * Side effect: real WebRTC connections (calls, P2P) can't be established while the guard is on.
 */
object WebRtcGuard {
    private const val JS = """
(function () {
  var Native = window.RTCPeerConnection || window.webkitRTCPeerConnection;
  if (!Native) return;
  var EXIT = "__EXIT__";
  function rnd(n) { return Math.floor(Math.random() * n); }
  function uuid() {
    if (window.crypto && crypto.randomUUID) return crypto.randomUUID();
    return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, function (c) {
      var r = rnd(16); return (c === 'x' ? r : (r & 3) | 8).toString(16);
    });
  }
  function cands() {
    var l = ['candidate:' + (1000000000 + rnd(900000000)) + ' 1 udp 2113937151 ' + uuid() + '.local ' + (30000 + rnd(30000)) + ' typ host generation 0 network-cost 999'];
    if (EXIT) {
      var v6 = EXIT.indexOf(':') >= 0;
      l.push('candidate:' + (1000000000 + rnd(900000000)) + ' 1 udp 1677729535 ' + EXIT + ' ' + (30000 + rnd(30000)) +
             ' typ srflx raddr ' + (v6 ? '::' : '0.0.0.0') + ' rport 0 generation 0 network-cost 999');
    }
    return l;
  }
  function patchSdp(sdp, list) {
    if (!sdp) return sdp;
    var lines = sdp.split('\r\n'), out = [], inMedia = false;
    function flush() { if (inMedia) list.forEach(function (c) { out.push('a=' + c); }); }
    for (var i = 0; i < lines.length; i++) {
      var ln = lines[i];
      if (ln.indexOf('m=') === 0) { flush(); inMedia = true; out.push(ln); continue; }
      if (ln.indexOf('c=IN IP4 ') === 0 && EXIT && EXIT.indexOf(':') < 0) ln = 'c=IN IP4 ' + EXIT;
      if (ln === '' && i === lines.length - 1) { flush(); inMedia = false; }
      out.push(ln);
    }
    return out.join('\r\n');
  }
  function Guarded() {
    var cfg = arguments[0], c = arguments[1];
    cfg = Object.assign({}, cfg || {});
    cfg.iceServers = [];
    cfg.iceTransportPolicy = 'relay';
    var pc = new Native(cfg, c);
    var list = cands(), injected = false;
    pc.addEventListener('icecandidate', function (e) {
      if (e.candidate !== null || injected) return;
      injected = true;
      var mid = null;
      try { var d = pc.localDescription; var m = d && d.sdp && d.sdp.match(/a=mid:(\S+)/); mid = m ? m[1] : '0'; } catch (x) { mid = '0'; }
      list.forEach(function (c) {
        try { pc.dispatchEvent(new RTCPeerConnectionIceEvent('icecandidate', { candidate: new RTCIceCandidate({ candidate: c, sdpMid: mid, sdpMLineIndex: 0 }) })); } catch (x) {}
      });
    }, true);
    ['localDescription', 'currentLocalDescription', 'pendingLocalDescription'].forEach(function (p) {
      var g = Object.getOwnPropertyDescriptor(Native.prototype, p);
      if (!g || !g.get) return;
      Object.defineProperty(pc, p, { configurable: true, get: function () {
        var d = g.get.call(pc);
        if (!d || !d.sdp || !injected) return d;
        return new RTCSessionDescription({ type: d.type, sdp: patchSdp(d.sdp, list) });
      } });
    });
    return pc;
  }
  Guarded.prototype = Native.prototype;
  Guarded.generateCertificate = Native.generateCertificate ? Native.generateCertificate.bind(Native) : undefined;
  try { Object.defineProperty(Guarded, 'name', { value: 'RTCPeerConnection' }); } catch (x) {}
  // Make the replacement look native: same toString() output, no marker globals or own properties
  try {
    var ts = Function.prototype.toString, shown = new WeakMap();
    var fakeTs = function toString() { return shown.has(this) ? shown.get(this) : ts.call(this); };
    shown.set(Guarded, ts.call(Native));
    shown.set(fakeTs, ts.call(ts));
    Object.defineProperty(Function.prototype, 'toString', { value: fakeTs, writable: true, configurable: true });
  } catch (x) {}
  window.RTCPeerConnection = Guarded;
  if (window.webkitRTCPeerConnection) window.webkitRTCPeerConnection = Guarded;
})();
"""

    /** @param exitIp the IP websites see through the Worker, or "" if not known yet */
    fun script(exitIp: String): String = JS.replace("__EXIT__", exitIp.filter { it.isLetterOrDigit() || it == '.' || it == ':' })
}
