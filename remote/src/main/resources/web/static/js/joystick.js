// Analog touch joystick. Pure math is exported separately so it can be unit-tested in Node.

/** Converts a pointer offset (px) to a normalised vector clamped to the unit circle. y is up-positive. */
export function stickVector(dx, dy, radius) {
  if (radius <= 0) return { x: 0, y: 0 };
  let x = dx / radius, y = -dy / radius;
  const m = Math.hypot(x, y);
  if (m > 1) { x /= m; y /= m; }
  return { x: round3(x), y: round3(y) };
}

function round3(v) { return Math.round(v * 1000) / 1000 + 0; } // + 0 turns -0 into 0

export class Joystick {
  /**
   * @param {HTMLElement} zone   element containing .joy-base and .joy-knob
   * @param {(x:number,y:number,active:boolean)=>void} onChange
   */
  constructor(zone, onChange) {
    this.zone = zone; this.onChange = onChange;
    this.knob = zone.querySelector('.joy-knob');
    this.pointerId = null; this.x = 0; this.y = 0; this.enabled = true;
    zone.addEventListener('pointerdown', e => this._down(e));
    zone.addEventListener('pointermove', e => this._move(e));
    const up = e => this._up(e);
    zone.addEventListener('pointerup', up);
    zone.addEventListener('pointercancel', up);
    zone.addEventListener('lostpointercapture', up);
  }

  setEnabled(v) { this.enabled = v; this.zone.classList.toggle('disabled', !v); if (!v) this.release(); }

  _geom() { const r = this.zone.getBoundingClientRect(); return { cx: r.left + r.width / 2, cy: r.top + r.height / 2, radius: r.width / 2 - 30 }; }

  _down(e) {
    if (!this.enabled || this.pointerId !== null) return;
    this.pointerId = e.pointerId;
    try { this.zone.setPointerCapture(e.pointerId); } catch {}
    this.zone.classList.add('active');
    if (navigator.vibrate) try { navigator.vibrate(8); } catch {}
    this._move(e);
    e.preventDefault();
  }

  _move(e) {
    if (e.pointerId !== this.pointerId) return;
    const g = this._geom();
    const v = stickVector(e.clientX - g.cx, e.clientY - g.cy, g.radius);
    this._set(v.x, v.y, true);
    this.knob.style.transform = `translate(${v.x * g.radius}px, ${-v.y * g.radius}px)`;
    e.preventDefault();
  }

  _up(e) { if (e.pointerId !== this.pointerId) return; this.release(); }

  /** Programmatic release (also used on blur / disconnect). */
  release() {
    this.pointerId = null;
    this.zone.classList.remove('active');
    this.knob.style.transform = 'translate(0px, 0px)';
    this._set(0, 0, false);
  }

  _set(x, y, active) { this.x = x; this.y = y; this.onChange(x, y, active); }
}
