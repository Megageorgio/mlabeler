package mlabeler.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.pointer.PointerButton
import mlabeler.app.TimelineHarness.Companion.PPS
import mlabeler.app.state.AppSettings
import mlabeler.app.state.MouseActions
import mlabeler.app.state.Selection
import mlabeler.core.edit.IntervalRef
import mlabeler.core.io.Workspace
import kotlin.test.*

/**
 * UX spec B1: safe default mouse gestures. The labels: 10 phonemes of 0.3 s, boundary b at b × 0.3 s, 90 px apart.
 */
class TimelineB1Test {
    @Test fun aClickOnALabelSelectsItAndChangesNothing() = timelineUi {
        val before = main { ed.doc }
        val got = played { click(onTier(0, 0.45)) }
        assertEquals(Selection.Interval(IntervalRef(0, 1)), main { ed.selection })
        assertNull(main { ed.editingText }, "a single click does not open the name for typing")
        assertTrue(got.isEmpty(), "a single click on a label plays nothing")
        assertEquals(before, main { ed.doc })
        assertFalse(main { ed.canUndo })
    }

    @Test fun aClickOnTheAudioPlacesTheCursorAndClearsTheSelection() = timelineUi {
        val before = main { ed.doc }
        click(onTier(0, 0.45))
        val got = played { click(onAudio(1.05)) }
        assertEquals(Selection.None, main { ed.selection }, "the phoneme selection is cleared")
        assertEquals(1.05, main { ed.cursor }!!, 1.0 / PPS)
        assertTrue(got.isEmpty(), "a click on the audio plays nothing")
        assertEquals(before, main { ed.doc })
        assertFalse(main { ed.canUndo })
    }

    @Test fun aClickOnAPhonemeThenSpacePlaysThatPhoneme() = timelineUi {
        click(onTier(0, 0.75))
        val got = played { key(Key.Spacebar) }
        assertEquals(listOf(0.6 to 0.9), got)
    }

    @Test fun aDoubleClickOnTheAudioSelectsThePhonemeUnderIt() = timelineUi {
        val before = main { ed.doc }
        doubleClick(onAudio(1.35))
        assertEquals(Selection.Interval(IntervalRef(0, 4)), main { ed.selection })
        assertEquals(before, main { ed.doc }, "a double click on the audio does not cut")
    }

    @Test fun aDoubleClickOnALabelRenamesIt() = timelineUi {
        doubleClick(onTier(0, 0.45))
        assertEquals(IntervalRef(0, 1), main { ed.editingText })
    }

    @Test fun rightClicksPlayThePartBetweenBoundariesAndTheInterval() = timelineUi {
        assertEquals(listOf(0.9 to 1.2), played { click(onAudio(1.0), PointerButton.Secondary) })
        assertEquals(listOf(1.8 to 2.1), played { click(onTier(0, 2.0), PointerButton.Secondary) })
    }

    @Test fun singleClicksAnywhereNeverChangeTheLabels() = timelineUi {
        val before = main { ed.doc }
        click(onTier(0, 0.45))
        click(onTier(0, bound(0, 2)))
        click(onTierTop(0, 1.3))
        click(onAudio(1.7))
        click(onAudio(bound(0, 6)))
        click(Offset(x(2.5), 5f))
        main { ed.stop() }
        assertEquals(before, main { ed.doc })
        assertFalse(main { ed.canUndo }, "no click added an undo step")
    }

    @Test fun oldSettingsKeepAValueTheUserSetAndGetTheNewDefaultsOtherwise() {
        // as 0.1.3 wrote them: only values that differ from its defaults are in the file
        val userSet = """{ "theme": "modern-dark", "mouse": { "tierClick": "rename", "audioDouble": "split-name" } }"""
        val untouched = """{ "theme": "modern-dark", "edit": { "nudgeMs": 2.0 } }"""
        val a = Workspace.json.decodeFromString(AppSettings.serializer(), userSet)
        assertEquals(MouseActions.RENAME, a.mouse.tierClick, "a value the user set is kept")
        assertEquals(MouseActions.SPLIT_NAME, a.mouse.audioDouble)
        assertEquals(MouseActions.CURSOR, a.mouse.audioClick, "the rest takes the new defaults")
        val b = Workspace.json.decodeFromString(AppSettings.serializer(), untouched)
        assertEquals(MouseActions.SELECT, b.mouse.tierClick)
        assertEquals(MouseActions.CURSOR, b.mouse.audioClick)
        assertEquals(MouseActions.SELECT, b.mouse.audioDouble)
        assertEquals(MouseActions.PLAY_SPAN, b.mouse.audioRight)
        assertEquals(MouseActions.PLAY, b.mouse.tierRight)
        assertEquals(MouseActions.RENAME, b.mouse.tierDouble)
        assertEquals(MouseActions.PLAY_FROM, b.mouse.audioCtrl)
        // and the defaults are not written back, so a later change of them reaches these users too
        assertFalse("mouse" in Workspace.json.encodeToString(AppSettings.serializer(), b))
    }
}
