// Network testing dashboard: WebSocket RTT histogram, throughput, live video stats, sample log.
import { t, applyI18n } from './i18n.js';
import { Connection, store, requireToken, deviceKind, api, toast } from './api.js';
import { RtcReceiver } from './rtc.js';

const $ = (id) => document.getElementById(id);
if (!requireToken()) throw new Error('not paired');
applyI18n();

const conn = new Connection({ pingMs: 100, hello: () => ({ t: 'hello', token: store.token, role: 'viewer', name: deviceKind() + ' (net test)' }) });
const rtc = new RtcReceiver({ conn, video: $('video'), lowLatency: true });
let S = null, profile = 'balanced', videoOn = false;
const samples = store.get('netSamples', []);

conn.addEventListener('welcome', (e) => { S = e.detail.state; });
conn.addEventListener('message', (e) => { if (e.detail.t === 'state') { S = e.detail.state; renderWifi(); } });
conn.addEventListener('rtt', draw);
conn.connect();

function stats() {
  const a = conn.rttSamples.slice(-300).slice().sort((x, y) => x - y);
  if (!a.length) return null;
  const avg = a.reduce((s, v) => s + v, 0) / a.length;
  return { min: a[0], avg, p95: a[Math.min(a.length - 1, Math.floor(a.length * 0.95))], max: a[a.length - 1], lost: conn.lostPings };
}

function draw() {
  const c = $('rttGraph'), dpr = window.devicePixelRatio || 1;
  c.width = c.clientWidth * dpr; c.height = c.clientHeight * dpr;
  const ctx = c.getContext('2d');
  const data = conn.rttSamples.slice(-300);
  const max = Math.max(50, ...data);
  ctx.strokeStyle = 'rgba(255,255,255,.08)';
  for (const v of [20, 50, 100, 150]) if (v < max) { const y = c.height - v / max * c.height; ctx.beginPath(); ctx.moveTo(0, y); ctx.lineTo(c.width, y); ctx.stroke(); }
  ctx.strokeStyle = '#33b5ff'; ctx.lineWidth = 1.5 * dpr; ctx.beginPath();
  data.forEach((v, i) => { const x = i / 299 * c.width, y = c.height - v / max * c.height; i ? ctx.lineTo(x, y) : ctx.moveTo(x, y); });
  ctx.stroke();
  const s = stats(); if (!s) return;
  $('rMin').textContent = s.min.toFixed(0) + ' ms'; $('rAvg').textContent = s.avg.toFixed(0) + ' ms'; $('rP95').textContent = s.p95.toFixed(0) + ' ms'; $('rLost').textContent = s.lost;
  verdict();
}

function verdict() {
  const s = stats(); if (!s) return;
  const v = rtc.stats || {};
  const bad = s.p95 > 150 || (videoOn && (v.lossPct > 5 || v.fps < 15));
  const ok = s.p95 > 50 || (videoOn && (v.lossPct > 1 || v.fps < 25));
  $('verdict').textContent = bad ? t('net.bad') : ok ? t('net.ok') : t('net.good');
  $('verdict').style.color = bad ? 'var(--bad)' : ok ? 'var(--warn)' : 'var(--ok)';
}

function renderWifi() {
  if (!S) return;
  const n = S.network;
  $('phoneWifi').textContent = 'Samsung Wi-Fi: ' + [n.ip, n.rssiDbm != null ? n.rssiDbm + ' dBm' : null, n.linkMbps ? n.linkMbps + ' Mbit/s link' : null, n.frequencyMhz ? (n.frequencyMhz > 4900 ? '5 GHz' : '2.4 GHz') + ' (' + n.frequencyMhz + ' MHz)' : null, n.hotspotHint].filter(Boolean).join(' · ');
}

