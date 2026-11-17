package mlabeler.app

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test

/** Frames of the timeline in the middle of a boundary drag, for comparing versions (build/ux-shots/). */
class TimelineShotsTest {
    @Test fun midDragFrame() = runBlocking {
        TimelineHarness.open().use { h ->
            with(h) {
                val b = bound(0, 4)
                time += 1000
                hover(onTier(0, b)); press(onTier(0, b))
                for (i in 1..6) moveTo(onTier(0, b).copy(x = x(b) + i * 4f))
                delay(30)
                shot("b6-drag")
                release(onTier(0, b).copy(x = x(b) + 24f))
            }
        }
    }
}
