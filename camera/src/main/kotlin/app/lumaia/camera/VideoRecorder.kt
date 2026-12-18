package app.lumaia.camera

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import android.view.Surface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Local recording: hardware video encoder fed by a persistent input surface (a camera output)
 * plus AAC from [AudioEngine], muxed to MP4 in Movies/LumaiaRemote. Completely independent of
 * the network – streaming problems never touch this path.
 */
class VideoRecorder(private val context: Context, private val audio: AudioEngine) {
    data class Config(val width: Int, val height: Int, val fps: Int, val bitrateBps: Int, val hevc: Boolean)

    data class Status(
        val recording: Boolean = false,
        val startedAtEpochMs: Long? = null,
        val durationMs: Long = 0,
        val bytes: Long = 0,
        val fileName: String? = null,
        val lastFile: String? = null,
        val error: String? = null,
    )

    /** Survives encoder re-creation; the camera session keeps it as an output. */
    val surface: Surface = MediaCodec.createPersistentInputSurface()
    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status

    @Volatile var config: Config? = null; private set
    private var video: MediaCodec? = null
    private var audioCodec: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var pfd: ParcelFileDescriptor? = null
    private var uri: Uri? = null
    private var videoThread: Thread? = null
    private var audioThread: Thread? = null
    @Volatile private var stopping = false
    @Volatile private var recording = false

    private val lock = Object()
    private var videoTrack = -1
    private var audioTrack = -1
    private var muxerStarted = false
    private var wantAudio = true
    private val pending = ArrayList<Triple<Boolean, java.nio.ByteBuffer, MediaCodec.BufferInfo>>()
    @Volatile private var t0Us = -1L
    @Volatile private var cameraToMonoNs = 0L
    private var bytes = 0L
    private var lastVideoUs = 0L
    private var lastAudioUs = -1L

    private val pcmQueue = ArrayBlockingQueue<Pair<ShortArray, Long>>(200)
    private val sink = PcmSink { data, frames, ch, _, tNs ->
        if (!recording) return@PcmSink
        val copy = data.copyOf(frames * ch)
        if (!pcmQueue.offer(copy to tNs)) { pcmQueue.poll(); pcmQueue.offer(copy to tNs) }
    }

    /** Configures (not starts) the encoder so the persistent surface has the right size. Call before (re)creating the camera session. */
    @Synchronized
    fun prepare(cfg: Config): Boolean {
        if (recording) return false
        releaseVideo()
        val mime = if (cfg.hevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        val codec = runCatching { MediaCodec.createEncoderByType(mime) }.getOrNull() ?: return fail("no_encoder")
        val ok = configureVideo(codec, mime, cfg, withProfile = true) || configureVideo(codec, mime, cfg, withProfile = false)
        if (!ok) { codec.release(); return fail("encoder_config_${cfg.width}x${cfg.height}@${cfg.fps}") }
        codec.setInputSurface(surface)
        video = codec; config = cfg
        _status.value = _status.value.copy(error = null)
        return true
    }

    private fun configureVideo(codec: MediaCodec, mime: String, cfg: Config, withProfile: Boolean): Boolean = runCatching {
        val f = MediaFormat.createVideoFormat(mime, cfg.width, cfg.height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, cfg.bitrateBps)
            setInteger(MediaFormat.KEY_FRAME_RATE, cfg.fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
            if (withProfile && mime == MediaFormat.MIMETYPE_VIDEO_AVC) setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
        }
        codec.reset()
        codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        true
    }.getOrElse { Log.w(TAG, "configure failed (profile=$withProfile): $it"); false }

    /**
     * Starts writing a new file. [cameraToMonoNs] converts camera timestamps to System.nanoTime()
     * (0 when the camera already uses the monotonic clock).
     */
    @Synchronized
    fun start(orientationHint: Int, cameraToMonoNs: Long, withAudio: Boolean): Boolean {
        if (recording) return true
        val cfg = config ?: return fail("not_prepared")
        val codec = video ?: return fail("not_prepared")
        val name = "Lumaia_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/LumaiaRemote")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val u = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return fail("storage_unavailable")
        val fd = runCatching { resolver.openFileDescriptor(u, "rw") }.getOrNull()
        if (fd == null) { resolver.delete(u, null, null); return fail("storage_unavailable") }
        val mx = runCatching { MediaMuxer(fd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4) }.getOrElse {
            fd.close(); resolver.delete(u, null, null); return fail("muxer_failed")
        }
        mx.setOrientationHint(((orientationHint % 360) + 360) % 360)
        uri = u; pfd = fd; muxer = mx
        synchronized(lock) { videoTrack = -1; audioTrack = -1; muxerStarted = false; pending.clear() }
        this.cameraToMonoNs = cameraToMonoNs
        t0Us = -1L; bytes = 0; lastVideoUs = 0; lastAudioUs = -1
        stopping = false
        pcmQueue.clear()

        wantAudio = withAudio && audio.running.value
        if (wantAudio) {
            audioCodec = runCatching { createAudioEncoder(audio.sampleRate, audio.channels) }.getOrNull()
            if (audioCodec == null) wantAudio = false
        }
        runCatching { codec.start() }.getOrElse { cleanupFile(true); return fail("encoder_start_failed") }
        recording = true
        if (wantAudio) { audio.addSink(sink); audioThread = Thread({ audioLoop() }, "lumaia-aac").also { it.start() } }
        videoThread = Thread({ videoLoop(codec) }, "lumaia-venc").also { it.start() }
        _status.value = Status(recording = true, startedAtEpochMs = System.currentTimeMillis(), fileName = name, lastFile = _status.value.lastFile)
        Log.i(TAG, "recording $name ${cfg.width}x${cfg.height}@${cfg.fps} ${cfg.bitrateBps / 1_000_000} Mbps audio=$wantAudio")
        return true
    }

