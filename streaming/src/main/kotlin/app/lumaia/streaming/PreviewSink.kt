package app.lumaia.streaming

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.webrtc.VideoFrame
import org.webrtc.VideoSink

/** Size of the frame as it is drawn on screen (after the preview rotation). */
data class PreviewFrameInfo(val bufferWidth: Int, val bufferHeight: Int, val rotation: Int) {
    val drawnWidth: Int get() = if (rotation % 180 == 0) bufferWidth else bufferHeight
    val drawnHeight: Int get() = if (rotation % 180 == 0) bufferHeight else bufferWidth
}

/**
 * Feeds the on-phone preview. The outgoing stream carries the rotation for remote viewers (physical
 * device orientation); the screen needs the rotation of the *display*. This sink re-labels each frame
 * with [rotation] (same pixels, no copy) and publishes the real frame geometry, so the UI can size the
 * view to the frame's aspect ratio instead of letting the renderer adapt it to whatever box it gets.
 */
class PreviewSink(@Volatile var rotation: () -> Int = { 0 }) : VideoSink {
    /** The renderer; null while no view is attached (frames are then only measured). */
    @Volatile var target: VideoSink? = null

    private val _info = MutableStateFlow<PreviewFrameInfo?>(null)
    val info: StateFlow<PreviewFrameInfo?> = _info

    override fun onFrame(frame: VideoFrame) {
        val r = rotation()
        val buffer = frame.buffer
        val current = _info.value
        if (current == null || current.bufferWidth != buffer.width || current.bufferHeight != buffer.height || current.rotation != r)
            _info.value = PreviewFrameInfo(buffer.width, buffer.height, r)
        val t = target ?: return
        buffer.retain()
        val relabelled = VideoFrame(buffer, r, frame.timestampNs)
        try { t.onFrame(relabelled) } finally { relabelled.release() }
    }
}
