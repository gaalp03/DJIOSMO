package app.lumaia.streaming

import app.lumaia.camera.PcmSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.webrtc.audio.AudioRecordDataCallback

/**
 * Replaces the samples WebRTC captured with the ones from the app's own [app.lumaia.camera.AudioEngine],
 * so the stream carries exactly the microphone/source selected for recording.
 * If no fresh samples are available the buffer is left as WebRTC captured it.
 */
class AudioInjector : PcmSink, AudioRecordDataCallback {
    @Volatile var enabled = true
    private val ring = ShortArray(48000 * 2)      // 0.5 s stereo
    private var write = 0
    private var fill = 0
    private var ringChannels = 2
    private var ringRate = 48000
    private val lock = Any()

    override fun onPcm(data: ShortArray, frames: Int, channels: Int, sampleRate: Int, timestampNs: Long) = synchronized(lock) {
        if (channels != ringChannels || sampleRate != ringRate) { ringChannels = channels; ringRate = sampleRate; write = 0; fill = 0 }
        val n = frames * channels
        for (i in 0 until n) { ring[write] = data[i]; write = (write + 1) % ring.size }
        fill = minOf(ring.size, fill + n)
        // keep latency low: never hold more than ~40 ms
        val maxFill = sampleRate / 25 * channels
        if (fill > maxFill) fill = maxFill
    }

    override fun onAudioDataRecorded(audioFormat: Int, channelCount: Int, sampleRate: Int, audioBuffer: ByteBuffer) {
        if (!enabled || sampleRate != ringRate) return
        val shorts = audioBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN).also { it.position(0) }.asShortBuffer()
        val outFrames = shorts.capacity() / channelCount
        synchronized(lock) {
            val needed = outFrames * ringChannels
            if (fill < needed) return
            var read = (write - fill + ring.size) % ring.size
            for (f in 0 until outFrames) {
                val l = ring[read]; val r = if (ringChannels == 2) ring[(read + 1) % ring.size] else l
                read = (read + ringChannels) % ring.size
                if (channelCount == 2) { shorts.put(f * 2, l); shorts.put(f * 2 + 1, r) }
                else shorts.put(f, ((l + r) / 2).toShort())
            }
            fill -= needed
        }
    }
}
