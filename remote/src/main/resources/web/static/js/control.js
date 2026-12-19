// Lumaia Remote – controller (iPhone / iPad / laptop).
import { t, applyI18n, setLang, getLang } from './i18n.js';
import { Connection, store, requireToken, deviceKind, el, icon, toast, confirmModal, fmtDuration, fmtBytes } from './api.js';
import { RtcReceiver, bindNoSignal } from './rtc.js';
import { Joystick } from './joystick.js';
import { Overlays, contentRect } from './overlays.js';

const $ = (id) => document.getElementById(id);
if (!requireToken()) throw new Error('not paired');
applyI18n();

const video = $('video');
const prefs = Object.assign({ grid: false, safe: false, histogram: false, peaking: false, clean: false, tapMode: 'focus' }, store.get('prefs', {}));
const savePrefs = () => store.set('prefs', prefs);

let S = null;                 // latest SystemState from the phone
let session = { clients: [], controllerId: null, you: null };
let isController = false;
let lastTele = null;

const conn = new Connection({ pingMs: 500, hello: () => ({ t: 'hello', token: store.token, role: 'controller', name: deviceKind() }) });
const rtc = new RtcReceiver({ conn, video, lowLatency: true });
const overlays = new Overlays(video, $('overlay'), $('histo'));
['grid', 'safe', 'histogram', 'peaking'].forEach(k => overlays.set(k, prefs[k]));
$('histo').classList.toggle('hidden', !prefs.histogram);
document.body.classList.toggle('clean', !!prefs.clean);

// ------------------------------------------------------------------ layout (iPad / laptop dashboard)
const floating = ['gimbalChip', 'joyZone', 'rail', 'vu', 'histo'];
function updateLayout() {
  const dash = innerWidth >= 1000 && innerHeight >= 600;
  document.body.classList.toggle('dash', dash);
  const app = $('app');
  if (dash) {
    $('leftSlot').append($('gimbalChip'), $('joyZone'));
    $('rightSlot').append($('rail'), $('vu'), $('histo'));
    $('rightSlot').style.cssText = 'display:flex;flex-direction:column;align-items:center;gap:16px;width:100%';
    $('leftSlot').style.cssText = 'display:flex;flex-direction:column;gap:18px;align-items:center';
  } else {
    for (const id of floating) if ($(id).parentElement !== app) app.append($(id));
  }
}
addEventListener('resize', updateLayout);
updateLayout();

// ------------------------------------------------------------------ connection & state
conn.addEventListener('state', (e) => {
  const s = e.detail;
  $('offline').classList.toggle('on', s === 'closed' || s === 'denied');
  if (s === 'denied') {
    $('offlineText').textContent = t('conn.denied');
    setTimeout(() => { store.token = null; location.replace('/?next=/control'); }, 2500);
  } else $('offlineText').textContent = t('conn.offline');
  if (s === 'closed') { joystick.release(); }
  renderConn();
});
conn.addEventListener('welcome', (e) => {
  S = e.detail.state; isController = !!e.detail.isController;
  renderAll();
  rtc.start(store.get('profile', null));
});
conn.addEventListener('state', () => {});
conn.addEventListener('message', (e) => {
  const m = e.detail;
  switch (m.t) {
    case 'state': S = m.state; renderStatus(); if (curTab && tabStructKey() !== builtKey) renderTab(); else refreshTab(); break;
    case 'telemetry': onTelemetry(m.d); break;
    case 'session': {
      const was = isController;
      session = m; isController = !!m.isController;
      if (was !== isController && conn.welcome) toast(isController ? t('ctl.youGot') : t('ctl.lost'), isController ? '' : 'warn');
      renderConn(); refreshTab(); updateJoystickEnabled();
      break;
    }
    case 'control.requested': onControlRequested(m); break;
    case 'control.pending': toast(t('ctl.pending')); break;
    case 'control.denied': toast(t('ctl.denied'), 'warn'); break;
  }
});
conn.addEventListener('rtt', () => { $('sRtt').textContent = conn.rtt != null ? Math.round(conn.rtt) + ' ms' : '–'; });
conn.connect();

bindNoSignal(rtc, video, $('nosignal'), $('nosignalSub'), t);
rtc.addEventListener('stats', (e) => {
  const st = e.detail;
  $('sFps').textContent = st.fps ? Math.round(st.fps) : '–';
  $('sLat').textContent = st.estLatencyMs ? '≈' + st.estLatencyMs : '–';
  $('sKbps').textContent = st.kbps != null ? (st.kbps / 1000).toFixed(1) : '–';
  const q = st.quality === 'good' ? 4 : st.quality === 'fair' ? 2 : st.quality === 'poor' ? 1 : 0;
  $('sBars').className = 'bars q' + q;
  if (curTab === 'stream') refreshTab();
});
rtc.addEventListener('autoplay', () => { video.muted = true; video.play().catch(() => {}); });

function renderConn() {
  const dot = $('connDot'), txt = $('connText');
  if (conn.state !== 'open') { dot.className = 'dot bad'; txt.textContent = t(conn.state === 'connecting' ? 'conn.connecting' : 'conn.offline'); return; }
  dot.className = 'dot ' + (isController ? 'ok' : 'warn');
  txt.textContent = isController ? t('role.controller') : t('role.viewer') + ' · ' + t('role.request');
}
$('connPill').addEventListener('click', () => { if (conn.open && !isController) conn.send({ t: 'control.request' }); });

async function onControlRequested(m) {
  const ok = await confirmModal(t('ctl.requested', { name: m.from }), t('ctl.allow'), t('ctl.deny'));
  conn.send({ t: 'control.respond', requestId: m.requestId, accept: ok });
}

async function run(name, args = {}, okText = null) {
  const r = await conn.cmd(name, args);
  if (!r.ok) toast(t('err.' + (r.error || 'internal')), 'err');
  else if (okText) toast(okText);
  return r;
}

// ------------------------------------------------------------------ status rendering
function renderAll() { renderConn(); renderStatus(); renderPresets(); updateJoystickEnabled(); if ($('sheet').classList.contains('open')) renderTab(); }

/** Camera values in the top bar, formatted like the phone HUD (manual values in accent colour). */
function renderCamValues(c) {
  const h = c.recordHeight || 0, w = c.recordWidth || 0;
  const res = w >= 3840 || h >= 2160 ? '4K' : h >= 1080 ? '1080p' : h >= 720 ? '720p' : (h ? h + 'p' : '–');
  $('sRes').textContent = res + ' ' + (c.fps || '–') + 'p';
  const man = c.exposureMode === 'manual';
  const iso = man ? (c.manualIso || c.iso) : c.iso;
  const ns = man ? (c.manualExposureNs || c.exposureNs) : c.exposureNs;
  $('sIso').textContent = iso || '–'; $('sIso').classList.toggle('man', man);
  $('sShutter').textContent = fmtShutter(ns); $('sShutter').classList.toggle('man', man);
  const wb = c.wbMode === 'auto' || !c.wbMode ? 'AWB' : c.wbMode === 'manual' ? c.wbKelvin + 'K' : 'WB';
  $('sWb').textContent = wb; $('sWb').classList.toggle('man', wb !== 'AWB');
  const af = c.focusMode === 'manual' ? 'MF' : c.focusMode === 'locked' ? 'AF-L' : 'AF';
  $('sAf').textContent = af; $('sAf').classList.toggle('man', af !== 'AF');
}

