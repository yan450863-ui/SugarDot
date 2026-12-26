package io.github.jackwener.dsh.feature.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CrystalPoseTest {
    @Test fun handoffStartsAtRest() {
        val initial = crystalPose(0f, 2000f, 86f)
        assertEquals(0f, initial.dy, .001f)
        assertEquals(0f, initial.tilt, .001f)
        assertEquals(1f, initial.sx, .001f)
        assertEquals(1f, initial.sy, .001f)
    }

    @Test fun touchCompressesThenLiftsAndSettles() {
        val press = crystalPose(0f, 197f, 86f)
        val lift = crystalPose(0f, 435f, 86f)
        assertTrue(press.sx > 1f && press.sy < 1f && press.dy > 0f && press.tilt < 0f)
        assertTrue(lift.sx < 1f && lift.sy > 1f && lift.dy < 0f && lift.tilt > 0f)
        assertEquals(crystalPose(1234f, 2000f, 86f), crystalPose(1234f, 820f, 86f))
    }

    @Test fun smallViewportsAndRepeatedCyclesStayBounded() {
        for (t in 0..9600 step 16) {
            val pose = crystalPose(t.toFloat(), (t % 900).toFloat(), 43f)
            assertTrue(pose.dy in -11.01f..3.01f && pose.tilt in -7.01f..8.01f)
            assertTrue(pose.sx in .959f..1.101f && pose.sy in .919f..1.051f)
        }
        assertEquals(crystalPose(0f, 900f, 86f), crystalPose(4800f, 900f, 86f))
    }
}