$('btnThroughput').addEventListener('click', async () => {
  $('tDown').textContent = '…'; $('tUp').textContent = '…';
  try {
    const t0 = performance.now();
    const r = await api('/api/net/download?bytes=8000000');
    if (!r.ok) throw new Error('HTTP ' + r.status);
    const buf = await r.arrayBuffer();
    const down = buf.byteLength * 8 / ((performance.now() - t0) / 1000) / 1e6;
    $('tDown').textContent = down.toFixed(1) + ' Mbit/s';
    const payload = new Uint8Array(3000000); crypto.getRandomValues(payload.subarray(0, 65536));
    const t1 = performance.now();
    const ur = await api('/api/net/upload', { method: 'POST', body: payload });
    if (!ur.ok) throw new Error('HTTP ' + ur.status);
    const up = payload.byteLength * 8 / ((performance.now() - t1) / 1000) / 1e6;
    $('tUp').textContent = up.toFixed(1) + ' Mbit/s';
    store.set('lastThroughput', { down, up });
  } catch (e) { toast(String(e), 'err'); }
});

document.querySelectorAll('#profileSeg button').forEach(b => {
  b.classList.toggle('on', b.dataset.p === profile);
  b.addEventListener('click', () => { profile = b.dataset.p; document.querySelectorAll('#profileSeg button').forEach(x => x.classList.toggle('on', x === b)); if (videoOn) rtc.setProfile(profile); });
});
$('btnVideo').addEventListener('click', () => {
  videoOn = !videoOn;
  if (videoOn) rtc.start(profile); else rtc.stop();
  $('btnVideo').textContent = t(videoOn ? 'net.stopVideo' : 'net.startVideo');
});
rtc.addEventListener('stats', (e) => {
  const v = e.detail;
  $('vFps').textContent = v.fps ? v.fps.toFixed(0) : '–';
  $('vKbps').textContent = v.kbps != null ? (v.kbps / 1000).toFixed(2) : '–';
  $('vLoss').textContent = v.lossPct != null ? v.lossPct.toFixed(1) + '%' : '–';
  $('vLat').textContent = v.estLatencyMs ? '≈ ' + v.estLatencyMs + ' ms' : '–';
  $('vJb').textContent = v.jitterBufferMs != null ? v.jitterBufferMs.toFixed(0) + ' ms' : '–';
  $('vFrz').textContent = v.freezes ?? '–';
});

function renderSamples() {
  const tb = $('samples'); tb.innerHTML = '';
  for (const s of samples.slice().reverse()) {
    const tr = document.createElement('tr');
    for (const v of [new Date(s.ts).toLocaleTimeString(), s.label, s.rttAvg + ' / ' + s.rttP95 + ' ms', s.rttLost, s.fps ?? '–', s.mbps ?? '–', s.vloss ?? '–', s.lat ?? '–', s.rssi ?? '–']) {
      const td = document.createElement('td'); td.textContent = v; tr.append(td);
    }
    tb.append(tr);
  }
}
$('btnSample').addEventListener('click', () => {
  const s = stats(); const v = rtc.stats || {};
  samples.push({ ts: Date.now(), label: $('posLabel').value || '?', rttAvg: s ? Math.round(s.avg) : null, rttP95: s ? Math.round(s.p95) : null, rttLost: s ? s.lost : null,
    fps: videoOn && v.fps ? Math.round(v.fps) : null, mbps: videoOn && v.kbps ? +(v.kbps / 1000).toFixed(2) : null, vloss: videoOn && v.lossPct != null ? +v.lossPct.toFixed(1) : null,
    lat: videoOn ? v.estLatencyMs : null, rssi: S ? S.network.rssiDbm : null, profile: videoOn ? profile : null, throughput: store.get('lastThroughput', null) });
  store.set('netSamples', samples); renderSamples();
});
$('btnExport').addEventListener('click', async () => {
  const txt = JSON.stringify({ device: deviceKind(), samples }, null, 2);
  try { await navigator.clipboard.writeText(txt); toast(t('common.copied')); }
  catch { const w = window.open('', '_blank'); if (w) { w.document.body.style.whiteSpace = 'pre'; w.document.body.textContent = txt; } }
});
renderSamples();
