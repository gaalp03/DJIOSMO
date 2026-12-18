// Read-only monitor: any number of viewers, never controls the camera.
import { t, applyI18n } from './i18n.js';
import { Connection, store, requireToken, deviceKind, fmtDuration } from './api.js';
import { RtcReceiver } from './rtc.js';
import { Overlays } from './overlays.js';

const $ = (id) => document.getElementById(id);
if (!requireToken()) throw new Error('not paired');
applyI18n();
const video = $('video');
const conn = new Connection({ pingMs: 1000, hello: () => ({ t: 'hello', token: store.token, role: 'viewer', name: deviceKind() + ' (monitor)' }) });
const rtc = new RtcReceiver({ conn, video, lowLatency: true });
const overlays = new Overlays(video, $('overlay'), null);
let grid = store.get('monitorGrid', false); overlays.set('grid', grid); $('btnGrid').classList.toggle('on', grid);
let S = null;

conn.addEventListener('state', (e) => {
  $('offline').classList.toggle('on', e.detail === 'closed' || e.detail === 'denied');
  if (e.detail === 'denied') { $('offlineText').textContent = t('conn.denied'); setTimeout(() => { store.token = null; location.replace('/?next=/monitor'); }, 2500); }
  $('connDot').className = 'dot ' + (e.detail === 'open' ? 'ok' : 'bad');
});
conn.addEventListener('welcome', (e) => { S = e.detail.state; render(); rtc.start(store.get('profile', null)); });
conn.addEventListener('state', () => {});
conn.addEventListener('message', (e) => {
  const m = e.detail;
  if (m.t === 'state') { S = m.state; render(); }
  if (m.t === 'telemetry' && S && S.recording.recording) $('recTime').textContent = fmtDuration(m.d.recordingMs);
});
conn.connect();

function render() {
  if (!S) return;
  $('recPill').classList.toggle('on', S.recording.recording);
  $('sBatt').textContent = S.device.batteryPct != null ? S.device.batteryPct + '%' : '–';
}
rtc.addEventListener('stats', (e) => {
  const st = e.detail;
  $('sFps').textContent = st.fps ? Math.round(st.fps) : '–';
  $('sLat').textContent = st.estLatencyMs ? '≈' + st.estLatencyMs : '–';
  $('sKbps').textContent = st.kbps != null ? (st.kbps / 1000).toFixed(1) : '–';
  $('sBars').className = 'bars q' + (st.quality === 'good' ? 4 : st.quality === 'fair' ? 2 : st.quality === 'poor' ? 1 : 0);
});
rtc.addEventListener('state', (e) => { $('nosignalSub').textContent = e.detail === 'connected' ? '' : t('video.connecting'); });
video.addEventListener('loadeddata', () => $('nosignal').classList.add('hidden'));
video.addEventListener('emptied', () => $('nosignal').classList.remove('hidden'));

$('btnGrid').addEventListener('click', () => { grid = !grid; store.set('monitorGrid', grid); overlays.set('grid', grid); $('btnGrid').classList.toggle('on', grid); });
$('btnAudio').addEventListener('click', () => {
  video.muted = !video.muted; if (!video.muted) video.play().catch(() => {});
  $('btnAudio').classList.toggle('on', !video.muted);
  $('btnAudio').querySelector('use').setAttribute('href', '/static/img/icons.svg#' + (video.muted ? 'mute' : 'speaker'));
});
$('btnFs').addEventListener('click', () => {
  const d = document, e = d.documentElement;
  if (d.fullscreenElement || d.webkitFullscreenElement) (d.exitFullscreen || d.webkitExitFullscreen).call(d);
  else (e.requestFullscreen || e.webkitRequestFullscreen || (() => video.webkitEnterFullscreen && video.webkitEnterFullscreen())).call(e);
});
$('btnHide').addEventListener('click', () => document.body.classList.add('clean'));
$('showUi').addEventListener('click', () => document.body.classList.remove('clean'));
