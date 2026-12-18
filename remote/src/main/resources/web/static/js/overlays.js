// Viewfinder overlays drawn on a canvas above the video: grid, safe areas, focus peaking,
// tracking boxes; plus a small histogram canvas. Everything is computed in the browser from the
// received video, so the phone does no extra work (and the OBS output never shows it).

export function contentRect(video, box) {
  const vw = video.videoWidth || 16, vh = video.videoHeight || 9;
  const bw = box.width, bh = box.height;
  const scale = Math.min(bw / vw, bh / vh);
  const w = vw * scale, h = vh * scale;
  return { x: (bw - w) / 2, y: (bh - h) / 2, w, h };
}

export class Overlays {
  constructor(video, canvas, histoCanvas) {
    this.video = video; this.canvas = canvas; this.histo = histoCanvas;
    this.ctx = canvas.getContext('2d');
    this.opts = { grid: false, safe: false, peaking: false, histogram: false };
    this.boxes = []; this.subject = null;
    this.work = document.createElement('canvas');
    this.wctx = this.work.getContext('2d', { willReadFrequently: true });
    this.peakCanvas = document.createElement('canvas');
    this.peakData = null;
    this._lastAnalysis = 0;
    this._raf = 0;
    this._loop = this._loop.bind(this);
    this._raf = requestAnimationFrame(this._loop);
  }

  set(k, v) { this.opts[k] = v; if (k === 'peaking' && !v) this.peakData = null; }

  setTracking(boxes, subject) { this.boxes = boxes || []; this.subject = subject || null; }

  _loop(ts) {
    this._raf = requestAnimationFrame(this._loop);
    const c = this.canvas, dpr = Math.min(window.devicePixelRatio || 1, 2);
    const W = Math.round(c.clientWidth * dpr), H = Math.round(c.clientHeight * dpr);
    if (c.width !== W || c.height !== H) { c.width = W; c.height = H; }
    const ctx = this.ctx;
    ctx.clearRect(0, 0, W, H);
    if (!this.video.videoWidth) return;
    const r = contentRect(this.video, { width: W, height: H });
    if ((this.opts.peaking || this.opts.histogram) && ts - this._lastAnalysis > 200) { this._lastAnalysis = ts; this._analyse(); }
    if (this.opts.peaking && this.peakData) {
      ctx.imageSmoothingEnabled = false;
      ctx.drawImage(this.peakCanvas, r.x, r.y, r.w, r.h);
    }
    ctx.lineWidth = Math.max(1, dpr);
    if (this.opts.grid) {
      ctx.strokeStyle = 'rgba(255,255,255,0.33)';
      ctx.beginPath();
      for (const f of [1 / 3, 2 / 3]) {
        ctx.moveTo(r.x + r.w * f, r.y); ctx.lineTo(r.x + r.w * f, r.y + r.h);
        ctx.moveTo(r.x, r.y + r.h * f); ctx.lineTo(r.x + r.w, r.y + r.h * f);
      }
      ctx.stroke();
      ctx.strokeStyle = 'rgba(255,255,255,0.5)';
      const cx = r.x + r.w / 2, cy = r.y + r.h / 2, s = 9 * dpr;
      ctx.beginPath(); ctx.moveTo(cx - s, cy); ctx.lineTo(cx + s, cy); ctx.moveTo(cx, cy - s); ctx.lineTo(cx, cy + s); ctx.stroke();
    }
    if (this.opts.safe) {
      ctx.setLineDash([6 * dpr, 6 * dpr]);
      for (const [f, a] of [[0.9, 0.45], [0.8, 0.3]]) {
        ctx.strokeStyle = `rgba(255,204,0,${a})`;
        ctx.strokeRect(r.x + r.w * (1 - f) / 2, r.y + r.h * (1 - f) / 2, r.w * f, r.h * f);
      }
      ctx.setLineDash([]);
    }
    if (this.boxes.length || this.subject) {
      for (const b of this.boxes) {
        ctx.strokeStyle = 'rgba(255,255,255,0.45)';
        ctx.strokeRect(r.x + b.x * r.w, r.y + b.y * r.h, b.w * r.w, b.h * r.h);
      }
      if (this.subject) {
        const b = this.subject;
        ctx.strokeStyle = '#33b5ff'; ctx.lineWidth = 2.5 * dpr;
        const x = r.x + b.x * r.w, y = r.y + b.y * r.h, w = b.w * r.w, h = b.h * r.h, k = Math.min(w, h) * 0.25;
        ctx.beginPath();
        ctx.moveTo(x, y + k); ctx.lineTo(x, y); ctx.lineTo(x + k, y);
        ctx.moveTo(x + w - k, y); ctx.lineTo(x + w, y); ctx.lineTo(x + w, y + k);
        ctx.moveTo(x + w, y + h - k); ctx.lineTo(x + w, y + h); ctx.lineTo(x + w - k, y + h);
        ctx.moveTo(x + k, y + h); ctx.lineTo(x, y + h); ctx.lineTo(x, y + h - k);
        ctx.stroke();
      }
    }
  }

