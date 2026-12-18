import { applyI18n } from './i18n.js';
applyI18n();
const sec = document.getElementById('sec'), ms = document.getElementById('ms'), bar = document.getElementById('bar');
for (let i = 0; i < 10; i++) bar.append(document.createElement('i'));
const cells = Array.from(bar.children);
function frame() {
  const now = Date.now();
  const d = new Date(now);
  sec.textContent = String(d.getMinutes()).padStart(2, '0') + ':' + String(d.getSeconds()).padStart(2, '0');
  ms.textContent = String(now % 1000).padStart(3, '0');
  const k = Math.floor((now % 1000) / 100);
  cells.forEach((c, i) => c.classList.toggle('on', i === k));
  requestAnimationFrame(frame);
}
frame();
