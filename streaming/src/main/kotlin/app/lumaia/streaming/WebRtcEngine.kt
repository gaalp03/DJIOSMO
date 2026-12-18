package app.lumaia.streaming

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaRecorder
import android.util.Log
import app.lumaia.camera.AudioEngine
import app.lumaia.core.api.RtcBackend
import app.lumaia.core.api.RtcSession
import app.lumaia.core.api.RtcSessionListener
import app.lumaia.core.geometry.Eptz
import app.lumaia.core.geometry.TextureTransform
import app.lumaia.core.model.EptzState
import app.lumaia.core.model.StreamSessionStats
import app.lumaia.core.protocol.ClientIdentity
import app.lumaia.core.protocol.IceCandidateDto
import app.lumaia.core.protocol.StreamProfile
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.CapturerObserver
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RTCStatsReport
import org.webrtc.RtpCapabilities
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.TextureBufferImpl
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule

/**
 * Receives sampled, downscaled frames for on-device analysis (tracking). [wantsFrame] is asked on
 * the camera thread before any copy is made, so a busy or disabled analyser costs nothing.
 */
interface AnalysisSink {
    fun wantsFrame(): Boolean = true
    /** [bitmap] is sensor-oriented; [rotation] is the clockwise upright rotation; [arrivalMs] elapsedRealtime. */
    fun onAnalysisFrame(bitmap: Bitmap, rotation: Int, arrivalMs: Long)
}

/** Sensor orientation (degrees) and facing of the active lens. */
data class LensOrientation(val sensor: Int, val front: Boolean)

/**
 * Camera texture transform as found at runtime. [osRotated]: the framework's transform swapped the axes
 * (it contained a 90°/270° turn). [residualSwap]: the transform actually used still swaps axes (should
 * be false). [corrected]: the framework transform was undone.
 */
data class TextureDiag(val sensor: Int, val front: Boolean, val osRotated: Boolean, val residualSwap: Boolean, val corrected: Boolean)

/**
 * WebRTC sender: one camera video source shared by up to [maxSessions] browser peers, each with
 * its own encoder settings (profile), plus an unreliable data channel for joystick input.
 * LAN only – no STUN/TURN servers, no internet.
 */