function renderStatus() {
  if (!S) return;
  const d = S.device || {};
  $('sBatt').textContent = d.batteryPct != null ? d.batteryPct + '%' + (d.charging ? '⚡' : '') : '–';
  $('sBattWrap').classList.toggle('low', d.batteryPct != null && d.batteryPct <= 15 && !d.charging);
  $('sBattMin').textContent = d.charging ? (d.batteryMinutesToFull ? fmtRuntime(d.batteryMinutesToFull) : '') : fmtRuntime(d.batteryMinutesLeft);
  $('sBattWrap').title = t('status.phoneBattery') + (d.charging ? (d.batteryMinutesToFull ? ' · ' + t('status.toFull') + ' ' + fmtRuntime(d.batteryMinutesToFull) : ' · ' + t('status.charging'))
    : d.batteryMinutesLeft ? ' · ' + t('status.left') + ' ' + fmtRuntime(d.batteryMinutesLeft) + ' (' + t('status.est.' + (d.batteryEstimate || 'level')) + ')' : ' · ' + t('status.estPending'));
  const gb = S.gimbal || {};
  const gOn = gb.link === 'connected' && gb.battery != null;
  $('gBattWrap').classList.toggle('hidden', !gOn);
  // narrow portrait hides the top-bar item; the gimbal chip shows the same there
  $('gChipBatt').textContent = gOn ? gb.battery + '%' + (gb.charging ? '⚡' : '') : '';
  if (gOn) {
    $('gBatt').textContent = gb.battery + '%' + (gb.charging ? '⚡' : '');
    $('gBattMin').textContent = gb.charging ? '' : fmtRuntime(gb.batteryMinutesLeft);
    $('gBattWrap').classList.toggle('low', gb.battery <= 15 && !gb.charging);
    $('gBattWrap').title = t('status.gimbalBattery') + (gb.batteryMinutesLeft ? ' · ' + t('status.left') + ' ' + fmtRuntime(gb.batteryMinutesLeft) + ' (' + t('status.est.level') + ')' : gb.charging ? ' · ' + t('status.charging') : ' · ' + t('status.estPending'));
  }
  renderTrackingBadge();
  renderLensPills();
  $('sTemp').textContent = d.batteryTempC != null ? d.batteryTempC.toFixed(0) + '°' : '–';
  $('sTempWrap').style.color = d.thermalStatus >= 3 ? 'var(--bad)' : d.thermalStatus >= 2 ? 'var(--warn)' : '';
  $('sStore').textContent = d.recordMinutesLeft != null ? d.recordMinutesLeft + ' ' + t('status.min') : fmtBytes(d.storageFreeBytes);
  const rec = S.recording || {};
  $('recBtn').classList.toggle('on', !!rec.recording);
  $('recBtn').title = t(rec.recording ? 'rec.stop' : 'rec.start');
  $('recPill').classList.toggle('on', !!rec.recording);
  if (rec.recording) $('recTime').textContent = fmtDuration(rec.durationMs || 0);
  renderCamValues(S.camera || {});
  // zoom
  if (!zoomDragging) setZoomUi(S.camera.zoom);
  $('btnAfLock').classList.toggle('on', S.camera.focusMode === 'locked');
  renderGimbal();
  renderPresets();
}

/** "≈ 3 ó 10 p" / "≈ 45 p" (en: "≈ 3h 10m"); empty when there is no estimate. */
function fmtRuntime(min) {
  if (!min || min <= 0) return '';
  const h = Math.floor(min / 60), m = min % 60;
  return '≈' + (h ? h + t('rt.h') + ' ' + String(m).padStart(2, '0') + t('rt.m') : m + t('rt.m'));
}

function renderTrackingBadge() {
  const tr = S.tracking || {}, b = $('trkBadge');
  b.classList.toggle('hidden', !tr.enabled);
  if (!tr.enabled) return;
  const st = tr.error === 'thermal_pause' ? 'paused' : (tr.status || 'searching');
  b.className = st;
  $('trkText').textContent = t('track.title') + ' · ' + t('trk.' + st) + (tr.actuation === 'physical' ? ' · ' + t('trk.motors') : '');
}

/** Lens stops of the back camera (0.5 / 1× / 3) plus the front camera, like a phone camera app. */
function renderLensPills() {
  const box = $('lensPills'), c = S.camera || {};
  const lenses = c.lenses || [];
  if (!c.caps || !lenses.length) { box.classList.add('hidden'); return; }
  const cur = lenses.find(l => l.id === c.lensId);
  const onFront = !!cur && cur.facing === 'front';
  const backs = lenses.filter(l => l.facing === 'back'), front = lenses.find(l => l.facing === 'front');
  const stops = onFront ? [] : (c.caps.lensStops && c.caps.lensStops.length ? c.caps.lensStops : [1]);
  const extraBacks = onFront ? [] : backs.filter(l => l.id !== c.lensId);
  const recLock = !!(S.recording && S.recording.recording);
  if (stops.length <= 1 && !extraBacks.length && !(front && backs.length)) { box.classList.add('hidden'); return; }
  box.classList.remove('hidden');
  const key = [c.lensId, stops.join(','), extraBacks.map(l => l.id).join(','), front ? front.id : '', isController, recLock, getLang()].join('|');
  if (box.dataset.key !== key) {
    box.dataset.key = key; box.innerHTML = '';
    for (const z of stops) box.append(el('button', { 'data-stop': z, title: t('cam.lensStop', { z: fmtStop(z) }), disabled: !isController, onclick: () => { setZoomUi(z); conn.cmd('camera.zoom', { ratio: z }); } }, fmtStop(z)));
    for (const l of extraBacks) box.append(el('button', { title: t('cam.lensKind.' + l.kind), disabled: !isController || recLock, onclick: () => run('camera.lens', { id: l.id }) }, t('cam.lensShort.' + l.kind)));
    if (front && backs.length) {
      if (stops.length || extraBacks.length) box.append(el('span', { class: 'sep' }));
      const target = onFront ? (backs.find(l => l.kind === 'multi' || l.kind === 'wide') || backs[0]) : front;
      box.append(el('button', { class: onFront ? 'on' : '', title: t(onFront ? 'cam.toBack' : 'cam.toFront') + (recLock ? ' · ' + t('cam.lensRecLocked') : ''), disabled: !isController || recLock,
        onclick: () => run('camera.lens', { id: target.id }) }, t(onFront ? 'cam.back' : 'cam.front')));
    }
  }
  // highlight the lens in use; show the exact zoom on it when between stops (like phone camera apps)
  const z = (lastTele && lastTele.zoom) || c.zoom || 1;
  let active = null;
  for (const s2 of stops) if (z + 0.02 >= s2) active = s2;
  box.querySelectorAll('button[data-stop]').forEach(btn => {
    const s2 = +btn.dataset.stop, on = s2 === active;
    btn.classList.toggle('on', on);
    btn.textContent = on && Math.abs(z - s2) > 0.05 ? fmtStop(z) : fmtStop(s2);
  });
}
function fmtStop(z) { const r = Math.round(z * 10) / 10; return (Number.isInteger(r) ? r.toFixed(0) : r.toFixed(1).replace(/^0/, '')) + '×'; }

function renderGimbal() {
  const g = S.gimbal;
  const avail = g.driverId !== 'none' && g.link !== 'unavailable';
  $('gDot').className = 'dot ' + (g.link === 'connected' ? (g.armed ? 'ok' : 'warn') : g.link === 'fault' || g.fault ? 'bad' : '');
  // short on purpose (phones): the full driver name and the experimental badge are in Settings → Gimbal
  let txt = avail ? (g.deviceName || t('gimbal.short')) + ' · ' + t('gimbal.link.' + g.link) : t('gimbal.none');
  if (g.fault) txt += ' · ' + t('gimbal.fault.' + g.fault);
  if (g.message) txt += ' · ' + t('gimbal.msg.' + g.message);
  $('gText').textContent = txt;
  $('gText').title = txt;
  // the phone sits on the gimbal: the controller can start the search-and-connect (listen-only until armed)
  const conn = $('connBtn');
  conn.classList.toggle('hidden', !avail || !isController || !['disconnected', 'fault', 'scanning'].includes(g.link));
  conn.disabled = g.link === 'scanning';
  conn.textContent = g.link === 'scanning' ? t('gimbal.link.scanning') + '…' : t('gimbal.connect');
  const arm = $('armBtn');
  arm.classList.toggle('hidden', !avail || g.link !== 'connected');
  arm.classList.toggle('on', g.armed);
  arm.textContent = g.fault || g.estop ? t('gimbal.rearm') : g.armed ? t('gimbal.armed') : t('gimbal.arm');
  const es = $('estopBtn');
  es.classList.toggle('latched', !!g.estop);
  $('estopText').textContent = g.estop ? t('estop.latched') : t('estop');
  const sp = g.config.maxSpeedDps;
  document.querySelectorAll('#speedSeg button').forEach(b => b.classList.toggle('on', Math.abs(+b.dataset.speed - sp) < 0.5));
  $('speedCycle').textContent = Math.round(sp) + '°/s';
  updateJoystickEnabled();
}

function gimbalReady() { return S && S.gimbal.link === 'connected' && S.gimbal.armed && !S.gimbal.estop && !S.gimbal.fault; }
function eptzActive() { return S && S.camera.eptz && S.camera.eptz.enabled; }

function updateJoystickEnabled() {
  const enabled = isController && (gimbalReady() || eptzActive());
  joystick.setEnabled(enabled);
  $('joyLabel').textContent = gimbalReady() ? t('joy.label') : eptzActive() ? t('joy.digital') : t('joy.disabled');
  const presetsOk = isController && gimbalReady();
  document.querySelectorAll('.preset').forEach(b => b.disabled = !presetsOk);
  $('btnRecenter').disabled = !presetsOk;
  $('speedSeg').querySelectorAll('button').forEach(b => b.disabled = !isController);
  $('speedCycle').disabled = !isController;
}

$('connBtn').addEventListener('click', () => run('gimbal.connect'));

$('armBtn').addEventListener('click', async () => {
  const g = S.gimbal;
  if (g.fault || g.estop) { await run('gimbal.rearm'); return; }
  if (g.armed) { await run('gimbal.disarm'); return; }
  if (g.experimental && !(await confirmModal(t('gimbal.armConfirm'), t('gimbal.arm'), t('common.cancel')))) return;
  await run('gimbal.arm');
});

