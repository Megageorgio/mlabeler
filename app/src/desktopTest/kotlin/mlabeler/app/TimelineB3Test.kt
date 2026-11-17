package mlabeler.app

import androidx.compose.ui.input.key.Key
import mlabeler.app.TimelineHarness.Companion.PPS
import mlabeler.app.state.Selection
import mlabeler.core.edit.BoundRef
import mlabeler.core.edit.IntervalRef
import mlabeler.core.model.IntervalTier
import kotlin.test.*

/** UX spec B3: a click or drag on a boundary leaves the boundary selected. Boundary b is at b × 0.3 s. */
class TimelineB3Test {
    @Test fun aClickOnABoundarySelectsItAndTheKeysWorkAtOnce() = timelineUi {
        val before = main { ed.doc }
        val b = bound(0, 5)
        click(onTier(0, b))
        assertEquals(Selection.Bound(BoundRef(0, 5)), main { ed.selection })
        assertEquals(before, main { ed.doc }, "the click changed nothing")
        // Space plays the phoneme the boundary belongs to (the one ending at it)
        assertEquals(listOf(1.2 to 1.5), played { key(Key.Spacebar) })
        main { ed.stop() }
        // . nudges it by the step from the settings
        key(Key.Period)
        assertEquals(b + main { app.settings.edit.nudgeMs } / 1000.0, bound(0, 5), 1e-9)
        assertEquals(Selection.Bound(BoundRef(0, 5)), main { ed.selection }, "the boundary stays selected")
        // Delete removes it
        key(Key.Delete)
        assertEquals(TimelineHarness.PHONEMES - 1, main { (ed.doc!!.tiers[0] as IntervalTier).size })
    }

    @Test fun afterADragTheBoundaryStaysSelected() = timelineUi {
        val b = bound(0, 3)
        drag(onTier(0, b), onTier(0, b).copy(x = x(b) + 20f))
        assertEquals(Selection.Bound(BoundRef(0, 3)), main { ed.selection })
        key(Key.Comma)
        assertEquals(b + 20 / PPS - main { app.settings.edit.nudgeMs } / 1000.0, bound(0, 3), 1e-6)
    }

    @Test fun setLeftWorksRightAfterAClickOnABoundary() = timelineUi {
        click(onTier(0, bound(0, 5)))
        // the pointer moves on to 1.62 s (inside the phoneme 1.5..1.8): Q puts that phoneme's start there
        hover(onAudio(1.62))
        key(Key.Q)
        assertEquals(1.62, bound(0, 5), 1.0 / PPS)
    }

    @Test fun theOldBehaviourSelectingThePhonemeIsASettingAway() = timelineUi({ it.copy(edit = it.edit.copy(selectAfterDrag = true)) }) {
        click(onTier(0, bound(0, 5)))
        assertEquals(Selection.Interval(IntervalRef(0, 4)), main { ed.selection })
    }
}
