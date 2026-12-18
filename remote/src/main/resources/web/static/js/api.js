// Session token storage, WebSocket connection with auto-reconnect, command promises, RTT/clock sync.
const TOKEN_KEY = 'lumaia.token';

export const store = {
  get token() { return localStorage.getItem(TOKEN_KEY); },
  set token(v) { if (v) localStorage.setItem(TOKEN_KEY, v); else localStorage.removeItem(TOKEN_KEY); },
  get(k, d) { try { const v = localStorage.getItem('lumaia.' + k); return v === null ? d : JSON.parse(v); } catch { return d; } },
  set(k, v) { localStorage.setItem('lumaia.' + k, JSON.stringify(v)); }
};

export function deviceKind() {
  const ua = navigator.userAgent;
  if (/iPad/.test(ua) || (/Macintosh/.test(ua) && navigator.maxTouchPoints > 1)) return 'iPad';
  if (/iPhone/.test(ua)) return 'iPhone';
  if (/Android/.test(ua)) return 'Android';
  if (/Windows/.test(ua)) return 'Windows';
  if (/Macintosh/.test(ua)) return 'Mac';
  return 'Böngésző';
}

export async function api(path, opts = {}) {
  const headers = Object.assign({}, opts.headers || {});
  if (store.token) headers['Authorization'] = 'Bearer ' + store.token;
  const r = await fetch(path, Object.assign({}, opts, { headers, cache: 'no-store' }));
  return r;
}

/** Redirects to the pairing page when this browser has no token. */
export function requireToken() {
  if (!store.token) { location.replace('/?next=' + encodeURIComponent(location.pathname)); return false; }
  return true;
}

export class Connection extends EventTarget {
  /** @param {{hello: () => object, pingMs?: number}} opts */
  constructor(opts) {
    super();
    this.opts = Object.assign({ pingMs: 1000 }, opts);
    this.ws = null;
    this.state = 'idle';
    this.seq = 1;
    this.pending = new Map();
    this.backoff = 500;
    this.rtt = null; this.rttMin = null; this.jitter = 0; this.clockOffset = 0;
    this.rttSamples = [];
    this.lostPings = 0;
    this.welcome = null;
    this._timer = null;
    this._pingTimer = null;
    this._lastPingIds = new Map();
  }

  connect() {
    clearTimeout(this._timer);
    const proto = location.protocol === 'https:' ? 'wss' : 'ws';
    const ws = new WebSocket(proto + '://' + location.host + '/ws');
    this.ws = ws;
    this._set('connecting');
    ws.onopen = () => { ws.send(JSON.stringify(this.opts.hello())); };
    ws.onmessage = (ev) => {
      let m; try { m = JSON.parse(ev.data); } catch { return; }
      if (m.t === 'welcome') { this.welcome = m; this.backoff = 500; this._set('open'); this._startPing(); }
      else if (m.t === 'denied') { this._set('denied'); this.denied = m.reason; }
      else if (m.t === 'pong') this._onPong(m);
      else if (m.t === 'ack') { const p = this.pending.get(m.id); if (p) { this.pending.delete(m.id); clearTimeout(p.timer); p.resolve(m); } }
      this.dispatchEvent(new CustomEvent('message', { detail: m }));
      this.dispatchEvent(new CustomEvent(m.t, { detail: m }));
    };
    ws.onclose = () => {
      clearInterval(this._pingTimer);
      for (const [, p] of this.pending) { clearTimeout(p.timer); p.resolve({ ok: false, error: 'offline' }); }
      this.pending.clear();
      if (this.ws !== ws) return;
      if (this.state === 'denied') return;
      this._set('closed');
      this._timer = setTimeout(() => this.connect(), this.backoff);
      this.backoff = Math.min(this.backoff * 2, 4000);
    };
    ws.onerror = () => {};
  }

  close() { const ws = this.ws; this.ws = null; clearInterval(this._pingTimer); clearTimeout(this._timer); if (ws) ws.close(); this._set('idle'); }

  get open() { return this.ws && this.ws.readyState === 1 && this.state === 'open'; }

  send(obj) { if (this.ws && this.ws.readyState === 1) { this.ws.send(JSON.stringify(obj)); return true; } return false; }