// ------------------------------------------------------------------ telemetry
function onTelemetry(d) {
  lastTele = d;
  const peaks = d.audioPeakDb || [], rms = d.audioRmsDb || [];
  const pct = (db) => Math.max(0, Math.min(100, ((db ?? -90) + 60) / 60 * 100));
  const L = rms[0], R = rms.length > 1 ? rms[1] : rms[0];
  $('vuL').style.height = pct(L) + '%'; $('vuR').style.height = pct(R) + '%';
  $('vuLp').style.bottom = pct(peaks[0]) + '%'; $('vuRp').style.bottom = pct(peaks.length > 1 ? peaks[1] : peaks[0]) + '%';
  if (S && S.recording.recording) $('recTime').textContent = fmtDuration(d.recordingMs);
  overlays.setTracking(d.boxes, d.subject);
  if (!zoomDragging && d.zoom) setZoomUi(d.zoom);
  if (S && d.zoom) renderLensPills();
  if (curTab === 'audio') { const m = $('bigVu'); if (m) m.textContent = (peaks[0] ?? -90).toFixed(0) + ' / ' + (peaks[1] ?? peaks[0] ?? -90).toFixed(0) + ' dBFS'; }
}

// ------------------------------------------------------------------ joystick, keyboard, gamepad → joy messages
let joySeq = 1, zeroBurst = 0;
let stick = { x: 0, y: 0 }, keyVec = { x: 0, y: 0, z: 0 }, padVec = { x: 0, y: 0, z: 0 }, zoomRate = 0;
const joystick = new Joystick($('joyZone'), (x, y) => { stick = { x, y }; });

function sendJoy(x, y, z) {
  const m = { t: 'joy', seq: joySeq++, x, y, z };
  conn.send(m); rtc.sendData(m);
}
setInterval(() => {
  pollGamepad();
  if (!isController) return;
  const x = clamp(stick.x + keyVec.x + padVec.x), y = clamp(stick.y + keyVec.y + padVec.y), z = clamp(zoomRate + keyVec.z + padVec.z);
  if (x || y || z) { sendJoy(x, y, z); zeroBurst = 3; }
  else if (zeroBurst > 0) { zeroBurst--; sendJoy(0, 0, 0); }
}, 33);
const clamp = (v) => Math.max(-1, Math.min(1, Math.round(v * 1000) / 1000));

function safetyStop(reason) {
  joystick.release(); stick = { x: 0, y: 0 }; keyVec = { x: 0, y: 0, z: 0 }; padVec = { x: 0, y: 0, z: 0 }; zoomRate = 0; keys.clear();
  if (isController) { sendJoy(0, 0, 0); conn.send({ t: 'focus', state: 'lost', reason }); }
}
document.addEventListener('visibilitychange', () => { if (document.hidden) safetyStop('hidden'); });
addEventListener('blur', () => safetyStop('blur'));
addEventListener('pagehide', () => safetyStop('pagehide'));

const keys = new Set();
function keyVector() {
  const slow = keys.has('ShiftLeft') || keys.has('ShiftRight') ? 0.35 : 1;
  const x = ((keys.has('ArrowRight') || keys.has('KeyD')) ? 1 : 0) - ((keys.has('ArrowLeft') || keys.has('KeyA')) ? 1 : 0);
  const y = ((keys.has('ArrowUp') || keys.has('KeyW')) ? 1 : 0) - ((keys.has('ArrowDown') || keys.has('KeyS')) ? 1 : 0);
  const z = ((keys.has('Equal') || keys.has('NumpadAdd')) ? 1 : 0) - ((keys.has('Minus') || keys.has('NumpadSubtract')) ? 1 : 0);
  keyVec = { x: x * slow, y: y * slow, z: z * 0.6 };
}
addEventListener('keydown', (e) => {
  if (e.target && (e.target.tagName === 'INPUT' || e.target.tagName === 'SELECT')) return;
  if (e.repeat && !/Arrow|Key[WASD]|Equal|Minus|Numpad/.test(e.code)) return;
  keys.add(e.code); keyVector();
  const digit = /^Digit([1-8])$/.exec(e.code);
  if (digit && !e.repeat) { const n = +digit[1]; if (e.shiftKey) savePreset(n); else gotoPreset(n); }
  switch (e.code) {
    case 'Space': case 'Escape': e.preventDefault(); estop(); break;
    case 'KeyR': if (!e.repeat) toggleRecord(); break;
    case 'KeyP': if (!e.repeat) photo(); break;
    case 'KeyC': if (!e.repeat) run('gimbal.recenter'); break;
    case 'KeyH': prefs.clean = !prefs.clean; savePrefs(); document.body.classList.toggle('clean', prefs.clean); break;
    case 'KeyG': prefs.grid = !prefs.grid; savePrefs(); overlays.set('grid', prefs.grid); refreshTab(); break;
    case 'KeyF': toggleFullscreen(); break;
    case 'KeyM': toggleAudio(); break;
  }
  if (/Arrow/.test(e.code)) e.preventDefault();
});
addEventListener('keyup', (e) => { keys.delete(e.code); keyVector(); });

let padButtons = [];
function pollGamepad() {
  const pads = navigator.getGamepads ? navigator.getGamepads() : [];
  const p = pads && Array.from(pads).find(Boolean);
  if (!p) { padVec = { x: 0, y: 0, z: 0 }; return; }
  const dz = (v) => Math.abs(v) < 0.12 ? 0 : v;
  padVec = { x: dz(p.axes[0] || 0), y: -dz(p.axes[1] || 0), z: -dz(p.axes[3] || 0) * 0.7 };
  const pressed = p.buttons.map(b => b.pressed);
  const edge = (i) => pressed[i] && !padButtons[i];
  if (edge(0)) toggleRecord();
  if (edge(1)) estop();
  if (edge(2)) run('gimbal.recenter');
  if (edge(3)) photo();
  [12, 13, 14, 15].forEach((b, i) => { if (edge(b)) gotoPreset(i + 1); });
  padButtons = pressed;
}

// ------------------------------------------------------------------ zoom slider
let zoomDragging = false, zoomSendTimer = 0, zoomPending = null;
const zr = () => (S && S.camera.caps) ? [S.camera.caps.zoomMin || 1, Math.max(S.camera.caps.zoomMax || 1, (S.camera.caps.zoomMin || 1) + 0.01)] : [1, 10];
function zoomToPos(z) { const [a, b] = zr(); return Math.log(Math.max(a, Math.min(b, z)) / a) / Math.log(b / a); }
function posToZoom(p) { const [a, b] = zr(); return a * Math.pow(b / a, Math.max(0, Math.min(1, p))); }
function setZoomUi(z) {
  const p = zoomToPos(z || 1);
  const h = $('zoom').clientHeight, th = 36;
  $('zoomThumb').style.top = ((1 - p) * (h - th - 8) + 4) + 'px';
  $('zoomFill').style.height = (p * 100) + '%';
  $('zoomThumb').textContent = (z || 1).toFixed(z < 10 ? 1 : 0) + '×';
}
function zoomFromEvent(e) {
  const r = $('zoom').getBoundingClientRect();
  const p = 1 - (e.clientY - r.top - 22) / (r.height - 44);
  const z = posToZoom(p);
  setZoomUi(z);
  zoomPending = z;
  if (!zoomSendTimer) zoomSendTimer = setTimeout(flushZoom, 80);
}
function flushZoom() { zoomSendTimer = 0; if (zoomPending != null) { conn.cmd('camera.zoom', { ratio: +zoomPending.toFixed(3) }); zoomPending = null; } }
$('zoom').addEventListener('pointerdown', (e) => { if (!isController) return; zoomDragging = true; $('zoom').setPointerCapture(e.pointerId); zoomFromEvent(e); });
$('zoom').addEventListener('pointermove', (e) => { if (zoomDragging) zoomFromEvent(e); });
const zoomEnd = () => { if (zoomDragging) { zoomDragging = false; clearTimeout(zoomSendTimer); flushZoom(); } };
$('zoom').addEventListener('pointerup', zoomEnd);
$('zoom').addEventListener('pointercancel', zoomEnd);

