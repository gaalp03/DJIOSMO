package app.lumaia.streaming

import app.lumaia.core.protocol.StreamProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.webrtc.RtpParameters

class StreamProfilesTest {
    @Test fun profilesMatchSpecification() {
        val perf = StreamProfiles.spec(StreamProfile.PERFORMANCE, 25000)
        assertEquals(30, perf.maxFps); assertEquals(1.5, perf.scaleDown, 1e-9)   // 1080p source → 720p
        assertEquals(RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE, perf.degradation)
        val bal = StreamProfiles.spec(StreamProfile.BALANCED, 25000)
        assertEquals(30, bal.maxFps); assertEquals(1.0, bal.scaleDown, 1e-9)
        val q = StreamProfiles.spec(StreamProfile.QUALITY, 25000)
        assertEquals(60, q.maxFps)
    }

    @Test fun userMaximumCapsEveryProfile() {
        StreamProfile.entries.forEach { assertTrue(StreamProfiles.spec(it, 1000).maxKbps <= 1000) }
    }
}
