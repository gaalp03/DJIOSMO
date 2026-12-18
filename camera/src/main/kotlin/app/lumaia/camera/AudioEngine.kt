package app.lumaia.camera

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaRecorder
import app.lumaia.core.model.AudioInputInfo
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Receives every captured block (interleaved 16-bit PCM). Called on the audio thread – keep it fast. */
fun interface PcmSink {
    fun onPcm(data: ShortArray, frames: Int, channels: Int, sampleRate: Int, timestampNs: Long)
}

/**
 * Single microphone capture shared by the recorder, the level meters and the live stream.
 * One AudioRecord avoids two capture clients competing for the microphone.
 */
class AudioEngine(private val context: Context) {
    data class Levels(val peakDb: List<Float>, val rmsDb: List<Float>)

    private val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val sinks = CopyOnWriteArrayList<PcmSink>()
    private val _levels = MutableStateFlow(Levels(emptyList(), emptyList()))
    val levels: StateFlow<Levels> = _levels
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    @Volatile var sampleRate = 48000; private set
    @Volatile var channels = 2; private set
    @Volatile var source: String = "camcorder"; private set
    @Volatile var preferredInputId: Int? = null; private set

    private var thread: Thread? = null
    @Volatile private var stopFlag = false
    private var record: AudioRecord? = null

    fun addSink(s: PcmSink) { sinks += s }
    fun removeSink(s: PcmSink) { sinks -= s }

    fun inputs(): List<AudioInputInfo> = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
        .filter { it.type != AudioDeviceInfo.TYPE_TELEPHONY && it.type != AudioDeviceInfo.TYPE_REMOTE_SUBMIX && it.type != AudioDeviceInfo.TYPE_FM_TUNER }
        .map { d ->
            val label = buildString {
                append(d.productName?.toString()?.takeIf { it.isNotBlank() } ?: typeName(d.type))
                d.address?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
            }
            AudioInputInfo(d.id, label, typeName(d.type))
        }

    private fun typeName(t: Int) = when (t) {
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "builtin"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "wired"
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY -> "usb"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "bluetooth"
        else -> "other"
    }

    /** (Re)starts capture with the given source and input device. */
    @Synchronized
    fun start(source: String = this.source, inputId: Int? = preferredInputId) {
        stop()
        this.source = source; this.preferredInputId = inputId
        stopFlag = false
        val t = Thread({ loop() }, "lumaia-audio").apply { priority = Thread.MAX_PRIORITY }
        thread = t
        t.start()
    }

    @Synchronized
    fun stop() {
        stopFlag = true
        thread?.join(500)
        thread = null
        _running.value = false
    }

    private fun sourceCode(s: String) = when (s) {
        "mic" -> MediaRecorder.AudioSource.MIC
        "unprocessed" -> MediaRecorder.AudioSource.UNPROCESSED
        "voice" -> MediaRecorder.AudioSource.VOICE_RECOGNITION
        else -> MediaRecorder.AudioSource.CAMCORDER
    }

    @SuppressLint("MissingPermission")
    private fun open(): AudioRecord? {
        for (ch in intArrayOf(2, 1)) {
            val mask = if (ch == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
            val min = AudioRecord.getMinBufferSize(48000, mask, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) continue
            val rec = runCatching {
                AudioRecord.Builder()
                    .setAudioSource(sourceCode(source))
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(48000).setChannelMask(mask).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setBufferSizeInBytes(max(min * 2, 48000 * ch * 2 / 5))
                    .build()
            }.getOrNull() ?: continue
            if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); continue }
            preferredInputId?.let { id -> am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.id == id }?.let { rec.preferredDevice = it } }
            channels = ch; sampleRate = 48000
            return rec
        }
        return null
    }

    private fun loop() {
        val rec = open()
        if (rec == null) { _error.value = "audio_init_failed"; return }
        record = rec
        try {
            rec.startRecording()
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) { _error.value = "audio_start_failed"; return }
            _error.value = null; _running.value = true
            val framesPerBlock = sampleRate / 100   // 10 ms
            val buf = ShortArray(framesPerBlock * channels)
            val ts = AudioTimestamp()
            var framesRead = 0L
            var lastLevel = 0L
            val peak = FloatArray(channels); val sumSq = DoubleArray(channels); var levelFrames = 0
            while (!stopFlag) {
                val n = rec.read(buf, 0, buf.size, AudioRecord.READ_BLOCKING)
                if (n <= 0) { if (n < 0) { _error.value = "audio_read_$n"; break }; continue }
                val frames = n / channels
                // Capture time of the first frame of this block, on the System.nanoTime clock.
                val tNs = if (rec.getTimestamp(ts, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS)
                    ts.nanoTime + (framesRead - ts.framePosition) * 1_000_000_000L / sampleRate
                else System.nanoTime() - frames * 1_000_000_000L / sampleRate
                framesRead += frames
                for (s in sinks) runCatching { s.onPcm(buf, frames, channels, sampleRate, tNs) }
                for (i in 0 until frames * channels) {
                    val c = i % channels; val v = buf[i] / 32768f
                    val a = if (v < 0) -v else v
                    if (a > peak[c]) peak[c] = a
                    sumSq[c] += (v * v).toDouble()
                }
                levelFrames += frames
                val now = System.nanoTime()
                if (now - lastLevel > 80_000_000L) {
                    _levels.value = Levels(peak.map { db(it) }, sumSq.map { db(sqrt(it / levelFrames).toFloat()) })
                    peak.fill(0f); sumSq.fill(0.0); levelFrames = 0; lastLevel = now
                }
            }
        } catch (t: Throwable) {
            _error.value = "audio: ${t.message}"
        } finally {
            runCatching { rec.stop() }; rec.release(); record = null
            _running.value = false
            _levels.value = Levels(emptyList(), emptyList())
        }
    }

    private fun db(v: Float) = if (v <= 1e-5f) -100f else (20f * log10(v)).coerceAtLeast(-100f)
}