// ------------------------------------------------------------------ buttons
let recBusy = false;
async function toggleRecord() {
  if (!isController || recBusy || !S) return;
  recBusy = true;
  const on = S.recording.recording;
  const r = await run(on ? 'record.stop' : 'record.start');
  if (r.ok) toast(t(on ? 'rec.stopped' : 'rec.started'));
  setTimeout(() => recBusy = false, 800);
}
async function photo() { if (isController) { const r = await run('photo.capture'); if (r.ok) toast(t('photo.taken')); } }
async function estop() {
  if (!S) return;
  if (S.gimbal.estop) { await run('gimbal.rearm'); return; }
  safetyStop('estop');
  const r = await conn.cmd('gimbal.estop');
  toast(t('estop.done'), r.ok ? 'warn' : 'err');
}
$('recBtn').addEventListener('click', toggleRecord);
$('btnPhoto').addEventListener('click', photo);
$('estopBtn').addEventListener('click', estop);
$('btnRecenter').addEventListener('click', () => run('gimbal.recenter'));
$('btnAfLock').addEventListener('click', () => S && run('camera.focus.mode', { mode: S.camera.focusMode === 'locked' ? 'auto' : 'locked' }));
// front / back flip; the back lenses themselves are the 0.5 / 1× / 3 stops on the video
$('btnLens').addEventListener('click', () => {
  if (!S || !S.camera.lenses.length) return;
  const ls = S.camera.lenses, cur = ls.find(l => l.id === S.camera.lensId);
  const backs = ls.filter(l => l.facing === 'back'), front = ls.find(l => l.facing === 'front');
  const target = cur && cur.facing === 'front' ? (backs.find(l => l.kind === 'multi' || l.kind === 'wide') || backs[0]) : (front || null);
  if (target) run('camera.lens', { id: target.id });
});
document.querySelectorAll('#speedSeg button').forEach(b => b.addEventListener('click', () => run('gimbal.config', { maxSpeedDps: +b.dataset.speed })));
// Compact speed button (small landscape phones): cycles through the same three steps.
$('speedCycle').addEventListener('click', () => {
  if (!S) return;
  const steps = [10, 30, 60], cur = S.gimbal.config.maxSpeedDps;
  const next = steps.find(v => v > cur + 0.5) ?? steps[0];
  run('gimbal.config', { maxSpeedDps: next });
});
function toggleAudio() {
  video.muted = !video.muted;
  if (!video.muted) video.play().catch(() => {});
  $('btnAudio').classList.toggle('on', !video.muted);
  $('btnAudio').querySelector('use').setAttribute('href', '/static/img/icons.svg#' + (video.muted ? 'mute' : 'speaker'));
}
$('btnAudio').addEventListener('click', toggleAudio);
$('showUi').addEventListener('click', () => { prefs.clean = false; savePrefs(); document.body.classList.remove('clean'); });
function toggleFullscreen() {
  const d = document, e = d.documentElement;
  if (d.fullscreenElement || d.webkitFullscreenElement) (d.exitFullscreen || d.webkitExitFullscreen).call(d);
  else if (e.requestFullscreen) e.requestFullscreen().catch(() => toast(t('disp.fsHint')));
  else if (e.webkitRequestFullscreen) e.webkitRequestFullscreen();
  else toast(t('disp.fsHint'));
}

// presets
function renderPresets() {
  const box = $('presets');
  if (!box.children.length) {
    for (let n = 1; n <= 8; n++) {
      const b = el('button', { class: 'preset', 'data-slot': n, text: String(n), title: t('gimbal.presetHint') });
      let timer = 0, long = false;
      b.addEventListener('pointerdown', () => { long = false; timer = setTimeout(() => { long = true; savePreset(n); }, 650); });
      const cancel = () => clearTimeout(timer);
      b.addEventListener('pointerup', () => { cancel(); if (!long) gotoPreset(n); });
      b.addEventListener('pointerleave', cancel);
      b.addEventListener('pointercancel', cancel);
      b.addEventListener('contextmenu', (e) => e.preventDefault());
      box.append(b);
    }
  }
  const saved = new Set((S ? S.gimbal.presets : []).map(p => p.slot));
  box.querySelectorAll('.preset').forEach(b => {
    const n = +b.dataset.slot;
    b.classList.toggle('saved', saved.has(n));
    const p = S && S.gimbal.presets.find(x => x.slot === n);
    b.title = (p ? p.name + ' · ' : '') + t('gimbal.presetHint');
  });
}
async function gotoPreset(n) {
  if (!isController) return;
  const r = await run('gimbal.preset.goto', { slot: n });
  if (r.ok) { const b = document.querySelector(`.preset[data-slot="${n}"]`); b && b.classList.add('active'); setTimeout(() => b && b.classList.remove('active'), 1200); }
}
async function savePreset(n) {
  if (!isController) return;
  const r = await run('gimbal.preset.save', { slot: n });
  if (r.ok) { toast(t('gimbal.presetSaved', { n })); const b = document.querySelector(`.preset[data-slot="${n}"]`); if (b) { b.classList.remove('saving'); void b.offsetWidth; b.classList.add('saving'); } if (navigator.vibrate) try { navigator.vibrate(20); } catch {} }
}

// tap to focus / select subject
let tapStart = null;
$('tapLayer').addEventListener('pointerdown', (e) => { tapStart = { x: e.clientX, y: e.clientY, t: performance.now() }; });
$('tapLayer').addEventListener('pointerup', (e) => {
  if (!tapStart || !isController) return;
  const moved = Math.hypot(e.clientX - tapStart.x, e.clientY - tapStart.y);
  if (moved > 12 || performance.now() - tapStart.t > 600) return;
  const box = $('tapLayer').getBoundingClientRect();
  const r = contentRect(video, box);
  const x = (e.clientX - box.left - r.x) / r.w, y = (e.clientY - box.top - r.y) / r.h;
  if (x < 0 || x > 1 || y < 0 || y > 1) return;
  if (S && S.tracking.enabled && prefs.tapMode === 'track') run('tracking.select', { x, y });
  else {
    run('camera.focus.tap', { x, y });
    const ring = el('div', { class: 'focus-ring', style: { left: (e.clientX - box.left) + 'px', top: (e.clientY - box.top) + 'px' } });
    $('stage').append(ring); setTimeout(() => ring.remove(), 800);
  }
});

// ------------------------------------------------------------------ settings sheet
const TABS = [
  ['camera', 'camera', 'cam.title'], ['audio', 'mic', 'audio.title'], ['gimbal', 'gimbal', 'gimbal.title'],
  ['tracking', 'target', 'track.title'], ['stream', 'wave', 'stream.title'], ['display', 'display', 'disp.title'], ['devices', 'devices', 'dev.title'],
];
let curTab = null;
let binds = [];
$('btnSettings').addEventListener('click', () => openSheet(curTab || 'camera'));
$('sheetClose').addEventListener('click', () => { $('sheet').classList.remove('open'); curTab = null; });
function openSheet(tab) {
  $('sheet').classList.add('open');
  const tabs = $('tabs'); tabs.innerHTML = '';
  for (const [id, ic, key] of TABS) {
    tabs.append(el('button', { class: 'tab' + (id === tab ? ' on' : ''), onclick: () => openSheet(id) }, icon(ic, 'sm'), t(key)));
  }
  curTab = tab;
  renderTab();
}

// The parts of the state a tab's layout is built from: when they change the tab is rebuilt, not just refreshed
// (e.g. another lens has other resolutions – 4K appears only after switching to the main camera).
let builtKey = '';
function tabStructKey() {
  if (!S || curTab !== 'camera') return '';
  const c = S.camera, caps = c.caps || {}, sc = c.scan || {};
  return JSON.stringify([c.lensId, c.lenses.map(l => l.id + l.kind), caps.recordSizes, caps.recordFps && caps.recordFps[c.recordWidth + 'x' + c.recordHeight],
    caps.hevc, sc.backAvailable, sc.listedIds, sc.failed]);
}
function renderTab() {
  const body = $('sheetBody'); const scroll = body.scrollTop; body.innerHTML = ''; binds = [];
  if (!S) return;
  builtKey = tabStructKey();
  $('sheetTitle').textContent = t(TABS.find(x => x[0] === curTab)[2]);
  ({ camera: tabCamera, audio: tabAudio, gimbal: tabGimbal, tracking: tabTracking, stream: tabStream, display: tabDisplay, devices: tabDevices })[curTab](body);
  refreshTab();
  body.scrollTop = scroll;
}
function refreshTab() { if (!curTab || !S) return; for (const b of binds) try { b(); } catch {} }

