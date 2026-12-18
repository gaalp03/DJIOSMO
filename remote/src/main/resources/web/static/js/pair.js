import { t, applyI18n, setLang, getLang } from './i18n.js';
import { store, api, deviceKind, el } from './api.js';

const $ = (id) => document.getElementById(id);
applyI18n();
const params = new URLSearchParams(location.search);
const next = params.get('next');
let pin = '';

function show(view) { for (const v of ['pairView', 'busyView', 'pairedView']) $(v).classList.toggle('hidden', v !== view); }

function renderLang() { document.querySelectorAll('[data-lang]').forEach(b => b.classList.toggle('on', b.dataset.lang === getLang())); }
document.querySelectorAll('[data-lang]').forEach(b => b.addEventListener('click', () => { setLang(b.dataset.lang); renderLang(); renderPin(); }));
renderLang();

$('devName').value = store.get('deviceName', deviceKind() + ' ' + Math.random().toString(36).slice(2, 5).toUpperCase());

function renderPin() {
  const d = $('pinDisplay'); d.innerHTML = '';
  for (let i = 0; i < 6; i++) d.append(el('span', { class: i < pin.length ? 'f' : '', text: pin[i] ? '•' : '' }));
}
function buildKeypad() {
  const k = $('keypad');
  const keys = ['1', '2', '3', '4', '5', '6', '7', '8', '9', '', '0', '⌫'];
  for (const key of keys) {
    const b = el('button', { text: key, 'aria-label': key === '⌫' ? 'Törlés' : key });
    if (!key) b.style.visibility = 'hidden';
    b.addEventListener('click', () => press(key));
    k.append(b);
  }
  addEventListener('keydown', (e) => { if (/^[0-9]$/.test(e.key)) press(e.key); else if (e.key === 'Backspace') press('⌫'); });
}
function press(key) {
  $('pairErr').textContent = '';
  if (key === '⌫') pin = pin.slice(0, -1);
  else if (/^[0-9]$/.test(key) && pin.length < 6) pin += key;
  renderPin();
  if (pin.length === 6) pair({ pin });
}

async function pair(body) {
  store.set('deviceName', $('devName').value || deviceKind());
  show('busyView');
  try {
    const r = await fetch('/api/pair', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(Object.assign({ name: $('devName').value || deviceKind() }, body)) });
    const j = await r.json();
    if (r.ok && j.token) {
      store.token = j.token;
      history.replaceState(null, '', location.pathname + location.search);
      const control = (j.grants || []).includes('control');
      location.replace(next || (control ? '/control' : '/monitor'));
      return;
    }
    pin = ''; renderPin(); show('pairView');
    $('pairErr').textContent = j.error === 'locked' ? t('pair.locked', { s: j.retryAfter }) : t('pair.bad_code');
  } catch {
    pin = ''; renderPin(); show('pairView');
    $('pairErr').textContent = t('pair.network');
  }
}

async function init() {
  buildKeypad(); renderPin();
  const hash = new URLSearchParams(location.hash.slice(1));
  const secret = hash.get('k');
  if (secret) { await pair({ secret }); return; }
  if (store.token) {
    try {
      const r = await api('/api/session');
      if (r.ok) {
        const j = await r.json();
        if (next) { location.replace(next); return; }
        $('goControl').classList.toggle('hidden', !(j.grants || []).includes('control'));
        show('pairedView'); return;
      }
      if (r.status === 401) store.token = null;
    } catch { $('pairErr').textContent = t('pair.network'); }
  }
  show('pairView');
}
$('forget').addEventListener('click', async () => { try { await api('/api/logout', { method: 'POST' }); } catch {} store.token = null; show('pairView'); });
init();
