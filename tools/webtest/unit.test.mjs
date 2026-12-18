// Pure-logic tests for the browser modules. Run: node --test tools/webtest/
import test from 'node:test';
import assert from 'node:assert/strict';

// Minimal browser globals for modules that touch them at import time.
globalThis.localStorage = { _m: new Map(), getItem(k) { return this._m.has(k) ? this._m.get(k) : null; }, setItem(k, v) { this._m.set(k, String(v)); }, removeItem(k) { this._m.delete(k); } };
Object.defineProperty(globalThis, 'navigator', { value: { language: 'hu-HU', userAgent: 'node' }, configurable: true });
globalThis.document = { documentElement: { lang: 'hu' }, querySelectorAll: () => [] };

const web = new URL('../../remote/src/main/resources/web/static/js/', import.meta.url);
const { DICT, t, setLang } = await import(new URL('i18n.js', web));
const { stickVector } = await import(new URL('joystick.js', web));
const { enableOpusStereo, noSignalView } = await import(new URL('rtc.js', web));

test('hu and en dictionaries have identical keys', () => {
  const hu = Object.keys(DICT.hu).sort(), en = Object.keys(DICT.en).sort();
  assert.deepEqual(hu.filter(k => !DICT.en[k]), [], 'missing in en');
  assert.deepEqual(en.filter(k => !DICT.hu[k]), [], 'missing in hu');
  for (const k of hu) { assert.ok(DICT.hu[k].length > 0, 'empty hu ' + k); assert.ok(DICT.en[k].length > 0, 'empty en ' + k); }
});

test('every data-i18n key used in the HTML exists', async () => {
  const fs = await import('node:fs');
  const dirs = [new URL('../../remote/src/main/resources/web/', import.meta.url), new URL('../../obs/src/main/resources/web-obs/', import.meta.url)];
  const missing = [];
  for (const d of dirs) for (const f of fs.readdirSync(d).filter(f => f.endsWith('.html'))) {
    const html = fs.readFileSync(new URL(f, d), 'utf8');
    for (const m of html.matchAll(/data-i18n(?:-title|-ph)?="([^"]+)"/g)) if (!DICT.hu[m[1]]) missing.push(f + ':' + m[1]);
  }
  assert.deepEqual(missing, []);
});

test('every t() key used in the JS exists', async () => {
  const fs = await import('node:fs');
  const missing = [];
  for (const f of fs.readdirSync(web).filter(f => f.endsWith('.js'))) {
    const src = fs.readFileSync(new URL(f, web), 'utf8');
    for (const m of src.matchAll(/\bt\('([a-zA-Z0-9_.]*[a-zA-Z0-9_])'[,)]/g)) if (!DICT.hu[m[1]]) missing.push(f + ':' + m[1]);
  }
  assert.deepEqual(missing, []);
});

test('t() switches language and interpolates', () => {
  setLang('en');
  assert.equal(t('common.cancel'), 'Cancel');
  setLang('hu');
  assert.equal(t('common.cancel'), 'Mégse');
  assert.equal(t('no.such.key'), 'no.such.key');
});

test('stickVector normalises, clamps and flips Y', () => {
  assert.deepEqual(stickVector(0, 0, 100), { x: 0, y: 0 });
  assert.deepEqual(stickVector(50, 0, 100), { x: 0.5, y: 0 });
  assert.deepEqual(stickVector(0, -100, 100), { x: 0, y: 1 });
  const v = stickVector(300, 400, 100);
  assert.ok(Math.abs(Math.hypot(v.x, v.y) - 1) < 0.002);
  assert.deepEqual(stickVector(10, 10, 0), { x: 0, y: 0 });
});

test('enableOpusStereo adds stereo params once', () => {
  const sdp = 'v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=rtpmap:111 opus/48000/2\r\na=fmtp:111 minptime=10;useinbandfec=1\r\n';
  const out = enableOpusStereo(sdp);
  assert.match(out, /a=fmtp:111 minptime=10;useinbandfec=1;stereo=1;sprop-stereo=1;maxaveragebitrate=128000/);
  assert.equal(enableOpusStereo(out), out);
  assert.equal(enableOpusStereo('v=0\r\n'), 'v=0\r\n');
});

test('no-signal overlay follows the picture, not the event order', () => {
  // Safari: audio data first, then "connected" while no video frame is decoded yet → overlay stays…
  assert.deepEqual(noSignalView('connected', 0), { show: true, connecting: true });
  // …and disappears as soon as a frame exists, whatever event comes next
  assert.deepEqual(noSignalView('connected', 1920), { show: false, connecting: false });
  assert.equal(noSignalView('new', 1080).show, false);
  // a dropped connection shows it again even though the last frame is still on screen
  assert.deepEqual(noSignalView('disconnected', 1920), { show: true, connecting: false });
  assert.equal(noSignalView('failed', 1920).show, true);
  assert.deepEqual(noSignalView('requesting', 0), { show: true, connecting: true });
});