// --- field builders: each registers an updater that re-reads the state ---
const ctl = () => isController;
function section(body, key) { body.append(el('h4', { text: t(key) })); }
function note(body, text) { body.append(el('p', { class: 'note', text })); }
function chipsField(body, label, options, get, pick, disabledFn) {
  const chips = el('div', { class: 'chips' });
  const btns = options.map(o => { const b = el('button', { class: 'chip', text: o.label, onclick: () => pick(o.v) }); chips.append(b); return [o.v, b]; });
  body.append(el('div', { class: 'field' }, label ? el('label', { text: label }) : null, chips));
  binds.push(() => { const v = get(); const dis = !ctl() || (disabledFn && disabledFn()); for (const [ov, b] of btns) { b.classList.toggle('on', ov === v); b.disabled = dis; } });
}
function toggleField(body, label, get, set, disabledFn, hint) {
  const input = el('input', { type: 'checkbox' });
  input.addEventListener('change', () => set(input.checked));
  body.append(el('div', { class: 'field' }, el('div', { class: 'row' }, el('span', { text: label }), el('label', { class: 'toggle' }, input, el('span'))), hint ? el('div', { class: 'note', text: hint }) : null));
  binds.push(() => { input.checked = !!get(); input.disabled = (disabledFn ? disabledFn() : !ctl()); });
}
function sliderField(body, label, o) {
  const val = el('span', { class: 'value' });
  const input = el('input', { type: 'range', min: o.min, max: o.max, step: o.step || 1 });
  let dragging = false, timer = 0;
  input.addEventListener('pointerdown', () => dragging = true);
  input.addEventListener('input', () => { val.textContent = o.fmt ? o.fmt(+input.value) : input.value; if (o.live) { clearTimeout(timer); timer = setTimeout(() => o.set(+input.value), 60); } });
  input.addEventListener('change', () => { dragging = false; o.set(+input.value); });
  body.append(el('div', { class: 'field' }, el('div', { class: 'row' }, el('label', { text: label }), val), input, o.hint ? el('div', { class: 'note', text: o.hint }) : null));
  binds.push(() => { if (dragging || document.activeElement === input) return; const v = o.get(); if (v != null) input.value = v; val.textContent = o.fmt ? o.fmt(+input.value) : input.value; input.disabled = !ctl() || (o.disabled && o.disabled()); });
  return input;
}
function segField(body, label, options, get, pick, disabledFn) {
  const seg = el('div', { class: 'seg' });
  const btns = options.map(o => { const b = el('button', { text: o.label, onclick: () => pick(o.v) }); seg.append(b); return [o.v, b]; });
  body.append(el('div', { class: 'field' }, el('div', { class: 'row' }, el('label', { text: label }), seg)));
  binds.push(() => { const v = get(); const dis = !ctl() || (disabledFn && disabledFn()); for (const [ov, b] of btns) { b.classList.toggle('on', ov === v); b.disabled = dis; } });
}
function statGrid(body, items) {
  const grid = el('div', { class: 'stat-grid' });
  const cells = items.map(([label, fn]) => { const b = el('b', { text: '–' }); grid.append(el('div', { class: 'stat' }, el('small', { text: label }), b)); return [b, fn]; });
  body.append(grid);
  binds.push(() => { for (const [b, fn] of cells) { const v = fn(); b.textContent = v == null || v === '' ? '–' : v; } });
}
const fmtShutter = (ns) => !ns ? '–' : ns >= 1e9 ? (ns / 1e9).toFixed(1) + 's' : '1/' + Math.round(1e9 / ns);
const recLocked = () => S.recording.recording;

function lensLabel(l) { return t('cam.lensKind.' + l.kind) + (l.focalLengthMm ? ' · ' + fmtNum(l.focalLengthMm, 1) + 'mm' : ''); }
function cameraScanCard(body) {
  const c = S.camera, sc = c.scan || {};
  if (sc.backAvailable !== false) return;
  const ids = (sc.listedIds || []).map(id => { const l = c.lenses.find(x => x.id === id); return id + ' (' + (l ? t('cam.lensKind.' + l.kind) : t('cam.unreadable')) + ')'; });
  const failed = Object.entries(sc.failed || {});
  const btn = el('button', { class: 'btn', onclick: () => run('camera.rescan', {}, t('cam.rescanDone')) }, t('cam.rescan'));
  body.append(el('div', { class: 'card camwarn' }, el('b', { text: t('cam.noBack') }), el('p', { class: 'note', text: t('cam.noBackHint') }),
    el('p', { class: 'note num', text: t('cam.scanIds', { ids: ids.join(', ') || '–' }) + (failed.length ? ' · ' + t('cam.scanFailed', { list: failed.map(([k, v]) => k + ': ' + v).join('; ') }) : '') }), btn));
  binds.push(() => { btn.disabled = !ctl(); });
}

function tabCamera(body) {
  const c = S.camera, caps = c.caps || {};
  cameraScanCard(body);
  section(body, 'cam.lens');
  const labels = c.lenses.map(lensLabel);
  // identical labels (e.g. two front cameras) get their camera id so they can be told apart
  chipsField(body, null, c.lenses.map((l, i) => ({ v: l.id, label: labels[i] + (labels.indexOf(labels[i]) !== labels.lastIndexOf(labels[i]) ? ' #' + l.id : '') })), () => S.camera.lensId, v => run('camera.lens', { id: v }), recLocked);
  if ((caps.zoomMax || 1) > (caps.zoomMin || 1)) sliderField(body, t('cam.title') + ' zoom', { min: 0, max: 1000, get: () => Math.round(zoomToPos(S.camera.zoom) * 1000), fmt: v => posToZoom(v / 1000).toFixed(1) + '×', live: true, set: v => conn.cmd('camera.zoom', { ratio: +posToZoom(v / 1000).toFixed(3) }) });

  section(body, 'cam.res');
  const sizes = (caps.recordSizes || []).map(s => ({ v: s.width + 'x' + s.height, label: (s.height >= 2160 ? '4K' : s.height + 'p') + ' ' + s.width + '×' + s.height }));
  chipsField(body, null, sizes, () => S.camera.recordWidth + 'x' + S.camera.recordHeight, v => { const [w, h] = v.split('x').map(Number); run('camera.record.size', { width: w, height: h }); }, recLocked);
  if (!(caps.recordSizes || []).some(s => s.height >= 2160)) {
    const cur = c.lenses.find(l => l.id === c.lensId);
    note(body, t(cur && cur.facing === 'front' ? 'cam.no4kFront' : 'cam.no4kLens'));
  }
  const fpsOpts = (caps.recordFps && caps.recordFps[S.camera.recordWidth + 'x' + S.camera.recordHeight]) || caps.fpsOptions || [30];
  chipsField(body, t('cam.fps'), fpsOpts.map(f => ({ v: f, label: f + ' fps' })), () => S.camera.fps, v => run('camera.fps', { fps: v }), recLocked);
  segField(body, t('cam.codec'), [{ v: 'h264', label: 'H.264' }].concat(caps.hevc ? [{ v: 'hevc', label: 'HEVC' }] : []), () => S.camera.codec, v => run('camera.record.codec', { codec: v }), recLocked);
  sliderField(body, t('cam.bitrate'), { min: 4, max: 100, get: () => S.camera.recordBitrateMbps, fmt: v => v + ' Mbit/s', set: v => run('camera.record.bitrate', { mbps: v }), disabled: recLocked });

  section(body, 'cam.focus');
  segField(body, t('cam.focus'), [{ v: 'auto', label: t('cam.af') }, { v: 'locked', label: t('cam.afLock') }].concat(caps.manualFocus ? [{ v: 'manual', label: t('cam.mf') }] : []), () => S.camera.focusMode, v => run('camera.focus.mode', { mode: v }));
  if (caps.manualFocus) sliderField(body, t('cam.mf'), { min: 0, max: 1000, get: () => Math.round(S.camera.manualFocus * 1000), fmt: v => v === 0 ? t('cam.far') : v === 1000 ? t('cam.near') : (v / 10).toFixed(0) + '%', live: true, set: v => conn.cmd('camera.focus.manual', { value: v / 1000 }), disabled: () => S.camera.focusMode !== 'manual' });
  else note(body, t('cam.mf') + ': ' + t('cam.unsupported'));

  section(body, 'cam.exposure');
  if (caps.evStep > 0) sliderField(body, t('cam.ev'), { min: caps.evMin, max: caps.evMax, get: () => S.camera.evIndex, fmt: v => (v * caps.evStep >= 0 ? '+' : '') + (v * caps.evStep).toFixed(1) + ' EV', live: true, set: v => conn.cmd('camera.ev', { index: v }), disabled: () => S.camera.exposureMode === 'manual' });
  if (caps.aeLock) toggleField(body, t('cam.aeLock'), () => S.camera.aeLocked, v => run('camera.ae.lock', { locked: v }));
  if (caps.manualSensor) {
    toggleField(body, t('cam.manualExp'), () => S.camera.exposureMode === 'manual', v => run('camera.exposure.mode', { mode: v ? 'manual' : 'auto' }));
    const isoLog = (v) => Math.round(caps.isoMin * Math.pow(caps.isoMax / caps.isoMin, v / 1000));
    const isoPos = (iso) => Math.round(Math.log((iso || caps.isoMin) / caps.isoMin) / Math.log(caps.isoMax / caps.isoMin) * 1000);
    sliderField(body, t('cam.iso'), { min: 0, max: 1000, get: () => isoPos(S.camera.manualIso || S.camera.iso), fmt: v => 'ISO ' + isoLog(v), set: v => run('camera.exposure.manual', { iso: isoLog(v) }), disabled: () => S.camera.exposureMode !== 'manual' });
    const shutters = [1/8000, 1/4000, 1/2000, 1/1000, 1/500, 1/250, 1/125, 1/100, 1/60, 1/50, 1/30, 1/25, 1/15, 1/8, 1/4]
      .map(s => Math.round(s * 1e9)).filter(ns => ns >= (caps.exposureMinNs || 0) && ns <= (caps.exposureMaxNs || 1e12));
    chipsField(body, t('cam.shutter'), shutters.map(ns => ({ v: ns, label: fmtShutter(ns) })), () => {
      const cur = S.camera.manualExposureNs; if (!cur) return null; return shutters.reduce((a, b) => Math.abs(b - cur) < Math.abs(a - cur) ? b : a, shutters[0]);
    }, v => run('camera.exposure.manual', { exposureNs: v }), () => S.camera.exposureMode !== 'manual');
  } else note(body, t('cam.manualExp') + ': ' + t('cam.unsupported'));
  statGrid(body, [[t('cam.iso'), () => S.camera.iso], [t('cam.shutter'), () => fmtShutter(S.camera.exposureNs)]]);

  section(body, 'cam.wb');
  const wbModes = (caps.awbModes || ['auto']).concat(caps.manualWhiteBalance ? ['manual'] : []);
  chipsField(body, null, wbModes.map(m => ({ v: m, label: t('cam.wb.' + m) })), () => S.camera.wbMode, v => run('camera.wb.mode', { mode: v }));
  if (caps.manualWhiteBalance) sliderField(body, 'Kelvin', { min: 2300, max: 9000, step: 100, get: () => S.camera.wbKelvin, fmt: v => v + ' K', live: true, set: v => conn.cmd('camera.wb.kelvin', { kelvin: v }), disabled: () => S.camera.wbMode !== 'manual' });
  if (caps.awbLock) toggleField(body, t('cam.awbLock'), () => S.camera.awbLocked, v => run('camera.awb.lock', { locked: v }));

  section(body, 'cam.stab');
  segField(body, t('cam.stab'), (caps.stabilizationModes || ['off']).map(m => ({ v: m, label: t('cam.stab.' + m) })), () => S.camera.stabilization, v => run('camera.stabilization', { mode: v }));
  if (caps.ois) toggleField(body, t('cam.ois'), () => S.camera.ois, v => run('camera.ois', { enabled: v }));
  note(body, t('cam.stabHint'));
  if ((caps.hdrProfiles || []).length) note(body, t('cam.hdr') + ': ' + caps.hdrProfiles.join(', '));
  if (caps.flash) toggleField(body, t('cam.torch'), () => S.camera.torch, v => run('camera.torch', { enabled: v }));

  section(body, 'cam.eptz');
  toggleField(body, t('cam.eptz'), () => S.camera.eptz.enabled, v => run('camera.eptz', { enabled: v }), null, t('cam.eptzHint'));
  sliderField(body, 'Zoom', { min: 100, max: 300, get: () => Math.round(S.camera.eptz.zoom * 100), fmt: v => (v / 100).toFixed(2) + '×', live: true, set: v => conn.cmd('camera.eptz', { zoom: v / 100 }), disabled: () => !S.camera.eptz.enabled });
  body.append(el('button', { class: 'btn', text: t('cam.reset'), onclick: () => run('camera.eptz', { x: 0, y: 0, zoom: 1 }) }));
}

