package mlabeler.app

import kotlin.test.*

/** UX spec B5: a short piece around a dragged boundary is heard, rate-limited, and stops on release. */
class TimelineB5Test {
    @Test fun theDragPreviewIsRateLimitedAndStopsOnRelease() = timelineUi {
        val pieces = ArrayList<Pair<Long, Pair<Double, Double>>>()
        var stops = 0
        main {
            ed.previewClock = { time }
            ed.onPreview = { a, b -> pieces += time to (a to b) }
            ed.onPreviewStop = { stops++ }
        }
        val b = bound(0, 5)
        val p = onTier(0, b)
        time += 1000
        hover(p); press(p)
        // 60 moves of 1 px (3.3 ms) every 8 ms: about one piece per 40 ms, not one per move
        for (i in 1..60) moveTo(p.copy(x = p.x + 3f + i))
        // a pause with tiny moves (0.17 ms each, 1.7 ms in all): at most the last place is caught up, once
        val beforeTiny = pieces.size
        for (i in 1..10) { time += 50; moveTo(p.copy(x = p.x + 63f + i * 0.05f)) }
        assertTrue(pieces.size <= beforeTiny + 1, "moves under 2 ms are not played again: ${pieces.size - beforeTiny}")
        release(p.copy(x = p.x + 63.5f))
        assertTrue(pieces.size in 8..16, "pieces during 60 moves: ${pieces.size}")
        for ((x, y) in pieces.zipWithNext()) assertTrue(y.first - x.first >= 40, "pieces at least 40 ms apart")
        for ((_, r) in pieces) assertEquals(0.05, r.second - r.first, 0.002, "each piece is 50 ms around the boundary")
        assertEquals(1, stops, "the sound stops when the drag ends")
        assertFalse(main { ed.previewing })
        val n = pieces.size
        hover(p.copy(x = p.x + 100f))
        assertEquals(n, pieces.size, "nothing plays after the release")
        main { ed.previewClock = { 0L }; ed.onPreview = null; ed.onPreviewStop = null }
    }

    @Test fun theDragPreviewCanBeTurnedOff() = timelineUi({ it.copy(edit = it.edit.copy(playOnDrag = false)) }) {
        var pieces = 0
        main { ed.onPreview = { _, _ -> pieces++ } }
        drag(onTier(0, bound(0, 5)), onTier(0, bound(0, 5)).copy(x = x(bound(0, 5)) + 40f), steps = 20)
        assertEquals(0, pieces)
    }
}