    /** Finishes the file. The camera must already have stopped targeting [surface]. */
    fun stop(): String? {
        val codec: MediaCodec
        synchronized(this) {
            if (!recording) return null
            codec = video ?: return null
            stopping = true
        }
        runCatching { codec.signalEndOfInputStream() }
        videoThread?.join(3000); audioThread?.join(3000)
        audio.removeSink(sink)
        synchronized(this) {
            recording = false
            val name = _status.value.fileName
            val hadSamples = synchronized(lock) { muxerStarted }
            runCatching { if (hadSamples) muxer?.stop() }
            runCatching { muxer?.release() }
            muxer = null
            audioCodec?.let { runCatching { it.stop() }; it.release() }; audioCodec = null
            cleanupFile(!hadSamples)
            releaseVideo()
            config?.let { prepare(it) }   // ready for the next take, same surface
            _status.value = _status.value.copy(recording = false, lastFile = if (hadSamples) name else _status.value.lastFile,
                error = if (hadSamples) _status.value.error else "no_frames")
            return if (hadSamples) name else null
        }
    }

    fun tick() {
        val s = _status.value
        if (s.recording && s.startedAtEpochMs != null) _status.value = s.copy(durationMs = System.currentTimeMillis() - s.startedAtEpochMs, bytes = bytes)
    }

    fun release() { if (recording) stop(); releaseVideo(); surface.release() }

    // ------------------------------------------------------------------ internals

    private fun releaseVideo() { video?.let { runCatching { it.stop() }; it.release() }; video = null }

    private fun cleanupFile(delete: Boolean) {
        val u = uri ?: return
        runCatching { pfd?.close() }
        pfd = null; uri = null
        val r = context.contentResolver
        if (delete) runCatching { r.delete(u, null, null) }
        else runCatching { r.update(u, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null) }
    }

    private fun fail(code: String): Boolean { Log.w(TAG, "recorder: $code"); _status.value = _status.value.copy(error = code); return false }

    private fun createAudioEncoder(rate: Int, ch: Int): MediaCodec {
        val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, ch).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, if (ch == 2) 192_000 else 128_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        return MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply { configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); start() }
    }

    private fun videoLoop(codec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        try {
            while (true) {
                val idx = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> addTrack(true, codec.outputFormat)
                    idx >= 0 -> {
                        val buf = codec.getOutputBuffer(idx)
                        if (buf != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            val monoUs = info.presentationTimeUs - cameraToMonoNs / 1000
                            if (t0Us < 0) t0Us = monoUs
                            val pts = maxOf(monoUs - t0Us, lastVideoUs + 1)
                            lastVideoUs = pts
                            write(true, buf, info, pts)
                        }
                        codec.releaseOutputBuffer(idx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "video encoder", t); _status.value = _status.value.copy(error = "encoder_error")
        }
    }

    private fun audioLoop() {
        val codec = audioCodec ?: return
        val info = MediaCodec.BufferInfo()
        var eosSent = false
        try {
            while (true) {
                if (!eosSent) {
                    val block = pcmQueue.poll(20, TimeUnit.MILLISECONDS)
                    if (block != null || stopping) {
                        val inIdx = codec.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)!!
                            inBuf.clear()
                            if (block == null) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); eosSent = true
                            } else {
                                val (pcm, tNs) = block
                                val n = minOf(pcm.size, inBuf.remaining() / 2)
                                inBuf.asShortBuffer().put(pcm, 0, n)
                                codec.queueInputBuffer(inIdx, 0, n * 2, tNs / 1000, 0)
                            }
                        }
                    }
                }
                val idx = codec.dequeueOutputBuffer(info, if (eosSent) 10_000 else 0)
                if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) addTrack(false, codec.outputFormat)
                else if (idx >= 0) {
                    val buf = codec.getOutputBuffer(idx)
                    if (buf != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && t0Us >= 0) {
                        val pts = info.presentationTimeUs - t0Us
                        if (pts >= 0 && pts > lastAudioUs) { lastAudioUs = pts; write(false, buf, info, pts) }
                    }
                    codec.releaseOutputBuffer(idx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "audio encoder", t)
        }
    }

    private fun addTrack(isVideo: Boolean, format: MediaFormat) = synchronized(lock) {
        val mx = muxer ?: return@synchronized
        if (muxerStarted) return@synchronized
        if (isVideo) videoTrack = mx.addTrack(format) else audioTrack = mx.addTrack(format)
        if (videoTrack >= 0 && (!wantAudio || audioTrack >= 0)) {
            mx.start(); muxerStarted = true
            for ((v, b, i) in pending) mx.writeSampleData(if (v) videoTrack else audioTrack, b, i)
            pending.clear()
        }
    }

    private fun write(isVideo: Boolean, buf: java.nio.ByteBuffer, info: MediaCodec.BufferInfo, ptsUs: Long) = synchronized(lock) {
        val out = MediaCodec.BufferInfo().apply { set(0, info.size, ptsUs, info.flags) }
        buf.position(info.offset); buf.limit(info.offset + info.size)
        bytes += info.size
        if (muxerStarted) {
            muxer?.writeSampleData(if (isVideo) videoTrack else audioTrack, buf, out)
        } else if (pending.size < 300) {
            val copy = java.nio.ByteBuffer.allocateDirect(info.size).put(buf).also { it.flip() }
            pending += Triple(isVideo, copy, out)
        }
    }

    companion object { private const val TAG = "LumaiaRecorder" }
}