function tabAudio(body) {
  section(body, 'audio.levels');
  body.append(el('div', { class: 'card num', id: 'bigVu', text: '–' }));
  const a = S.audio;
  section(body, 'audio.input');
  chipsField(body, null, a.inputs.map(i => ({ v: i.id, label: i.label })), () => S.audio.selectedInputId, v => run('audio.input', { id: v }));
  chipsField(body, t('audio.source'), ['camcorder', 'mic', 'unprocessed'].map(s => ({ v: s, label: t('audio.src.' + s) })), () => S.audio.source, v => run('audio.source', { source: v }));
  toggleField(body, t('audio.stream'), () => S.audio.streamAudio, v => run('audio.stream', { enabled: v }));
  toggleField(body, t('audio.monitor'), () => !video.muted, () => { toggleAudio(); refreshTab(); }, () => false);
  if (a.error) note(body, a.error);
}

function tabGimbal(body) {
  const g = S.gimbal;
  const card = el('div', { class: 'card' });
  const title = el('div', { class: 'row' }, el('b', { text: g.driverName || t('gimbal.none') }), g.experimental ? el('span', { class: 'badge exp', text: t('gimbal.exp') }) : null);
  const info = el('div', { class: 'note' });
  card.append(title, info);
  body.append(card);
  binds.push(() => {
    const G = S.gimbal;
    info.textContent = [t('gimbal.link.' + G.link), G.deviceName, G.battery != null ? t('status.battery') + ' ' + G.battery + '%' + (G.batteryMinutesLeft ? ' ' + fmtRuntime(G.batteryMinutesLeft) : '') : null,
      G.fault ? t('gimbal.fault.' + G.fault) : null, G.message ? t('gimbal.msg.' + G.message) : null].filter(Boolean).join(' · ');
  });
  calibCard(body);
  const cfg = () => S.gimbal.config;
  const setCfg = (k) => (v) => run('gimbal.config', { [k]: v });
  section(body, 'gimbal.speed');
  sliderField(body, t('gimbal.maxSpeed'), { min: 2, max: 120, get: () => cfg().maxSpeedDps, fmt: v => v + ' °/s', set: setCfg('maxSpeedDps') });
  sliderField(body, t('gimbal.sensitivity'), { min: 20, max: 200, get: () => Math.round(cfg().sensitivity * 100), fmt: v => v + '%', set: v => setCfg('sensitivity')(v / 100) });
  sliderField(body, t('gimbal.expo'), { min: 0, max: 100, get: () => Math.round(cfg().expo * 100), fmt: v => v + '%', set: v => setCfg('expo')(v / 100) });
  sliderField(body, t('gimbal.deadzone'), { min: 0, max: 30, get: () => Math.round(cfg().deadzone * 100), fmt: v => v + '%', set: v => setCfg('deadzone')(v / 100) });
  sliderField(body, t('gimbal.accel'), { min: 10, max: 400, step: 10, get: () => cfg().accelDps2, fmt: v => v + ' °/s²', set: setCfg('accelDps2') });
  sliderField(body, t('gimbal.decel'), { min: 20, max: 600, step: 10, get: () => cfg().decelDps2, fmt: v => v + ' °/s²', set: setCfg('decelDps2') });
  toggleField(body, t('gimbal.invertX'), () => cfg().invertX, setCfg('invertX'));
  toggleField(body, t('gimbal.invertY'), () => cfg().invertY, setCfg('invertY'));
  section(body, 'gimbal.limits');
  sliderField(body, 'Pan ±', { min: 10, max: 170, get: () => cfg().yawMax, fmt: v => '±' + v + '°', set: v => run('gimbal.config', { yawMin: -v, yawMax: v }) });
  sliderField(body, 'Tilt ±', { min: 5, max: 90, get: () => cfg().pitchMax, fmt: v => '±' + v + '°', set: v => run('gimbal.config', { pitchMin: -v, pitchMax: v }) });

  section(body, 'gimbal.transition');
  for (const p of g.presets) {
    sliderField(body, p.slot + '. ' + p.name, { min: 5, max: 250, get: () => Math.round(((S.gimbal.presets.find(x => x.slot === p.slot) || p).transitionMs) / 100), fmt: v => (v / 10).toFixed(1) + ' s', set: v => run('gimbal.preset.update', { slot: p.slot, transitionMs: v * 100 }) });
  }
  note(body, t('gimbal.presetHint'));

  section(body, 'gimbal.seq');
  const opts = Array.from({ length: 8 }, (_, i) => el('option', { value: i + 1, text: String(i + 1) }));
  const a = el('select', {}, ...opts.map(o => o.cloneNode(true))), b = el('select', {}, ...opts.map(o => o.cloneNode(true)));
  b.value = '2';
  const dur = el('input', { type: 'number', min: 1, max: 120, value: 8, style: { width: '70px' } });
  const loop = el('input', { type: 'checkbox' });
  body.append(el('div', { class: 'field' }, el('label', { text: t('gimbal.ab') }),
    el('div', { class: 'row', style: { flexWrap: 'wrap' } }, t('gimbal.from'), a, t('gimbal.to'), b, dur, 's', el('label', {}, loop, ' ' + t('gimbal.loop'))),
    el('button', { class: 'btn primary', onclick: () => run('gimbal.sequence.runInline', { loop: loop.checked, steps: [{ slot: +a.value, durationMs: 2000, holdMs: 500 }, { slot: +b.value, durationMs: +dur.value * 1000, holdMs: 500 }] }) }, icon('play', 'sm'), t('gimbal.run'))));
  const custom = el('input', { type: 'text', placeholder: '1,3,2,4', style: { width: '100%', height: '40px', borderRadius: '10px', border: '1px solid var(--line-2)', background: 'var(--panel-2)', padding: '0 10px' } });
  const cdur = el('input', { type: 'number', min: 1, max: 120, value: 5, style: { width: '70px' } });
  const cloop = el('input', { type: 'checkbox' });
  body.append(el('div', { class: 'field' }, el('label', { text: t('gimbal.custom') }), custom,
    el('div', { class: 'row' }, el('span', {}, cdur, ' s / lépés'), el('label', {}, cloop, ' ' + t('gimbal.loop')),
      el('button', { class: 'btn primary', onclick: () => {
        const steps = custom.value.split(/[\s,;]+/).map(Number).filter(n => n >= 1 && n <= 8).map(slot => ({ slot, durationMs: +cdur.value * 1000, holdMs: 500 }));
        if (steps.length) run('gimbal.sequence.runInline', { steps, loop: cloop.checked });
      } }, icon('play', 'sm'), t('gimbal.run')))));
  section(body, 'gimbal.pano');
  const pspeed = sliderField(body, t('gimbal.speed'), { min: 1, max: 20, get: () => null, fmt: v => v + ' °/s', set: () => {} });
  pspeed.value = 4;
  const pspan = sliderField(body, t('gimbal.span'), { min: 10, max: 300, step: 10, get: () => null, fmt: v => v + '°', set: () => {} });
  pspan.value = 90;
  body.append(el('button', { class: 'btn primary', onclick: () => run('gimbal.panorama.start', { speedDps: +pspeed.value, spanDeg: +pspan.value, pingPong: true }) }, icon('pano', 'sm'), t('gimbal.run')));
  section(body, 'gimbal.horizon');
  body.append(el('div', { class: 'row', style: { justifyContent: 'flex-start', gap: '8px', padding: '8px 0' } },
    el('button', { class: 'btn', text: '↺ 0.5°', onclick: () => run('gimbal.horizon', { deltaDeg: -0.5 }) }),
    el('button', { class: 'btn', text: '↻ 0.5°', onclick: () => run('gimbal.horizon', { deltaDeg: 0.5 }) }),
    el('button', { class: 'btn', text: t('gimbal.level'), onclick: () => run('gimbal.horizon.level') })));
  note(body, t('gimbal.horizonHint'));
  if (!g.caps.horizonAdjust) note(body, t('err.unsupported'));
  section(body, 'gimbal.orientation');
  note(body, g.caps.orientationSwitch ? '' : t('gimbal.unsupportedProto'));
}

