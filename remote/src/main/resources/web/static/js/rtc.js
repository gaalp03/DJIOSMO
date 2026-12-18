// WebRTC receiver: the phone sends the offer, the browser answers. Collects stats for the UI.
export class RtcReceiver extends EventTarget {
  /**
   * @param {object} o
   * @param {import('./api.js').Connection} o.conn
   * @param {HTMLVideoElement} o.video
   * @param {string} [o.profile]
   * @param {number} [o.audioDelayMs]   route audio through a WebAudio delay (OBS sync)
   * @param {boolean} [o.lowLatency]    ask the browser for minimal jitter buffering
   */
  constructor(o) {
    super();
    this.o = Object.assign({ profile: null, audioDelayMs: 0, lowLatency: true }, o);
    this.pc = null; this.dc = null; this.stream = null;
    this.pendingIce = [];
    this.stats = {};
    this._prev = null;
    this._statsTimer = null;
    this._restartTimer = null;
    this.active = false;
    this.audioCtx = null;
    this._onMsg = (e) => this._handle(e.detail);
    this.o.conn.addEventListener('message', this._onMsg);
  }

  start(profile) {
    if (profile) this.o.profile = profile;
    this.active = true;
    this._closePc();
    this.o.conn.send({ t: 'rtc.request', profile: this.o.profile || undefined });
    this._emit('state', 'requesting');
    clearTimeout(this._restartTimer);
    this._restartTimer = setTimeout(() => { if (this.active && (!this.pc || this.pc.connectionState !== 'connected')) this.start(); }, 9000);
  }

  stop() { this.active = false; clearTimeout(this._restartTimer); this.o.conn.send({ t: 'rtc.stop' }); this._closePc(); }

  setProfile(p) { this.o.profile = p; this.o.conn.send({ t: 'rtc.profile', profile: p }); }

  sendData(obj) { if (this.dc && this.dc.readyState === 'open') { this.dc.send(JSON.stringify(obj)); return true; } return false; }

  destroy() { this.stop(); this.o.conn.removeEventListener('message', this._onMsg); }

  _emit(type, detail) { this.dispatchEvent(new CustomEvent(type, { detail })); }

  _closePc() {
    clearInterval(this._statsTimer);
    if (this.dc) { try { this.dc.close(); } catch {} this.dc = null; }
    if (this.pc) { try { this.pc.close(); } catch {} this.pc = null; }
    this.pendingIce = [];
    this._prev = null;
  }

  async _handle(m) {
    if (!this.active) return;
    if (m.t === 'rtc.offer') await this._onOffer(m.sdp);
    else if (m.t === 'rtc.ice') {
      const c = { candidate: m.candidate, sdpMid: m.sdpMid, sdpMLineIndex: m.sdpMLineIndex };
      if (this.pc && this.pc.remoteDescription) { try { await this.pc.addIceCandidate(c); } catch {} } else this.pendingIce.push(c);
    } else if (m.t === 'rtc.error') this._emit('error', m.reason);
    else if (m.t === 'welcome' && this.active) this.start(); // server restarted the socket: renegotiate
  }

