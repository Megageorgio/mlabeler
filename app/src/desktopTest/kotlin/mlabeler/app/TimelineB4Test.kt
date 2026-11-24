package mlabeler.app

import mlabeler.app.state.Selection
import mlabeler.app.ui.Region
import mlabeler.app.ui.hitBound
import mlabeler.core.edit.BoundRef
import mlabeler.core.edit.IntervalRef
import kotlin.test.*

/** UX spec B4: a larger, clearer grab area for boundaries. Boundary b is at b × 0.3 s, 90 px apart. */
class TimelineB4Test {
    @Test fun theGrabRadiusCanBeWidenedTo8dp() = timelineUi({ it.copy(edit = it.edit.copy(grabRadiusDp = 8f), mouse = it.mouse.copy(tierClick = mlabeler.app.state.MouseActions.SELECT)) }) {
        val b = bound(0, 5)
        drag(onTier(0, b).copy(x = x(b) + 7.5f), onTier(0, b).copy(x = x(b) + 37.5f))
        assertTrue(bound(0, 5) > b + 0.05, "7.5 px away: grabbed and moved")
        val b2 = bound(0, 2)
        click(onTier(0, b2).copy(x = x(b2) + 9f))
        assertEquals(Selection.Interval(IntervalRef(0, 2)), main { ed.selection }, "9 px away in the lower half: the phoneme is selected")
    }

    @Test fun theLabelTextCanBeAHandle() = timelineUi({ it.copy(edit = it.edit.copy(labelHandle = true)) }) {
        val b = bound(0, 5)
        // 9.5 px right of the boundary, on the label text at the top of the lane
        drag(onTierTop(0, b).copy(x = x(b) + 9.5f), onTierTop(0, b).copy(x = x(b) + 39.5f))
        assertTrue(bound(0, 5) > b + 0.05, "grabbed by its label and moved")
        // the same distance in the lower part of the lane is no handle
        val b2 = bound(0, 2)
        drag(onTier(0, b2).copy(x = x(b2) + 9.5f), onTier(0, b2).copy(x = x(b2) + 39.5f))
        assertEquals(b2, bound(0, 2), 1e-9)
    }

    @Test fun theDefaultGrabAreaIs6dpAndDoesNotIncludeTheLabel() = timelineUi {
        val b = bound(0, 5)
        drag(onTier(0, b).copy(x = x(b) + 7.5f), onTier(0, b).copy(x = x(b) + 37.5f))
        assertEquals(b, bound(0, 5), 1e-9, "6 dp: 7.5 px away is not grabbed")
        drag(onTierTop(0, b).copy(x = x(b) + 9.5f), onTierTop(0, b).copy(x = x(b) + 39.5f))
        assertEquals(b, bound(0, 5), 1e-9, "no label handle")
    }

    @Test fun aSelectedBoundaryInReachWinsOverANearerOne() = timelineUi {
        main { ed.pixelsPerSecond = 30.0 } // boundaries 9 px apart
        render()
        val geo = g
        fun hit(px: Float) = hitBound(ed, geo, Region.Tier(0), px, 6f)
        main { ed.selectBound(BoundRef(0, 6), reveal = false) }
        assertEquals(BoundRef(0, 5), main { hit(x(bound(0, 5)) + 2f) }, "the selected boundary is beyond reach")
        assertEquals(BoundRef(0, 6), main { hit(x(bound(0, 5)) + 4f) }, "both are in reach: the selected one wins")
    }

    @Test fun theBoundaryUnderThePointerIsHighlightedWhenEnabled() = timelineUi({ it.copy(hoverBoundary = true) }) {
        hover(onTier(0, bound(0, 4)).copy(x = x(bound(0, 4)) + 6f))
        assertEquals(BoundRef(0, 4), main { ed.hoverBound })
        hover(onTier(0, 1.35))
        assertNull(main { ed.hoverBound })
    }

    @Test fun theBoundaryIsNotHighlightedByDefault() = timelineUi {
        hover(onTier(0, bound(0, 4)))
        assertNull(main { ed.hoverBound })
    }
}
