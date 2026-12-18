// Clean, overlay-free receiver for an OBS Browser Source.
// Query parameters (all optional except k):
//   k=<key>            OBS access key (shown in the phone app)
//   profile=quality|balanced|performance   requested stream profile (default quality)
//   audio=0            mute the page (use when audio comes from another source)
//   audioDelay=<ms>    delay audio by N ms (0..5000) for lip-sync correction
//   fit=contain|cover|fill   how the video fills the source (default contain)
//   loss=hold|black    on signal loss keep the last frame (default) or go black
//   diag=1             show a small diagnostics line (for setup only)
import { Connection } from '/static/js/api.js';
import { RtcReceiver } from '/static/js/rtc.js';

const q = new URLSearchParams(location.search);
const key = q.get('k') || '';
const profile = ['quality', 'balanced', 'performance'].includes(q.get('profile')) ? q.get('profile') : 'quality';
const audioOn = q.get('audio') !== '0';
const audioDelayMs = Math.max(0, Math.min(5000, parseInt(q.get('audioDelay') || '0', 10) || 0));
const fit = q.get('fit');
const lossMode = q.get('loss') === 'black' ? 'black' : 'hold';
const showDiag = q.get('diag') === '1';

const video = document.getElementById('v');
const diag = document.getElementById('diag');
if (fit === 'cover' || fit === 'fill') document.body.classList.add(fit);
video.muted = !audioOn;

const conn = new Connection({ pingMs: 2000, hello: () => ({ t: 'hello', role: 'obs', obsKey: key, profile, name: 'OBS' }) });
const rtc = new RtcReceiver({ conn, video, profile, audioDelayMs: audioOn ? audioDelayMs : 0, lowLatency: true });

let lastFrames = 0, lastFrameChange = performance.now();

conn.addEventListener('welcome', () => rtc.start(profile));
conn.addEventListener('state', (e) => { if (e.detail !== 'open') setLost(true); });
let last = {};
rtc.addEventListener('stats', (e) => {
  last = e.detail;
  const frames = last.frames || 0;
  if (frames !== lastFrames) { lastFrames = frames; lastFrameChange = performance.now(); }
});
let rtcError = '';
rtc.addEventListener('error', (e) => { rtcError = String(e.detail || ''); });

function renderDiag() {
  if (!showDiag) return;
  const s = last;
  diag.hidden = false;
  diag.textContent = [
    'Lumaia OBS  ' + (conn.state === 'open' ? 'WS ok' : 'WS ' + conn.state) + (rtcError ? '  rtc: ' + rtcError : ''),
    (s.width ? s.width + 'x' + s.height : '–') + '  ' + (s.fps ? s.fps.toFixed(0) : '0') + ' fps  ' + ((s.kbps || 0) / 1000).toFixed(1) + ' Mbit/s  ' + (s.codec || ''),
    'loss ' + (s.lossPct != null ? s.lossPct.toFixed(1) : '–') + '%  jb ' + (s.jitterBufferMs != null ? s.jitterBufferMs.toFixed(0) : '–') + ' ms  ~' + (s.estLatencyMs || '–') + ' ms',
    'audio ' + (audioOn ? (audioDelayMs ? 'delay ' + audioDelayMs + ' ms' : 'on') : 'off') + '  profile ' + profile
  ].join('\n');
}

// No decoded frames for 2.5 s → treat as signal loss. "hold" keeps the last frame, "black" blanks it.
setInterval(() => {
  const stale = performance.now() - lastFrameChange > 2500;
  setLost(stale || conn.state !== 'open');
  renderDiag();
}, 500);

function setLost(lost) { document.body.classList.toggle('blank', lost && lossMode === 'black'); }

// Some hosts block autoplay with sound: retry muted-first, then unmute on the next opportunity.
rtc.addEventListener('autoplay', () => {
  if (!audioOn) return;
  video.muted = true; video.play().catch(() => {});
  const unmute = () => { video.muted = false; video.play().catch(() => {}); window.removeEventListener('pointerdown', unmute); };
  window.addEventListener('pointerdown', unmute);
  setTimeout(unmute, 1500);
});

if (!key) { diag.hidden = false; diag.textContent = 'Lumaia OBS: hiányzó kulcs (k=…) / missing key'; }
else conn.connect();