/** Measured position, automatic calibration, middle and horizon. */
function calibCard(body) {
  section(body, 'gimbal.calib');
  const pos = el('div', { class: 'calib-pos' });
  const status = el('div', { class: 'calib-status' });
  const bar = el('div', { class: 'calib-bar' }, el('i'));
  const detail = el('div', { class: 'note' });
  const bCal = el('button', { class: 'btn primary', onclick: () => run(S.gimbal.calibration.state === 'running' ? 'gimbal.automation.stop' : 'gimbal.calibrate') });
  const bHome = el('button', { class: 'btn', onclick: () => run('gimbal.home') }, t('gimbal.home'));
  const bCenter = el('button', { class: 'btn', onclick: () => run('gimbal.recenter') }, icon('home', 'sm'), t('gimbal.recenter'));
  const bLevel = el('button', { class: 'btn', onclick: () => run('gimbal.horizon.level') }, t('gimbal.level'));
  const bStop = el('button', { class: 'btn danger', onclick: () => run('gimbal.automation.stop') }, t('gimbal.stopAuto'));
  const row = el('div', { class: 'row calib-btns' }, bCal, bCenter, bHome, bLevel, bStop);
  const reset = el('button', { class: 'btn ghost sm', text: t('gimbal.calib.reset'), onclick: () => run('gimbal.calibration.reset') });
  body.append(el('div', { class: 'card calib' }, pos, status, bar, detail, row, el('p', { class: 'note', text: t('gimbal.calib.hint') }), reset));
  binds.push(() => {
    const G = S.gimbal, c = G.calibration || {};
    const measured = G.positionSource === 'phone_imu' || G.positionSource === 'feedback';
    pos.textContent = t('gimbal.position') + ': ' + t('gimbal.calib.stage.yaw') + ' ' + fmtDeg(G.yaw) + ' · ' + t('gimbal.calib.stage.pitch') + ' ' + fmtDeg(G.pitch) +
      (G.positionSource === 'phone_imu' ? ' · ' + t('gimbal.horizonShort') + ' ' + fmtDeg(G.roll) : '') +
      ' (' + t('gimbal.src.' + (G.positionSource || 'none')) + ')';
    pos.classList.toggle('warn', !measured);
    const running = c.state === 'running';
    let st, cls;
    if (!G.imuAvailable && G.link === 'connected') { st = t('gimbal.calib.noImu'); cls = 'bad'; }
    else if (running) { st = t('gimbal.calib.running') + ': ' + t('gimbal.calib.stage.' + (c.stage || 'yaw')) + ' · ' + Math.round((c.progress || 0) * 100) + '%'; cls = 'warn'; }
    else if (c.state === 'failed' && c.error) { st = t('gimbal.calib.failed') + ': ' + t('gimbal.cerr.' + c.error) + (c.errorAxis ? ' (' + t('gimbal.calib.stage.' + c.errorAxis) + ')' : ''); cls = 'bad'; }
    else if (c.calibrated) { st = t('gimbal.calib.ok') + (c.atEpochMs ? ' · ' + new Date(c.atEpochMs).toLocaleString(getLang() === 'en' ? 'en-GB' : 'hu-HU', { dateStyle: 'short', timeStyle: 'short' }) : ''); cls = 'ok'; }
    else { st = t('gimbal.calib.none'); cls = 'warn'; }
    status.textContent = st;
    status.className = 'calib-status ' + cls;
    bar.classList.toggle('hidden', !running);
    bar.firstChild.style.width = Math.round((c.progress || 0) * 100) + '%';
    const axis = (k, sc, dir) => sc == null ? t('gimbal.calib.stage.' + k) + ': ' + t('gimbal.calib.noResp') : t('gimbal.calib.stage.' + k) + ' ×' + fmtNum(sc, 2) + (dir < 0 ? ' (' + t('gimbal.calib.reversed') + ')' : '');
    detail.textContent = c.calibrated ? [axis('yaw', c.yawScale, c.yawDir), axis('pitch', c.pitchScale, c.pitchDir), axis('roll', c.rollScale, c.rollDir),
      t('gimbal.calib.latency') + ' ' + c.latencyMs + ' ms', c.verifyErrorDeg != null ? t('gimbal.calib.check') + ' ' + fmtNum(c.verifyErrorDeg, 1) + '°' : null,
      G.lastMove ? t('gimbal.lastMove') + ': ' + t('gimbal.move.' + G.lastMove) + (G.lastMoveErrorDeg != null ? ' (' + fmtNum(G.lastMoveErrorDeg, 1) + '°)' : '') : null].filter(Boolean).join(' · ') : '';
    detail.classList.toggle('hidden', !c.calibrated);
    const ready = ctl() && G.link === 'connected' && G.armed && !G.estop && !G.fault;
    bCal.textContent = running ? t('gimbal.calib.stop') : (c.calibrated ? t('gimbal.calib.again') : t('gimbal.calib.run'));
    bCal.disabled = !ctl() || (!running && (!ready || !G.imuAvailable));
    bCenter.disabled = !ready || !c.calibrated || running;
    bHome.disabled = !ctl() || G.link !== 'connected' || running;
    bLevel.disabled = !ready || c.rollScale == null || running;
    bStop.disabled = !ctl();
    reset.classList.toggle('hidden', !c.calibrated || running);
    reset.disabled = !ctl();
  });
}
const fmtNum = (v, d) => { const x = (v || 0).toFixed(d); return getLang() === 'hu' ? x.replace('.', ',') : x; };
const fmtDeg = (v) => (v > 0.05 ? '+' : v < -0.05 ? '−' : '') + fmtNum(Math.abs(v || 0), 1) + '°';

