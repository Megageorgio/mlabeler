package mlabeler.app

import mlabeler.app.TimelineHarness.Companion.PPS
import kotlin.test.*

/** UX spec B2: a boundary drag starts past a threshold; a click is a click. Boundary b is at b × 0.3 s. */
class TimelineB2Test {
    @Test fun aRealDragMovesTheBoundaryWithOneUndoStep() = timelineUi {
        val before = main { ed.doc }
        val b0 = bound(0, 3)
        drag(onTier(0, b0), onTier(0, b0).copy(x = x(b0) + 30f))
        assertEquals(b0 + 30 / PPS, bound(0, 3), 1e-6, "the boundary follows the pointer")
        main { ed.undo() }
        assertEquals(before, main { ed.doc }, "one undo step brings the labels back")
        assertFalse(main { ed.canUndo }, "the drag was exactly one undo step")
    }

    @Test fun aSmallWobbleOnABoundaryDoesNotMoveItWithAThreshold() = timelineUi({ it.copy(edit = it.edit.copy(dragThresholdDp = 3f)) }) {
        val before = main { ed.doc }
        val b = bound(0, 5)
        val p = onTier(0, b)
        time += 1000
        hover(p); press(p)
        for (dx in listOf(1f, 2f, -1f, 2f, 1f)) moveTo(p.copy(x = p.x + dx, y = p.y + 1f))
        release(p.copy(x = p.x + 2f))
        assertEquals(b, bound(0, 5), "a 2 px wobble is still a click")
        assertEquals(before, main { ed.doc })
        assertFalse(main { ed.canUndo }, "and adds no undo step")
    }

    @Test fun aDragBackToWhereItStartedAddsNoUndoStep() = timelineUi {
        val b = bound(0, 5)
        val p = onTier(0, b)
        time += 1000
        hover(p); press(p)
        for (dx in listOf(5f, 12f, 20f, 9f, 0f)) moveTo(p.copy(x = p.x + dx))
        release(p)
        assertEquals(b, bound(0, 5), 1e-9)
        assertFalse(main { ed.canUndo })
    }

    @Test fun theBoundaryKeepsItsDistanceToThePointerWithAThreshold() = timelineUi({ it.copy(edit = it.edit.copy(dragThresholdDp = 3f)) }) {
        val b = bound(0, 5)
        // pressed 4 px right of the line: the line moves with the pointer, it doesn't jump under it
        drag(onTier(0, b).copy(x = x(b) + 4f), onTier(0, b).copy(x = x(b) + 34f))
        assertEquals(b + 30 / PPS, bound(0, 5), 1e-6)
    }

    @Test fun byDefaultTheFirstPixelMovesTheBoundary() = timelineUi {
        val b = bound(0, 5)
        // no threshold: the first pixel moves the boundary, and a mouse puts it right under the pointer
        drag(onTier(0, b).copy(x = x(b) + 4f), onTier(0, b).copy(x = x(b) + 6f), steps = 2)
        assertEquals(b + 6 / PPS, bound(0, 5), 1e-6)
    }
}
