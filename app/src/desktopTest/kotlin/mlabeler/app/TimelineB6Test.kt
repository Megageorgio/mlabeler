package mlabeler.app

import kotlinx.coroutines.delay
import mlabeler.app.ui.TimelineStats
import kotlin.test.*

/** UX spec B6: the numbers of a dragged boundary, drawn without recomposing, fading after the release. */
class TimelineB6Test {
    @Test fun theDragShowsItsNumbersWithoutRecomposingAndTheyFadeAfterTheRelease() = timelineUi {
        val b = bound(0, 4)
        val p = onTier(0, b)
        time += 1000
        hover(p); press(p)
        moveTo(p.copy(x = p.x + 6f))
        TimelineStats.reset()
        for (i in 1..20) moveTo(p.copy(x = p.x + 6f + i * 3f))
        val compositions = TimelineStats.compositions
        val drawn = TimelineStats.readouts
        val text = TimelineStats.lastReadout
        // 66 px at 300 px/s = 220 ms right of 1.2 s; the parts beside it 520 and 80 ms
        assertEquals("1.420 s | ← 520 ms · 80 ms →", text)
        assertTrue(drawn >= 20, "the numbers are drawn with every move: $drawn")
        assertEquals(0, compositions, "a boundary drag recomposed the Timeline body")
        // the frame of the release still has them (the fade starts later), and some time after it they are gone;
        // counted in the release frame itself, so a slow machine cannot run the fade out before the check
        TimelineStats.reset()
        release(p.copy(x = p.x + 66f))
        assertTrue(TimelineStats.readouts > 0, "the numbers stay a moment after the release")
        repeat(80) { time += 16; render(); delay(16) }
        TimelineStats.reset()
        hover(p.copy(x = p.x + 80f))
        assertEquals(0, TimelineStats.readouts, "the numbers are gone after the release")
    }

    @Test fun aClickOnABoundaryShowsNoNumbers() = timelineUi {
        TimelineStats.reset()
        click(onTier(0, bound(0, 4)))
        assertEquals(0, TimelineStats.readouts)
    }
}