  /** Sends a command and resolves with the ack ({ok, error, data}). */
  cmd(name, args = {}, timeoutMs = 5000) {
    return new Promise(resolve => {
      if (!this.open) { resolve({ ok: false, error: 'offline' }); return; }
      const id = this.seq++;
      const timer = setTimeout(() => { this.pending.delete(id); resolve({ ok: false, error: 'timeout' }); }, timeoutMs);
      this.pending.set(id, { resolve, timer });
      this.send({ t: 'cmd', id, name, args });
    });
  }

  _set(s) { this.state = s; this.dispatchEvent(new CustomEvent('state', { detail: s })); }

  _startPing() {
    clearInterval(this._pingTimer);
    this._pingTimer = setInterval(() => {
      const id = this.seq++;
      const ts = performance.now();
      this._lastPingIds.set(id, ts);
      if (this._lastPingIds.size > 20) { const first = this._lastPingIds.keys().next().value; this._lastPingIds.delete(first); this.lostPings++; }
      this.send({ t: 'ping', id, ts: Date.now() });
    }, this.opts.pingMs);
  }

  _onPong(m) {
    const sent = this._lastPingIds.get(m.id);
    if (sent === undefined) return;
    this._lastPingIds.delete(m.id);
    const rtt = performance.now() - sent;
    if (this.rtt !== null) this.jitter = this.jitter * 0.85 + Math.abs(rtt - this.rtt) * 0.15;
    this.rtt = this.rtt === null ? rtt : this.rtt * 0.7 + rtt * 0.3;
    this.rttMin = this.rttMin === null ? rtt : Math.min(this.rttMin, rtt);
    this.rttSamples.push(rtt); if (this.rttSamples.length > 600) this.rttSamples.shift();
    if (typeof m.ts === 'number' && typeof m.srv === 'number') this.clockOffset = m.srv - (m.ts + rtt / 2);
    this.dispatchEvent(new CustomEvent('rtt', { detail: rtt }));
  }
}

export function fmtDuration(ms) {
  const s = Math.max(0, Math.floor(ms / 1000));
  const h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), sec = s % 60;
  return (h ? String(h).padStart(2, '0') + ':' : '') + String(m).padStart(2, '0') + ':' + String(sec).padStart(2, '0');
}

export function fmtBytes(b) {
  if (b == null) return '–';
  const gb = b / 1073741824;
  return gb >= 1 ? gb.toFixed(1) + ' GB' : (b / 1048576).toFixed(0) + ' MB';
}

export function el(tag, attrs = {}, ...children) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs || {})) {
    if (v === undefined || v === null || v === false) continue;
    if (k === 'class') e.className = v;
    else if (k === 'text') e.textContent = v;
    else if (k.startsWith('on') && typeof v === 'function') e.addEventListener(k.slice(2), v);
    else if (k === 'style' && typeof v === 'object') Object.assign(e.style, v);
    else e.setAttribute(k, v === true ? '' : v);
  }
  for (const c of children.flat()) if (c !== null && c !== undefined && c !== false) e.append(c instanceof Node ? c : document.createTextNode(String(c)));
  return e;
}

export function icon(name, cls = '') {
  const ns = 'http://www.w3.org/2000/svg';
  const s = document.createElementNS(ns, 'svg');
  s.setAttribute('class', 'i ' + cls);
  s.setAttribute('aria-hidden', 'true');
  const u = document.createElementNS(ns, 'use');
  u.setAttribute('href', '/static/img/icons.svg#' + name);
  s.append(u);
  return s;
}

export function toast(text, level = '') {
  let box = document.getElementById('toasts');
  if (!box) { box = el('div', { id: 'toasts' }); document.body.append(box); }
  const n = el('div', { class: 'toast ' + level, text });
  box.append(n);
  setTimeout(() => { n.style.transition = 'opacity .3s'; n.style.opacity = '0'; setTimeout(() => n.remove(), 320); }, level === 'err' ? 4200 : 2600);
}

export function confirmModal(text, okText, cancelText) {
  return new Promise(resolve => {
    const back = el('div', { class: 'modal-back' });
    const done = v => { back.remove(); resolve(v); };
    back.append(el('div', { class: 'modal' },
      el('p', { text }),
      el('div', { class: 'actions' },
        el('button', { class: 'btn', text: cancelText, onclick: () => done(false) }),
        el('button', { class: 'btn primary', text: okText, onclick: () => done(true) }))));
    document.body.append(back);
  });
}