class WebRtcEngine(
    private val context: Context,
    private val audioEngine: AudioEngine?,
    val maxSessions: Int = 4,
) : RtcBackend {
    val eglBase: EglBase = EglBase.create()
    private val injector = AudioInjector()
    private val worker = Executors.newSingleThreadScheduledExecutor { Thread(it, "lumaia-rtc") }
    private val factory: PeerConnectionFactory
    private val adm: JavaAudioDeviceModule
    private val helper: SurfaceTextureHelper
    private val videoSource: VideoSource
    val videoTrack: VideoTrack
    private val audioSource: AudioSource
    private val audioTrack: AudioTrack
    private val observer: CapturerObserver
    private val sessions = ConcurrentHashMap<String, Session>()

    /** Called for every frame to get the clockwise rotation viewers must apply. */
    @Volatile var rotationProvider: () -> Int = { 0 }
    /** Sensor orientation and facing of the active lens (see [upright]). */
    @Volatile var lensProvider: () -> LensOrientation = { LensOrientation(90, false) }
    @Volatile var eptz: EptzState = EptzState()
    @Volatile var analysisSink: AnalysisSink? = null
    @Volatile var analysisIntervalMs = 66L
    /** Long side of the analysis frames: room for region-of-interest detection of distant subjects. */
    @Volatile var analysisLongSide = 640
    private val analysisExec = Executors.newSingleThreadExecutor { Thread(it, "lumaia-analysis").apply { priority = Thread.NORM_PRIORITY - 1 } }
    private val analysisBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile var userMaxKbps = 8000
        set(v) { field = v.coerceIn(1000, 25000); worker.execute { sessions.values.forEach { it.applyProfile() } } }
    @Volatile var defaultProfile = StreamProfile.BALANCED

    private val _stats = MutableStateFlow<List<StreamSessionStats>>(emptyList())
    val stats: StateFlow<List<StreamSessionStats>> = _stats
    private val _frameFps = MutableStateFlow(0f)
    val frameFps: StateFlow<Float> = _frameFps
    private val _texture = MutableStateFlow<TextureDiag?>(null)
    /** What [upright] found in the camera texture transform (shown in Settings → Display for on-device checks). */
    val texture: StateFlow<TextureDiag?> = _texture

    val captureWidth = 1920
    val captureHeight = 1080
    val surfaceTexture: SurfaceTexture get() = helper.surfaceTexture

    init {
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
            .setFieldTrials("WebRTC-Video-MinVideoBitrate/Enabled,br:300/")
            .createInitializationOptions())
        adm = JavaAudioDeviceModule.builder(context.applicationContext)
            .setUseStereoInput(true)
            .setUseHardwareAcousticEchoCanceler(false)
            .setUseHardwareNoiseSuppressor(false)
            .setAudioSource(MediaRecorder.AudioSource.MIC)
            .setAudioRecordDataCallback(injector)
            .createAudioDeviceModule()
        factory = PeerConnectionFactory.builder()
            .setAudioDeviceModule(adm)
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
            .createPeerConnectionFactory()
        helper = SurfaceTextureHelper.create("lumaia-capture", eglBase.eglBaseContext)
        helper.setTextureSize(captureWidth, captureHeight)
        videoSource = factory.createVideoSource(false)
        observer = videoSource.capturerObserver
        videoTrack = factory.createVideoTrack("lumaia-video", videoSource)
        val ac = MediaConstraints().apply {
            for (k in listOf("googEchoCancellation", "googAutoGainControl", "googNoiseSuppression", "googHighpassFilter"))
                mandatory += MediaConstraints.KeyValuePair(k, "false")
        }
        audioSource = factory.createAudioSource(ac)
        audioTrack = factory.createAudioTrack("lumaia-audio", audioSource)
        audioEngine?.addSink(injector)
        observer.onCapturerStarted(true)
        helper.startListening(::onCameraFrame)
        videoSource.adaptOutputFormat(captureWidth, captureHeight, 30)
        worker.scheduleWithFixedDelay({ runCatching { collectStats() } }, 1000, 1000, TimeUnit.MILLISECONDS)
    }

    // ------------------------------------------------------------------ capture pipeline

    private var lastAnalysis = 0L
    private var fpsCount = 0
    private var fpsStart = 0L

    /**
     * Camera2 → SurfaceTexture: the camera framework puts the sensor orientation (and, for the front
     * camera, a mirror) into the texture transform so a plain preview looks upright in the natural
     * orientation. We report the rotation separately in the frame metadata, so that transform must be
     * undone first – otherwise the image is rotated twice and the 16:9 buffer carries 9:16 content
     * (rotated and stretched). This mirrors what WebRTC's own Camera2Session does
     * (CameraSession.createTextureBufferWithModifiedTransformMatrix(buffer, front, -sensorOrientation)).
     * Safety net: if undoing would *introduce* an axis swap that the original matrix did not have (a
     * camera stack that applies no transform), the original buffer is used and the fact is reported.
     */
    private fun upright(raw: VideoFrame.Buffer): VideoFrame.Buffer {
        if (raw !is TextureBufferImpl) { raw.retain(); return raw }
        val lens = lensProvider()
        val undo = Matrix().apply {
            preTranslate(0.5f, 0.5f)
            if (lens.front) preScale(-1f, 1f)
            preRotate(-lens.sensor.toFloat())
            preTranslate(-0.5f, -0.5f)
        }
        val fixed = raw.applyTransformMatrix(undo, raw.width, raw.height)
        val rawSwapped = swapsAxes(raw.transformMatrix)
        val fixedSwapped = swapsAxes(fixed.transformMatrix)
        val keepRaw = !rawSwapped && fixedSwapped
        val d = TextureDiag(lens.sensor, lens.front, rawSwapped, if (keepRaw) rawSwapped else fixedSwapped, !keepRaw)
        if (_texture.value != d) { _texture.value = d; Log.i("LumaiaRtc", "camera texture transform: $d") }
        return if (keepRaw) { fixed.release(); raw.retain(); raw } else fixed
    }

    private fun swapsAxes(m: Matrix): Boolean {
        val v = FloatArray(9); m.getValues(v)
        return TextureTransform.swapsAxes(v[Matrix.MSCALE_X], v[Matrix.MSKEW_X], v[Matrix.MSKEW_Y], v[Matrix.MSCALE_Y])
    }

    private fun onCameraFrame(frame: VideoFrame) {
        val rotation = rotationProvider()
        val buf = upright(frame.buffer)
        try { deliver(buf, rotation, frame.timestampNs) } finally { buf.release() }
    }

    private fun deliver(buf: VideoFrame.Buffer, rotation: Int, timestampNs: Long) {
        val e = eptz
        val out: VideoFrame.Buffer = if (e.enabled && e.zoom > 1.01f) {
            val c = Eptz.sensorCrop(e.x, e.y, e.zoom, rotation, buf.width, buf.height)
            buf.cropAndScale(c[0], c[1], c[2], c[3], buf.width, buf.height)
        } else { buf.retain(); buf }
        val f = VideoFrame(out, rotation, timestampNs)
        observer.onFrameCaptured(f)
        f.release()

        val now = System.nanoTime()
        fpsCount++
        if (fpsStart == 0L) fpsStart = now
        if (now - fpsStart >= 1_000_000_000L) { _frameFps.value = fpsCount * 1e9f / (now - fpsStart); fpsCount = 0; fpsStart = now }

        val sink = analysisSink ?: return
        if ((now - lastAnalysis) / 1_000_000 < analysisIntervalMs) return
        if (analysisBusy.get() || !sink.wantsFrame()) return
        lastAnalysis = now
        val arrivalMs = android.os.SystemClock.elapsedRealtime()
        // aspect-correct downscale (the camera may deliver 4:3 as well as 16:9)
        val long = analysisLongSide
        val (aw, ah) = if (buf.width >= buf.height) long to ((long.toLong() * buf.height / buf.width).toInt() and 1.inv())
            else ((long.toLong() * buf.width / buf.height).toInt() and 1.inv()) to long
        val small = buf.cropAndScale(0, 0, buf.width, buf.height, aw, ah)
        val i420 = small.toI420()   // GPU read-back must happen on this (camera/GL) thread
        small.release()
        if (i420 == null) return
        analysisBusy.set(true)
        // the colour conversion runs off the camera thread so the stream never waits for it
        try {
            analysisExec.execute {
                try {
                    val bmp = try { I420Bitmap.convert(i420) } finally { i420.release() }
                    runCatching { sink.onAnalysisFrame(bmp, rotation, arrivalMs) }
                } finally { analysisBusy.set(false) }
            }
        } catch (t: java.util.concurrent.RejectedExecutionException) { i420.release(); analysisBusy.set(false) }
    }

    fun addLocalSink(sink: VideoSink) = videoTrack.addSink(sink)
    fun removeLocalSink(sink: VideoSink) = videoTrack.removeSink(sink)

    var streamAudio: Boolean
        get() = audioTrack.enabled()
        set(v) { audioTrack.setEnabled(v) }

    fun requestKeyframe() { /* Receivers request keyframes themselves (PLI/FIR); nothing to force here. */ }

    // ------------------------------------------------------------------ sessions

    override fun createSession(client: ClientIdentity, profile: StreamProfile, withDataChannel: Boolean, listener: RtcSessionListener): RtcSession? {
        sessions.values.filter { it.client.clientId == client.clientId }.forEach { it.close() }
        if (sessions.size >= maxSessions) return null
        val s = Session(UUID.randomUUID().toString().take(8), client, profile, withDataChannel, listener)
        sessions[s.id] = s
        return s
    }

    fun closeAll() = sessions.values.toList().forEach { it.close() }

    fun release() {
        closeAll()
        worker.execute {
            runCatching { helper.stopListening(); helper.dispose() }
            runCatching { videoTrack.dispose(); videoSource.dispose(); audioTrack.dispose(); audioSource.dispose() }
            runCatching { factory.dispose(); adm.release() }
            runCatching { eglBase.release() }
        }
        audioEngine?.removeSink(injector)
        analysisExec.shutdown()
        worker.shutdown()
    }

    private fun updateSourceFps() {
        val fps = if (sessions.values.any { it.profile == StreamProfile.QUALITY }) 60 else 30
        videoSource.adaptOutputFormat(captureWidth, captureHeight, fps)
    }

    inner class Session(
        override val id: String,
        val client: ClientIdentity,
        initialProfile: StreamProfile,
        private val withDc: Boolean,
        private val listener: RtcSessionListener,
    ) : RtcSession {
        @Volatile var profile: StreamProfile = initialProfile
            private set
        private var pc: PeerConnection? = null
        private var dc: DataChannel? = null
        private var videoTx: RtpTransceiver? = null
        @Volatile var state = "new"
        @Volatile var stats = StreamSessionStats(clientId = client.clientId, clientName = client.name, role = client.role.name.lowercase(), profile = initialProfile.wire)
        private var prevBytes = 0L
        private var prevTs = 0.0
        private var lossyStreak = 0
        private var goodStreak = 0
        @Volatile private var bitrateFactor = 1.0
        @Volatile private var closed = false

        override fun start() = worker.execute {
            val cfg = PeerConnection.RTCConfiguration(emptyList()).apply {
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
                rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
                tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.DISABLED
                continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
                keyType = PeerConnection.KeyType.ECDSA
                enableDscp = true
                enableCpuOveruseDetection = true
            }
            val p = factory.createPeerConnection(cfg, pcObserver) ?: run { listener.onConnectionState("failed"); return@execute }
            pc = p
            val vt = p.addTransceiver(videoTrack, RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY, listOf("lumaia")))
            videoTx = vt
            preferH264(vt)
            p.addTransceiver(audioTrack, RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY, listOf("lumaia")))
            if (withDc) {
                dc = p.createDataChannel("ctrl", DataChannel.Init().apply { ordered = false; maxRetransmits = 0 })?.also { ch ->
                    ch.registerObserver(object : DataChannel.Observer {
                        override fun onBufferedAmountChange(previousAmount: Long) {}
                        override fun onStateChange() {}
                        override fun onMessage(buffer: DataChannel.Buffer) {
                            if (buffer.binary) return
                            val bytes = ByteArray(buffer.data.remaining()).also { buffer.data.get(it) }
                            listener.onDataMessage(String(bytes, Charsets.UTF_8))
                        }
                    })
                }
            }
            applyProfile()
            updateSourceFps()
            p.createOffer(object : SdpAdapter("offer") {
                override fun onCreateSuccess(desc: SessionDescription) {
                    p.setLocalDescription(object : SdpAdapter("setLocal") {
                        override fun onSetSuccess() { listener.onLocalOffer(desc.description) }
                    }, desc)
                }
            }, MediaConstraints())
        }

        override fun onRemoteAnswer(sdp: String) = worker.execute {
            pc?.setRemoteDescription(object : SdpAdapter("setRemote") {
                override fun onSetSuccess() { worker.execute { applyProfile() } }
            }, SessionDescription(SessionDescription.Type.ANSWER, sdp))
        }

        override fun onRemoteIce(candidate: IceCandidateDto) = worker.execute {
            pc?.addIceCandidate(IceCandidate(candidate.sdpMid ?: "0", candidate.sdpMLineIndex, candidate.candidate))
        }

        override fun setProfile(profile: StreamProfile) = worker.execute {
            this.profile = profile
            bitrateFactor = 1.0
            applyProfile(); updateSourceFps()
        }

        override fun sendData(text: String) {
            val ch = dc ?: return
            if (ch.state() == DataChannel.State.OPEN) ch.send(DataChannel.Buffer(ByteBuffer.wrap(text.toByteArray()), false))
        }

        override fun close() {
            if (closed) return
            closed = true
            sessions.remove(id)
            worker.execute {
                runCatching { dc?.unregisterObserver(); dc?.close(); dc?.dispose() }
                runCatching { pc?.close(); pc?.dispose() }
                dc = null; pc = null
                updateSourceFps()
            }
            listener.onConnectionState("closed")
        }

        fun applyProfile() {
            val sender = videoTx?.sender ?: return
            val spec = StreamProfiles.spec(profile, userMaxKbps)
            val params = sender.parameters
            params.degradationPreference = spec.degradation
            params.encodings.forEach { e ->
                e.maxBitrateBps = (spec.maxKbps * 1000 * bitrateFactor).toInt().coerceAtLeast(500_000)
                e.maxFramerate = spec.maxFps
                e.scaleResolutionDownBy = spec.scaleDown
                e.networkPriority = 3     // high: video below control traffic, above best effort
            }
            sender.setParameters(params)
            stats = stats.copy(profile = profile.wire)
        }

        private fun preferH264(t: RtpTransceiver) {
            val caps: RtpCapabilities = factory.getRtpSenderCapabilities(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO) ?: return
            val h264 = caps.codecs.filter { it.name.equals("H264", true) }
                .sortedByDescending { (it.parameters["profile-level-id"] ?: "").startsWith("64") }
            val rest = caps.codecs.filter { !it.name.equals("H264", true) }
            if (h264.isNotEmpty()) runCatching { t.setCodecPreferences(h264 + rest) }
        }

        /** Simple loss-driven bitrate trim on top of WebRTC's own congestion control. */
        fun adapt(lossPct: Float) {
            if (lossPct > 8f) { lossyStreak++; goodStreak = 0 } else if (lossPct < 2f) { goodStreak++; lossyStreak = 0 }
            if (lossyStreak >= 3 && bitrateFactor > 0.3) { bitrateFactor *= 0.7; lossyStreak = 0; applyProfile() }
            if (goodStreak >= 5 && bitrateFactor < 1.0) { bitrateFactor = minOf(1.0, bitrateFactor * 1.15); goodStreak = 0; applyProfile() }
        }

        fun requestStats(done: () -> Unit) {
            val p = pc ?: return done()
            p.getStats { report -> runCatching { digest(report) }; done() }
        }

        private fun digest(r: RTCStatsReport) {
            var width = 0; var height = 0; var fps = 0f; var bytes = 0L; var ts = 0.0; var limitation: String? = null; var codecId: String? = null
            var rtt: Double? = null; var loss: Double? = null; var jitter: Double? = null; var avail: Double? = null
            for (s in r.statsMap.values) {
                val m = s.members
                when (s.type) {
                    "outbound-rtp" -> if (m["kind"] == "video") {
                        width = (m["frameWidth"] as? Number)?.toInt() ?: width
                        height = (m["frameHeight"] as? Number)?.toInt() ?: height
                        fps = (m["framesPerSecond"] as? Number)?.toFloat() ?: fps
                        bytes += (m["bytesSent"] as? Number)?.toLong() ?: 0L
                        ts = s.timestampUs
                        limitation = m["qualityLimitationReason"] as? String
                        codecId = m["codecId"] as? String
                    }
                    "remote-inbound-rtp" -> if (m["kind"] == "video") {
                        rtt = (m["roundTripTime"] as? Number)?.toDouble() ?: rtt
                        loss = (m["fractionLost"] as? Number)?.toDouble() ?: loss
                        jitter = (m["jitter"] as? Number)?.toDouble() ?: jitter
                    }
                    "candidate-pair" -> if (m["nominated"] == true && m["state"] == "succeeded") {
                        if (rtt == null) rtt = (m["currentRoundTripTime"] as? Number)?.toDouble()
                        avail = (m["availableOutgoingBitrate"] as? Number)?.toDouble()
                    }
                }
            }
            val codec = codecId?.let { r.statsMap[it]?.members?.get("mimeType") as? String }?.substringAfter('/')
            val kbps = if (prevTs > 0 && ts > prevTs) ((bytes - prevBytes) * 8.0 / ((ts - prevTs) / 1e6) / 1000).toInt() else 0
            prevBytes = bytes; prevTs = ts
            val lossPct = ((loss ?: 0.0) * 100).toFloat()
            val rttMs = rtt?.let { (it * 1000).toInt() }
            val quality = when {
                lossPct > 5f || (rttMs ?: 0) > 150 || limitation == "bandwidth" && fps < 15 -> "poor"
                lossPct > 1f || (rttMs ?: 0) > 60 || limitation == "bandwidth" -> "fair"
                else -> "good"
            }
            stats = stats.copy(state = state, width = width, height = height, fps = fps, bitrateKbps = kbps,
                targetKbps = (avail?.div(1000))?.toInt() ?: 0, rttMs = rttMs, lossPct = lossPct,
                jitterMs = jitter?.let { (it * 1000).toFloat() }, qualityLimitation = limitation, quality = quality, codec = codec)
            adapt(lossPct)
        }

        private val pcObserver = object : PeerConnection.Observer {
            override fun onSignalingChange(s: PeerConnection.SignalingState) {}
            override fun onIceConnectionChange(s: PeerConnection.IceConnectionState) {}
            override fun onConnectionChange(s: PeerConnection.PeerConnectionState) {
                state = s.name.lowercase()
                stats = stats.copy(state = state)
                listener.onConnectionState(state)
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(s: PeerConnection.IceGatheringState) {}
            override fun onIceCandidate(c: IceCandidate) { listener.onLocalIce(IceCandidateDto(c.sdp, c.sdpMid, c.sdpMLineIndex)) }
            override fun onIceCandidatesRemoved(c: Array<out IceCandidate>) {}
            override fun onAddStream(s: MediaStream) {}
            override fun onRemoveStream(s: MediaStream) {}
            override fun onDataChannel(d: DataChannel) {}
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(r: RtpReceiver, s: Array<out MediaStream>) {}
        }
    }

    private fun collectStats() {
        val list = sessions.values.toList()
        if (list.isEmpty()) { _stats.value = emptyList(); return }
        var pending = list.size
        for (s in list) s.requestStats {
            synchronized(this) { pending--; if (pending == 0) _stats.value = sessions.values.map { it.stats } }
        }
    }

    private open class SdpAdapter(private val what: String) : SdpObserver {
        override fun onCreateSuccess(desc: SessionDescription) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(error: String?) { Log.w("LumaiaRtc", "$what create failed: $error") }
        override fun onSetFailure(error: String?) { Log.w("LumaiaRtc", "$what set failed: $error") }
    }
}