function tabTracking(body) {
  const tr = S.tracking;
  if (!tr.available) { note(body, (tr.error || t('feat.unavailable'))); }
  toggleField(body, t('track.enable'), () => S.tracking.enabled, v => run('tracking.enable', { enabled: v }), () => !ctl() || !S.tracking.available);
  segField(body, t('track.target'), [{ v: 'person', label: t('track.person') }, { v: 'face', label: t('track.face') }], () => S.tracking.target, v => run('tracking.target', { target: v }));
  segField(body, t('track.mode'), [{ v: 'digital', label: t('track.digital') }, { v: 'physical', label: t('track.physical') }], () => S.tracking.actuation, v => run('tracking.actuation', { actuation: v }));
  note(body, t('track.physicalNeedsGimbal') + ' ' + t('cam.eptzHint'));
  segField(body, t('track.composition'), [{ v: 'thirds_left', label: t('track.left') }, { v: 'center', label: t('track.center') }, { v: 'thirds_right', label: t('track.right') }], () => S.tracking.composition, v => run('tracking.composition', { composition: v }));
  sliderField(body, t('track.sensitivity'), { min: 0, max: 100, get: () => Math.round(S.tracking.sensitivity * 100), fmt: v => v + '%', set: v => run('tracking.sensitivity', { value: v / 100 }) });
  toggleField(body, t('track.tapSelect'), () => prefs.tapMode === 'track', v => { prefs.tapMode = v ? 'track' : 'focus'; savePrefs(); }, () => false);
  body.append(el('button', { class: 'btn', text: t('track.clear'), onclick: () => run('tracking.clear') }));
  statGrid(body, [
    [t('trk.state'), () => S.tracking.enabled ? t('trk.' + (S.tracking.error === 'thermal_pause' ? 'paused' : (S.tracking.status || 'searching'))) : t('auto.off')],
    [t('trk.fps'), () => S.tracking.enabled && S.tracking.detectorFps ? S.tracking.detectorFps.toFixed(1) : null],
    [t('trk.ms'), () => S.tracking.enabled && S.tracking.detectMs ? Math.round(S.tracking.detectMs) + ' ms' : null]]);
  note(body, t('trk.howto'));

  section(body, 'auto.title');
  toggleField(body, t('auto.motion'), () => !!S.tracking.motionDetect, v => run('motion.detect', { enabled: v, autoRecord: !!S.tracking.motionAutoRecord }), () => !ctl() || !S.stream.available);
  toggleField(body, t('auto.motionRec'), () => !!S.tracking.motionAutoRecord, v => run('motion.detect', { enabled: true, autoRecord: v }), () => !ctl() || !S.tracking.motionDetect, t('auto.motionRecHint'));
  chipsField(body, t('auto.timelapse'), [0, 2, 5, 10, 30, 60].map(s => ({ v: s, label: s ? s + ' s' : t('auto.off') })), () => S.tracking.timelapseIntervalSec || 0,
    v => v ? run('timelapse.start', { intervalSec: v }) : run('timelapse.stop'), () => !ctl());
  note(body, t('auto.timelapseHint'));
  statGrid(body, [[t('auto.level'), () => S.tracking.motionDetect ? Math.round((S.tracking.motionLevel || 0) * 100) + '%' : null], [t('auto.shots'), () => S.tracking.timelapseIntervalSec ? String(S.tracking.timelapseShots || 0) : null]]);
}

function tabStream(body) {
  section(body, 'stream.mine');
  const st = () => rtc.stats || {};
  statGrid(body, [
    [t('stream.res'), () => st().width ? st().width + '×' + st().height : null],
    ['FPS', () => st().fps ? st().fps.toFixed(0) : null],
    ['Mbit/s', () => st().kbps != null ? (st().kbps / 1000).toFixed(2) : null],
    [t('stream.estLatency'), () => st().estLatencyMs ? '≈ ' + st().estLatencyMs + ' ms' : null],
    [t('stream.ctlRtt'), () => conn.rtt != null ? Math.round(conn.rtt) + ' ms' : null],
    ['RTT (RTP)', () => st().rtt != null ? Math.round(st().rtt) + ' ms' : null],
    [t('stream.loss'), () => st().lossPct != null ? st().lossPct.toFixed(1) + '%' : null],
    [t('stream.jitter'), () => st().jitterBufferMs != null ? Math.round(st().jitterBufferMs) + ' ms' : null],
    ['Codec', () => st().codec], ['Freeze', () => st().freezes],
  ]);
  section(body, 'stream.profile');
  const myProfile = store.get('profile', null) || S.stream.defaultProfile;
  chipsField(body, null, ['performance', 'balanced', 'quality'].map(p => ({ v: p, label: t('stream.' + p) })), () => store.get('profile', null) || S.stream.defaultProfile, v => { store.set('profile', v); rtc.setProfile(v); refreshTab(); }, () => false);
  void myProfile;
  sliderField(body, t('stream.maxBitrate'), { min: 1, max: 25, get: () => Math.round(S.stream.maxBitrateKbps / 1000), fmt: v => v + ' Mbit/s', set: v => run('stream.bitrate.max', { kbps: v * 1000 }) });
  section(body, 'stream.sessions');
  const list = el('div');
  body.append(list);
  binds.push(() => {
    list.innerHTML = '';
    for (const s of S.stream.sessions) list.append(el('div', { class: 'list-row' }, el('span', { class: 'dot ' + (s.quality === 'good' ? 'ok' : s.quality === 'fair' ? 'warn' : 'bad') }),
      el('div', { class: 'grow' }, el('div', { text: s.clientName + ' · ' + s.profile }), el('div', { class: 'note num', text: `${s.width}×${s.height} ${s.fps.toFixed(0)}fps ${(s.bitrateKbps / 1000).toFixed(1)}Mbit/s RTT ${s.rttMs ?? '–'}ms ${t('stream.loss')} ${s.lossPct.toFixed(1)}% ${s.qualityLimitation || ''}` }))));
  });
}

function tabDisplay(body) {
  const ov = (k, key) => toggleField(body, t(key), () => prefs[k], v => { prefs[k] = v; savePrefs(); overlays.set(k, v); if (k === 'histogram') $('histo').classList.toggle('hidden', !v); }, () => false);
  ov('grid', 'disp.grid'); ov('safe', 'disp.safe'); ov('histogram', 'disp.histo'); ov('peaking', 'disp.peaking');
  toggleField(body, t('disp.hide'), () => prefs.clean, v => { prefs.clean = v; savePrefs(); document.body.classList.toggle('clean', v); }, () => false);
  toggleField(body, t('disp.dimPhone'), () => S.device.screenDimmed, v => run('device.dim', { enabled: v }));
  body.append(el('div', { class: 'field' }, el('button', { class: 'btn', onclick: toggleFullscreen }, icon('expand', 'sm'), t('disp.fullscreen')), el('div', { class: 'note', text: t('disp.fsHint') })));
  segField(body, t('disp.lang'), [{ v: 'hu', label: 'Magyar' }, { v: 'en', label: 'English' }], () => getLang(), v => { setLang(v); renderConn(); renderStatus(); openSheet(curTab); }, () => false);
  note(body, 'Billentyűk / keys: ←↑→↓ / WASD · Shift = lassú · R felvétel · P fotó · Space/Esc STOP · C középre · 1–8 pozíció · Shift+1–8 mentés · +/- zoom · H · G · F · M');
}

function tabDevices(body) {
  section(body, 'dev.connected');
  const list = el('div'); body.append(list);
  binds.push(() => {
    list.innerHTML = '';
    for (const c of session.clients || []) {
      const you = c.id === session.you;
      list.append(el('div', { class: 'list-row' }, el('span', { class: 'dot ' + (c.controller ? 'ok' : '') }),
        el('div', { class: 'grow' }, el('div', { text: c.name + (you ? ' (' + t('dev.you') + ')' : '') }), el('div', { class: 'note', text: t(c.role === 'obs' ? 'dev.obs' : c.controller ? 'dev.controller' : 'dev.viewer') + (c.streaming ? ' · video' : '') })),
        !you && isController ? el('button', { class: 'btn ghost', text: t('dev.kick'), onclick: () => run('session.kick', { clientId: c.id }) }) : null));
    }
  });
  const roleBtn = el('button', { class: 'btn' });
  binds.push(() => { roleBtn.textContent = isController ? t('role.release') : t('role.request'); });
  roleBtn.addEventListener('click', () => conn.send({ t: isController ? 'control.release' : 'control.request' }));
  body.append(el('div', { class: 'field' }, roleBtn));
  section(body, 'dev.paired');
  const paired = el('div'); body.append(paired);
  const loadPaired = async () => {
    if (!isController) { paired.textContent = t('err.not_controller'); return; }
    const r = await conn.cmd('auth.devices');
    paired.innerHTML = '';
    if (r.ok) for (const d of r.data.devices) paired.append(el('div', { class: 'list-row' }, el('div', { class: 'grow' }, el('div', { text: d.name }), el('div', { class: 'note', text: new Date(d.lastSeen).toLocaleString() + (d.control ? '' : ' · ' + t('dev.viewer')) })),
      el('button', { class: 'btn ghost', text: t('dev.revoke'), onclick: async () => { await run('auth.revoke', { deviceId: d.id }); loadPaired(); } })));
  };
  loadPaired();
  body.append(el('button', { class: 'btn', text: t('dev.rotatePin'), onclick: () => run('auth.rotatePin', {}, 'PIN ✓') }));
  section(body, 'dev.tools');
  body.append(el('div', { class: 'chips' },
    el('a', { class: 'chip', href: '/monitor', target: '_blank', text: t('go.monitor') }),
    el('a', { class: 'chip', href: '/tools/network', target: '_blank', text: t('go.network') }),
    el('a', { class: 'chip', href: '/tools/clock', target: '_blank', text: t('go.clock') })));
  section(body, 'dev.features');
  for (const f of S.features || []) body.append(el('div', { class: 'list-row' }, el('div', { class: 'grow' }, el('div', { text: f.id }), f.note ? el('div', { class: 'note', text: f.note }) : null),
    el('span', { class: 'badge ' + ({ implemented: 'ok', experimental: 'exp', unsupported: 'bad' }[f.status] || 'off'), text: t('feat.' + f.status) })));
}

renderPresets();
setZoomUi(1);
