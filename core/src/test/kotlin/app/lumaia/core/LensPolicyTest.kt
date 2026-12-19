package app.lumaia.core

import app.lumaia.core.camera.LensPolicy
import app.lumaia.core.model.LensInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LensPolicyTest {
    private val back0 = LensInfo("0", "back", "multi", 5.4f)
    private val back2 = LensInfo("2", "back", "ultrawide", 1.8f)
    private val front1 = LensInfo("1", "front", "front", 3.8f)
    private val front3 = LensInfo("3", "front", "front", 3.8f)

    @Test fun backCameraIsTheDefault() {
        assertEquals("0", LensPolicy.initial(listOf(front1, back0, back2))?.id)
        assertEquals("2", LensPolicy.initial(listOf(front1, back0, back2), preferredId = "2")?.id)
        // a remembered front lens does not win over the back camera at start
        assertEquals("0", LensPolicy.initial(listOf(back0, front1), preferredId = "1")?.id)
    }

    @Test fun frontOnlyWhenNoBackCamera() {
        assertEquals("1", LensPolicy.initial(listOf(front1, front3))?.id)
        assertEquals("3", LensPolicy.initial(listOf(front1, front3), preferredId = "3")?.id)
        assertNull(LensPolicy.initial(emptyList()))
    }

    @Test fun switchesToBackWhenItAppearsAfterAFallback() {
        // the S21 FE case: only 1 and 3 (front) were listed; later 0 shows up
        assertEquals("0", LensPolicy.afterRescan(listOf(back0, front1, front3), currentId = "1", fallback = true))
        assertEquals("2", LensPolicy.afterRescan(listOf(back0, back2, front1), currentId = "1", fallback = true, preferredId = "2"))
    }

    @Test fun neverOverridesTheUsersChoice() {
        assertNull(LensPolicy.afterRescan(listOf(back0, front1), currentId = "1", fallback = false))
        assertNull(LensPolicy.afterRescan(listOf(back0, front1), currentId = "0", fallback = true))
        assertNull(LensPolicy.afterRescan(listOf(front1, front3), currentId = "1", fallback = true))
    }

    @Test fun replacesALensThatDisappeared() {
        assertEquals("0", LensPolicy.afterRescan(listOf(back0, front1), currentId = "2", fallback = false))
        assertEquals("1", LensPolicy.afterRescan(listOf(front1), currentId = "0", fallback = false))
        assertNull(LensPolicy.afterRescan(emptyList(), currentId = "0", fallback = false))
    }

    @Test fun reasonIsShort() {
        assertEquals("IllegalArgumentException: Camera 0 not found", LensPolicy.reason(IllegalArgumentException("Camera 0 not found\n\tat x")))
        assertEquals("IllegalStateException", LensPolicy.reason(IllegalStateException()))
    }
}
