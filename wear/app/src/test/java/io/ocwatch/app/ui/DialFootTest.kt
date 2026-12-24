package io.ocwatch.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/** The button at the foot of the dial, in dp on a dial of 206 (Galaxy Watch8 40 mm) and one of 240. */
class DialFootTest {
    private val dials = listOf(103f, 120f)

    @Test
    fun `it keeps one distance to the edge of the dial and never passes it`() = dials.forEach { dial ->
        for (gap in listOf(4f, 7f)) for (top in listOf(gap + 1f, 12f, 24f, 39f, 41f)) {
            val f = dialFoot(dial, gap, top, 11f)
            assertEquals(dial - gap, f.radius, 0.001f)
            // The round corners touch the same arc from within, so the outline is smooth where they meet.
            assertEquals(f.radius, hypot(f.x, f.y) + f.corner, 0.01f)
            // Its straight upper edge is where it was asked to be.
            assertEquals(dial - top, f.y - f.corner, 0.01f)
        }
    }

    @Test
    fun `it comes up out of the rim, wider the higher it is`() {
        val widths = listOf(8f, 14f, 20f, 28f, 39f).map { dialFoot(103f, 7f, it, 11f).x }
        assertEquals(widths.sorted(), widths)
        assertTrue(widths.first() < 25f)
    }

    @Test
    fun `its words stay inside it, down to the lower edge of the letters`() = dials.forEach { dial ->
        // Over the rim's ring stand only short words (Reply, Stop, Main, Submit); the long ones have the whole foot.
        val gap = FOOT_GAP.value
        val f = dialFoot(dial, gap, FOOT_TOP.value, 11f)
        // Letters of 13 sp reach about 5 dp below the middle of the button; the arc is that wide there.
        val low = dial - gap - (FOOT_TOP.value - gap) / 2f + 5f
        assertTrue(2 * kotlin.math.sqrt(f.radius * f.radius - low * low) >= FOOT_WORDS.value)
        assertTrue(2 * (f.x + f.corner) >= FOOT_WORDS.value)
    }

    @Test
    fun `nothing is left of it when it is not up`() {
        val f = dialFoot(103f, 7f, 7f, 11f)
        assertEquals(0f, f.x, 0.001f)
        assertEquals(0f, f.corner, 0.001f)
    }
}
