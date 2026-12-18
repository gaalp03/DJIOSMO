package app.lumaia.streaming

import app.lumaia.core.protocol.StreamProfile
import org.webrtc.RtpParameters

/** Encoder targets per profile. The user's maximum bitrate (1–25 Mbit/s) caps all of them. */
data class ProfileSpec(val maxKbps: Int, val maxFps: Int, val scaleDown: Double, val degradation: RtpParameters.DegradationPreference)

object StreamProfiles {
    fun spec(p: StreamProfile, userMaxKbps: Int): ProfileSpec = when (p) {
        StreamProfile.PERFORMANCE -> ProfileSpec(minOf(2500, userMaxKbps), 30, 1.5, RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE)
        StreamProfile.BALANCED -> ProfileSpec(minOf(6000, userMaxKbps), 30, 1.0, RtpParameters.DegradationPreference.BALANCED)
        StreamProfile.QUALITY -> ProfileSpec(minOf(12000, userMaxKbps), 60, 1.0, RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION)
    }
}
