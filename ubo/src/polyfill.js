// Minimal globals QuickJS lacks. Must be imported first.
import punycode from './lib/punycode.js';
function utf8Encode(str) {
    const out = [];
    for (let i = 0; i < str.length; i++) {
        let c = str.charCodeAt(i);
        if (c >= 0xD800 && c <= 0xDBFF && i + 1 < str.length) {
            const d = str.charCodeAt(i + 1);
            if (d >= 0xDC00 && d <= 0xDFFF) { c = 0x10000 + ((c - 0xD800) << 10) + (d - 0xDC00); i++; }
        }
        if (c < 0x80) out.push(c);
        else if (c < 0x800) out.push(0xC0 | (c >> 6), 0x80 | (c & 63));
        else if (c < 0x10000) out.push(0xE0 | (c >> 12), 0x80 | ((c >> 6) & 63), 0x80 | (c & 63));
        else out.push(0xF0 | (c >> 18), 0x80 | ((c >> 12) & 63), 0x80 | ((c >> 6) & 63), 0x80 | (c & 63));
    }
    return new Uint8Array(out);
}
function utf8Decode(buf) {
    const b = buf instanceof Uint8Array ? buf : new Uint8Array(buf.buffer || buf, buf.byteOffset || 0, buf.byteLength);
    let s = '';
    for (let i = 0; i < b.length; ) {
        const c = b[i++];
        let cp;
        if (c < 0x80) cp = c;
        else if (c >= 0xF0) cp = ((c & 7) << 18) | ((b[i++] & 63) << 12) | ((b[i++] & 63) << 6) | (b[i++] & 63);
        else if (c >= 0xE0) cp = ((c & 15) << 12) | ((b[i++] & 63) << 6) | (b[i++] & 63);
        else cp = ((c & 31) << 6) | (b[i++] & 63);
        if (cp >= 0x10000) { cp -= 0x10000; s += String.fromCharCode(0xD800 + (cp >> 10), 0xDC00 + (cp & 1023)); }
        else s += String.fromCharCode(cp);
    }
    return s;
}
if (typeof globalThis.TextEncoder === 'undefined') {
    globalThis.TextEncoder = class TextEncoder {
        encode(s = '') { return utf8Encode(String(s)); }
        encodeInto(s, dst) { const a = utf8Encode(s); const n = Math.min(a.length, dst.length); dst.set(a.subarray(0, n)); return { read: s.length, written: n }; }
    };
}
if (typeof globalThis.TextDecoder === 'undefined') {
    globalThis.TextDecoder = class TextDecoder { decode(b) { return b === undefined ? '' : utf8Decode(b); } };
}
if (typeof globalThis.console === 'undefined') {
    globalThis.console = { log() {}, info() {}, warn() {}, error() {}, debug() {} };
}
// uBO's queueTask() falls back to setTimeout; the engine is driven synchronously so a no-op scheduler is enough.
if (typeof globalThis.setTimeout === 'undefined') {
    globalThis.setTimeout = () => 0;
    globalThis.clearTimeout = () => {};
}
if (typeof globalThis.structuredClone === 'undefined') {
    // Enough for uBO: primitives, arrays, plain objects, Map and Set (including nested ones)
    const clone = v => {
        if (v === null || typeof v !== 'object') { return v; }
        if (Array.isArray(v)) { return v.map(clone); }
        if (v instanceof Map) { return new Map(Array.from(v, ([ k, x ]) => [ clone(k), clone(x) ])); }
        if (v instanceof Set) { return new Set(Array.from(v, clone)); }
        const out = {};
        for (const k of Object.keys(v)) { out[k] = clone(v[k]); }
        return out;
    };
    globalThis.structuredClone = clone;
}

// Just enough of URL for uBO's parser (hostname punycoding) and URL-skipping.
if (typeof globalThis.URL === 'undefined') {
    const re = /^([a-z][a-z0-9+.-]*):\/\/(?:([^@/?#]*)@)?(\[[0-9a-f:.]+\]|[^:/?#]*)(?::(\d*))?([^?#]*)(\?[^#]*)?(#.*)?$/i;
    globalThis.URL = class URL {
        constructor(url) {
            const m = re.exec(String(url));
            if (m === null) { throw new TypeError('Invalid URL'); }
            this.protocol = m[1].toLowerCase() + ':';
            this.username = m[2] || '';
            this._host = this._ascii(m[3]);
            this.port = m[4] || '';
            this.pathname = m[5] || '/';
            this.search = m[6] && m[6] !== '?' ? m[6] : '';
            this.hash = m[7] && m[7] !== '#' ? m[7] : '';
        }
        _ascii(h) { try { return punycode.toASCII(h.toLowerCase()); } catch { return h.toLowerCase(); } }
        get hostname() { return this._host; }
        set hostname(v) { this._host = this._ascii(String(v)); }
        get host() { return this._host + (this.port ? ':' + this.port : ''); }
        get origin() { return this.protocol + '//' + this.host; }
        get href() {
            return this.protocol + '//' + (this.username ? this.username + '@' : '') + this.host + this.pathname + this.search + this.hash;
        }
        set href(v) { const u = new URL(v); Object.assign(this, u); }
        toString() { return this.href; }
    };
}

// uBO's background-page code expects a few vAPI members; the engines are only driven synchronously here.
if (typeof globalThis.vAPI === 'undefined') {
    const timer = { on() {}, off() {}, onidle() {}, offon() {}, ongoing() { return false; } };
    globalThis.vAPI = {
        defer: { create() { return timer; } },
        tabs: { insertCSS() {} },
        webextFlavor: { soup: new Set(), env: [] },
    };
}