  _analyse() {
    const v = this.video;
    const aw = 320, ah = Math.max(2, Math.round(320 * v.videoHeight / v.videoWidth));
    if (this.work.width !== aw || this.work.height !== ah) { this.work.width = aw; this.work.height = ah; }
    let img;
    try { this.wctx.drawImage(v, 0, 0, aw, ah); img = this.wctx.getImageData(0, 0, aw, ah); } catch { return; }
    const d = img.data, n = aw * ah;
    const lum = new Float32Array(n);
    const hist = new Uint32Array(64);
    for (let i = 0, p = 0; i < n; i++, p += 4) {
      const y = 0.2126 * d[p] + 0.7152 * d[p + 1] + 0.0722 * d[p + 2];
      lum[i] = y; hist[Math.min(63, y >> 2)]++;
    }
    if (this.opts.histogram && this.histo) drawHistogram(this.histo, hist);
    if (this.opts.peaking) {
      if (this.peakCanvas.width !== aw || this.peakCanvas.height !== ah) { this.peakCanvas.width = aw; this.peakCanvas.height = ah; }
      const pctx = this.peakCanvas.getContext('2d');
      const out = pctx.createImageData(aw, ah);
      const o = out.data;
      // Sobel magnitude, adaptive threshold
      let sum = 0; const mag = new Float32Array(n);
      for (let y = 1; y < ah - 1; y++) for (let x = 1; x < aw - 1; x++) {
        const i = y * aw + x;
        const gx = -lum[i - aw - 1] - 2 * lum[i - 1] - lum[i + aw - 1] + lum[i - aw + 1] + 2 * lum[i + 1] + lum[i + aw + 1];
        const gy = -lum[i - aw - 1] - 2 * lum[i - aw] - lum[i - aw + 1] + lum[i + aw - 1] + 2 * lum[i + aw] + lum[i + aw + 1];
        const m = Math.abs(gx) + Math.abs(gy); mag[i] = m; sum += m;
      }
      const thr = Math.max(90, (sum / n) * 4.5);
      for (let i = 0; i < n; i++) if (mag[i] > thr) { const p = i * 4; o[p] = 255; o[p + 1] = 40; o[p + 2] = 80; o[p + 3] = 235; }
      pctx.putImageData(out, 0, 0);
      this.peakData = true;
    }
  }
}

export function drawHistogram(canvas, hist) {
  const dpr = Math.min(window.devicePixelRatio || 1, 2);
  const W = Math.round(canvas.clientWidth * dpr), H = Math.round(canvas.clientHeight * dpr);
  if (!W || !H) return;
  if (canvas.width !== W || canvas.height !== H) { canvas.width = W; canvas.height = H; }
  const ctx = canvas.getContext('2d');
  ctx.clearRect(0, 0, W, H);
  let max = 1; for (let i = 1; i < hist.length - 1; i++) max = Math.max(max, hist[i]);
  const pad = 6 * dpr, w = W - pad * 2, h = H - pad * 2;
  ctx.beginPath(); ctx.moveTo(pad, pad + h);
  for (let i = 0; i < hist.length; i++) ctx.lineTo(pad + (i / (hist.length - 1)) * w, pad + h - Math.min(1, hist[i] / max) * h);
  ctx.lineTo(pad + w, pad + h); ctx.closePath();
  ctx.fillStyle = 'rgba(255,255,255,0.55)'; ctx.fill();
  // clipping warnings
  if (hist[63] > max * 0.6) { ctx.fillStyle = '#ff453a'; ctx.fillRect(W - pad - 3 * dpr, pad, 3 * dpr, h); }
  if (hist[0] > max * 0.6) { ctx.fillStyle = '#33b5ff'; ctx.fillRect(pad, pad, 3 * dpr, h); }
}