  async _onOffer(sdp) {
    this._closePc();
    const pc = new RTCPeerConnection({ iceServers: [], bundlePolicy: 'max-bundle', rtcpMuxPolicy: 'require' });
    this.pc = pc;
    pc.ontrack = (ev) => {
      if (this.o.lowLatency) {
        try { if ('jitterBufferTarget' in ev.receiver) ev.receiver.jitterBufferTarget = 0; } catch {}
        try { if ('playoutDelayHint' in ev.receiver) ev.receiver.playoutDelayHint = 0; } catch {}
      }
      if (!this.stream) this.stream = new MediaStream();
      // replace old tracks of the same kind
      for (const tr of this.stream.getTracks()) if (tr.kind === ev.track.kind) this.stream.removeTrack(tr);
      this.stream.addTrack(ev.track);
      this._attach();
    };
    pc.ondatachannel = (ev) => { this.dc = ev.channel; this.dc.onopen = () => this._emit('dc', 'open'); this.dc.onclose = () => this._emit('dc', 'closed'); this.dc.onmessage = (e) => { try { this._emit('data', JSON.parse(e.data)); } catch {} }; };
    pc.onicecandidate = (ev) => {
      if (ev.candidate && ev.candidate.candidate) this.o.conn.send({ t: 'rtc.ice', candidate: ev.candidate.candidate, sdpMid: ev.candidate.sdpMid, sdpMLineIndex: ev.candidate.sdpMLineIndex });
    };
    pc.onconnectionstatechange = () => {
      const s = pc.connectionState;
      this._emit('state', s);
      if (s === 'connected') clearTimeout(this._restartTimer);
      if ((s === 'failed' || s === 'disconnected') && this.active) {
        clearTimeout(this._restartTimer);
        this._restartTimer = setTimeout(() => { if (this.active && this.pc === pc && pc.connectionState !== 'connected') this.start(); }, s === 'failed' ? 300 : 3000);
      }
    };
    try {
      await pc.setRemoteDescription({ type: 'offer', sdp });
      for (const c of this.pendingIce) { try { await pc.addIceCandidate(c); } catch {} }
      this.pendingIce = [];
      const answer = await pc.createAnswer();
      answer.sdp = enableOpusStereo(answer.sdp);
      await pc.setLocalDescription(answer);
      this.o.conn.send({ t: 'rtc.answer', sdp: pc.localDescription.sdp });
      this._statsTimer = setInterval(() => this._collect(), 1000);
    } catch (e) {
      this._emit('error', String(e));
    }
  }

  _attach() {
    const v = this.o.video;
    if (this.o.audioDelayMs > 0 && this.stream.getAudioTracks().length) {
      v.muted = true;
      v.srcObject = new MediaStream(this.stream.getVideoTracks());
      this._setupDelayedAudio();
    } else if (v.srcObject !== this.stream) {
      v.srcObject = this.stream;
    }
    const p = v.play(); if (p && p.catch) p.catch(() => this._emit('autoplay', 'blocked'));
  }

  _setupDelayedAudio() {
    try {
      const track = this.stream.getAudioTracks()[0];
      const ms = new MediaStream([track]);
      // Chrome only feeds remote WebRTC audio into WebAudio when it is also attached to an element.
      if (!this._sink) { this._sink = new Audio(); this._sink.muted = true; }
      this._sink.srcObject = ms; this._sink.play().catch(() => {});
      if (!this.audioCtx) this.audioCtx = new (window.AudioContext || window.webkitAudioContext)();
      if (this._src) try { this._src.disconnect(); } catch {}
      this._src = this.audioCtx.createMediaStreamSource(ms);
      const delay = this.audioCtx.createDelay(5);
      delay.delayTime.value = Math.min(5, this.o.audioDelayMs / 1000);
      this._src.connect(delay).connect(this.audioCtx.destination);
      this.audioCtx.resume().catch(() => {});
    } catch (e) { this._emit('error', 'audio-delay: ' + e); }
  }

