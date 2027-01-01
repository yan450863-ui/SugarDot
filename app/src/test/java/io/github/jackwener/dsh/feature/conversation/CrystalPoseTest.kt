package io.github.jackwener.dsh.feature.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CrystalPoseTest {
    private fun sample(time: Float, age: Float, width: Float) = crystalPose(time, width, listOf(time - age))

    @Test fun dragAndReleaseStayContinuousAcrossRefreshRates() {
        fun sampleAt(hz: Int): Float {
            val motion = CandyMotion()
            motion.follow(androidx.compose.ui.geometry.Offset(200f, 0f))
            val dt = 1000f / hz
            repeat(hz / 5) { motion.advance(dt, it * dt) }
            val drag = motion.offset.x
            assertTrue(drag in 12f..17f)
            motion.follow(androidx.compose.ui.geometry.Offset.Zero)
            assertEquals(drag, motion.offset.x, 0f)
            motion.advance(dt, 210f)
            assertTrue(motion.offset.x > drag - 1f)
            repeat(hz) { motion.advance(dt, 210f + it * dt) }
            assertEquals(0f, motion.offset.x, .01f)
            return drag
        }
        assertEquals(sampleAt(60), sampleAt(120), .1f)
        assertEquals(sampleAt(90), sampleAt(120), .3f)
    }

    @Test fun rapidTapsKeepTheCurrentPoseAndSpinOnce() {
        val motion = CandyMotion()
        for (time in listOf(0f, 140f, 280f)) {
            val before = motion.pose(time, 86f)
            motion.tap(time)
            motion.hit(time)
            assertEquals(before, motion.pose(time, 86f))
        }
        assertTrue(motion.pose(660f, 86f).tilt in 170f..190f)
        assertEquals(crystalPose(1200f, 86f, emptyList()), motion.pose(1200f, 86f))
    }

    @Test fun handoffStartsAtRest() {
        val initial = sample(0f, 2000f, 86f)
        assertEquals(0f, initial.dy, .001f)
        assertEquals(0f, initial.tilt, .001f)
        assertEquals(1f, initial.sx, .001f)
        assertEquals(1f, initial.sy, .001f)
    }

    @Test fun touchCompressesThenLiftsAndSettles() {
        val press = sample(0f, 197f, 86f)
        val lift = sample(0f, 435f, 86f)
        assertTrue(press.sx > 1f && press.sy < 1f && press.dy > 0f && press.tilt < 0f)
        assertTrue(lift.sx < 1f && lift.sy > 1f && lift.dy < 0f && lift.tilt > 0f)
        assertEquals(sample(1234f, 2000f, 86f), sample(1234f, 820f, 86f))
    }

    @Test fun smallViewportsAndRepeatedCyclesStayBounded() {
        for (t in 0..9600 step 16) {
            val pose = sample(t.toFloat(), (t % 900).toFloat(), 43f)
            assertTrue(pose.dy in -11.01f..3.01f && pose.tilt in -7.01f..8.01f)
            assertTrue(pose.sx in .959f..1.101f && pose.sy in .919f..1.051f)
        }
        assertEquals(sample(0f, 900f, 86f), sample(4800f, 900f, 86f))
    }
}
