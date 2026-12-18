package app.lumaia.core

import app.lumaia.core.api.InMemoryKeyValueStore
import app.lumaia.core.geometry.CoordinateMapping
import app.lumaia.core.geometry.NRect
import app.lumaia.core.model.PoseDto
import app.lumaia.core.motion.PresetBook
import app.lumaia.core.tracking.CompositionController
import app.lumaia.core.tracking.Detection
import app.lumaia.core.tracking.SubjectTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeometryTrackingTest {
    @Test fun rotationRoundTrip() {
        for (r in listOf(0, 90, 180, 270)) {
            val (sx, sy) = CoordinateMapping.uprightToSensor(0.2f, 0.7f, r)
            val (u, v) = CoordinateMapping.sensorToUpright(sx, sy, r)
            assertEquals(0.2f, u, 1e-5f); assertEquals(0.7f, v, 1e-5f)
        }
        // 90° clockwise: top-left of the upright image is the bottom-left of the sensor image
        assertEquals(0f to 1f, CoordinateMapping.uprightToSensor(0f, 0f, 90))
    }

    @Test fun aspectCropMapping() {
        // 16:9 output from a 4:3 region keeps the full width and 75 % of the height
        val (x, y) = CoordinateMapping.outputToRegion(1f, 0f, 16f / 9f, 4f / 3f)
        assertEquals(1f, x, 1e-5f); assertEquals(0.125f, y, 1e-5f)
    }

    @Test fun meteringRectStaysInsideRegion() {
        val r = CoordinateMapping.meteringRect(0.99f, 0.01f, 0, 0, 4000, 3000)
        assertTrue(r[0] >= 0 && r[1] >= 0 && r[2] <= 4000 && r[3] <= 3000 && r[2] > r[0] && r[3] > r[1])
    }

    @Test fun trackerSelectsByTapAndReacquires() {
        val t = SubjectTracker()
        t.autoSelect = false
        val a = NRect(0.1f, 0.2f, 0.3f, 0.8f)
        val b = NRect(0.6f, 0.2f, 0.8f, 0.8f)
        t.update(listOf(Detection(a, 0.9f, "person"), Detection(b, 0.9f, "person")), 0)
        assertTrue(t.selectAt(0.7f, 0.5f))
        val selId = t.selectedId
        t.update(listOf(Detection(a, 0.9f, "person"), Detection(b.copy(left = 0.62f, right = 0.82f), 0.9f, "person")), 100)
        assertEquals(selId, t.selectedId)
        // short miss: the selected subject coasts and stays selected
        t.update(listOf(Detection(a, 0.9f, "person")), 600)
        assertEquals(selId, t.selectedId)
        // occluded for longer: lost, the tracker is searching for it
        t.update(listOf(Detection(a, 0.9f, "person")), 1400)
        assertNull(t.selectedId)
        assertTrue(t.searching)
        // reappears close by -> re-acquired (and not the bystander on the left)
        t.update(listOf(Detection(a, 0.9f, "person"), Detection(NRect(0.64f, 0.2f, 0.84f, 0.8f), 0.8f, "person")), 1800)
        assertNotNull(t.selectedId)
        assertTrue(t.selected()!!.box.cx > 0.6f)
    }

    @Test fun compositionPushesTowardsTarget() {
        val c = CompositionController()
        val (yaw, _) = c.velocityDemand(NRect(0.8f, 0.3f, 0.9f, 0.5f), true, 66f, 40f, 30f)
        assertTrue("subject right of centre -> pan right", yaw > 0f)
        val (yaw2, pitch2) = c.velocityDemand(NRect(0.45f, 0.35f, 0.55f, 0.45f), true, 66f, 40f, 30f)
        assertEquals(0f, yaw2, 1e-4f); assertEquals(0f, pitch2, 1e-4f)
    }

    @Test fun presetsPersist() {
        val store = InMemoryKeyValueStore()
        PresetBook(store).save(3, PoseDto(10f, -5f), "Színpad", 4000)
        val again = PresetBook(store)
        assertEquals("Színpad", again.get(3)!!.name)
        assertEquals(10f, again.get(3)!!.pose.yaw, 1e-5f)
        assertEquals(4000, again.get(3)!!.transitionMs)
    }
}