  async _collect() {
    const pc = this.pc; if (!pc) return;
    let rep; try { rep = await pc.getStats(); } catch { return; }
    const now = performance.now();
    const s = { ts: now };
    rep.forEach(r => {
      if (r.type === 'inbound-rtp' && r.kind === 'video') {
        s.bytes = r.bytesReceived; s.packets = r.packetsReceived; s.lost = r.packetsLost; s.frames = r.framesDecoded;
        s.fps = r.framesPerSecond; s.width = r.frameWidth; s.height = r.frameHeight; s.freezes = r.freezeCount;
        s.jbDelay = r.jitterBufferDelay; s.jbEmitted = r.jitterBufferEmittedCount; s.decodeTime = r.totalDecodeTime; s.jitter = r.jitter;
        s.codecId = r.codecId; s.dropped = r.framesDropped;
      } else if (r.type === 'candidate-pair' && (r.nominated || r.selected) && r.state === 'succeeded') {
        if (typeof r.currentRoundTripTime === 'number') s.rtt = r.currentRoundTripTime * 1000;
      } else if (r.type === 'inbound-rtp' && r.kind === 'audio') {
        s.audioLevel = r.audioLevel;
      }
    });
    if (s.codecId) { const c = rep.get(s.codecId); if (c) s.codec = (c.mimeType || '').split('/')[1]; }
    const p = this._prev;
    const out = { fps: s.fps || 0, width: s.width || 0, height: s.height || 0, rtt: s.rtt, codec: s.codec, freezes: s.freezes || 0, frames: s.frames || 0 };
    if (p) {
      const dt = (now - p.ts) / 1000;
      out.kbps = p.bytes != null && s.bytes != null ? Math.max(0, (s.bytes - p.bytes) * 8 / 1000 / dt) : 0;
      const dRecv = (s.packets || 0) - (p.packets || 0), dLost = (s.lost || 0) - (p.lost || 0);
      out.lossPct = dRecv + dLost > 0 ? Math.max(0, dLost) * 100 / (dRecv + Math.max(0, dLost)) : 0;
      const dEm = (s.jbEmitted || 0) - (p.jbEmitted || 0);
      out.jitterBufferMs = dEm > 0 ? ((s.jbDelay - p.jbDelay) / dEm) * 1000 : (this.stats.jitterBufferMs || 0);
      const dFr = (s.frames || 0) - (p.frames || 0);
      out.decodeMs = dFr > 0 ? ((s.decodeTime - p.decodeTime) / dFr) * 1000 : (this.stats.decodeMs || 0);
      if (!out.fps && dFr > 0) out.fps = dFr / dt;
      // Estimated glass-to-glass latency: capture+encode (~1.5 frames) + network (rtt/2) + jitter buffer + decode + render (~1 frame)
      const frameMs = out.fps > 0 ? 1000 / out.fps : 33;
      out.estLatencyMs = Math.round(frameMs * 2.5 + (out.rtt || 0) / 2 + out.jitterBufferMs + out.decodeMs);
      out.quality = (out.lossPct > 5 || (out.rtt || 0) > 150 || out.fps < 12) ? 'poor' : (out.lossPct > 1 || (out.rtt || 0) > 60 || out.fps < 24) ? 'fair' : 'good';
    }
    this._prev = s;
    this.stats = out;
    this._emit('stats', out);
  }
}

/** Ask for stereo Opus at a music-friendly bitrate (the phone sends stereo when the answer allows it). */
export function enableOpusStereo(sdp) {
  const m = sdp.match(/a=rtpmap:(\d+) opus\/48000\/2/i);
  if (!m) return sdp;
  const pt = m[1];
  const re = new RegExp('a=fmtp:' + pt + ' ([^\\r\\n]*)');
  if (re.test(sdp)) {
    return sdp.replace(re, (full, params) => {
      let p = params;
      if (!/stereo=/.test(p)) p += ';stereo=1';
      if (!/sprop-stereo=/.test(p)) p += ';sprop-stereo=1';
      if (!/maxaveragebitrate=/.test(p)) p += ';maxaveragebitrate=128000';
      return 'a=fmtp:' + pt + ' ' + p;
    });
  }
  return sdp.replace(m[0], m[0] + '\r\na=fmtp:' + pt + ' stereo=1;sprop-stereo=1;maxaveragebitrate=128000');
}

/**
 * Whether the "no video signal" overlay shows. It follows the decoded picture, not the event order:
 * Safari can deliver the first (audio) data before the "connected" event, while no video frame exists yet.
 */
export function noSignalView(rtcState, videoWidth) {
  const live = videoWidth > 0 && !['failed', 'disconnected', 'closed'].includes(rtcState);
  return { show: !live, connecting: !live && ['new', 'requesting', 'connecting', 'connected'].includes(rtcState) };
}

/** Keeps the overlay in step with the picture: media events plus a once-a-second check (stats). */
export function bindNoSignal(rtc, video, overlay, sub, t) {
  let state = 'new', note = null;
  const render = () => {
    const v = noSignalView(state, video.videoWidth);
    overlay.classList.toggle('hidden', !v.show);
    sub.textContent = note ?? (v.connecting ? t('video.connecting') : '');
  };
  rtc.addEventListener('state', (e) => { state = e.detail; if (state === 'connected') note = null; render(); });
  rtc.addEventListener('error', (e) => { if (e.detail === 'limit') { note = t('video.limit'); render(); } });
  rtc.addEventListener('stats', render);
  for (const ev of ['loadedmetadata', 'loadeddata', 'resize', 'playing', 'emptied']) video.addEventListener(ev, render);
  render();
  return render;
}
