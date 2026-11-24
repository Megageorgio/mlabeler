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

/** Classic defaults and opt-in actions. Ten 0.3 s phonemes, 90 px apart. */
class TimelineB1Test {
    private fun safeMouseUi(body: suspend TimelineHarness.() -> Unit) = timelineUi({ s ->
        s.copy(mouse = s.mouse.copy(tierClick = MouseActions.SELECT, audioClick = MouseActions.CURSOR,
            audioDouble = MouseActions.SELECT, audioRight = MouseActions.PLAY_SPAN, tierRight = MouseActions.PLAY))
    }, body)

    @Test fun aDefaultClickOnALabelOpensTheNameWithoutEditingTheDocument() = timelineUi {
        val before = main { ed.doc }
        click(onTier(0, 0.45))
        assertEquals(Selection.Interval(IntervalRef(0, 1)), main { ed.selection })
        assertEquals(IntervalRef(0, 1), main { ed.editingText })
        assertEquals(before, main { ed.doc })
        assertFalse(main { ed.canUndo })
    }

    @Test fun aDefaultClickOnAudioPlaysFromThePointerToTheEndOfTheView() = timelineUi {
        val end = main { ed.viewStart + ed.visibleDuration }
        val got = played { click(onAudio(1.05)) }.single()
        assertEquals(1.05, got.first, 1e-6)
        assertEquals(end, got.second, 1e-6)
    }

    @Test fun aDefaultDoubleClickOnAudioAddsABoundaryAndOpensItsName() = timelineUi {
        val before = main { (ed.doc!!.tiers[0] as mlabeler.core.model.IntervalTier).size }
        doubleClick(onAudio(1.35))
        assertEquals(before + 1, main { (ed.doc!!.tiers[0] as mlabeler.core.model.IntervalTier).size })
        assertEquals(1.35, bound(0, 5), 1e-6)
        assertNotNull(main { ed.editingText }, "the split asks for a name")
    }

    @Test fun defaultRightClickPlaysThePhonemeOnAudioButFromThePointerOnLabels() = timelineUi {
        assertEquals(listOf(0.9 to 1.2), played { click(onAudio(1.05), PointerButton.Secondary) })
        val end = main { ed.viewStart + ed.visibleDuration }
        val got = played { click(onTier(0, 1.05), PointerButton.Secondary) }.single()
        assertEquals(1.05, got.first, 1e-6)
        assertEquals(end, got.second, 1e-6)
    }

    @Test fun aClickOnALabelSelectsItAndChangesNothing() = safeMouseUi {
        val before = main { ed.doc }
        val got = played { click(onTier(0, 0.45)) }
        assertEquals(Selection.Interval(IntervalRef(0, 1)), main { ed.selection })
        assertNull(main { ed.editingText }, "a single click does not open the name for typing")
        assertTrue(got.isEmpty(), "a single click on a label plays nothing")
        assertEquals(before, main { ed.doc })
        assertFalse(main { ed.canUndo })
    }

    @Test fun aClickOnTheAudioPlacesTheCursorAndClearsTheSelection() = safeMouseUi {
        val before = main { ed.doc }
        click(onTier(0, 0.45))
        val got = played { click(onAudio(1.05)) }
        assertEquals(Selection.None, main { ed.selection }, "the phoneme selection is cleared")
        assertEquals(1.05, main { ed.cursor }!!, 1.0 / PPS)
        assertTrue(got.isEmpty(), "a click on the audio plays nothing")
        assertEquals(before, main { ed.doc })
        assertFalse(main { ed.canUndo })
    }

    @Test fun aClickOnAPhonemeThenSpacePlaysThatPhoneme() = safeMouseUi {
        click(onTier(0, 0.75))
        val got = played { key(Key.Spacebar) }
        assertEquals(listOf(0.6 to 0.9), got)
    }

    @Test fun aDoubleClickOnTheAudioSelectsThePhonemeUnderIt() = safeMouseUi {
        val before = main { ed.doc }
        doubleClick(onAudio(1.35))
        assertEquals(Selection.Interval(IntervalRef(0, 4)), main { ed.selection })
        assertEquals(before, main { ed.doc }, "a double click on the audio does not cut")
    }

    @Test fun aDoubleClickOnALabelRenamesIt() = safeMouseUi {
        doubleClick(onTier(0, 0.45))
        assertEquals(IntervalRef(0, 1), main { ed.editingText })
    }

    @Test fun rightClicksPlayThePartBetweenBoundariesAndTheInterval() = safeMouseUi {
        assertEquals(listOf(0.9 to 1.2), played { click(onAudio(1.0), PointerButton.Secondary) })
        assertEquals(listOf(1.8 to 2.1), played { click(onTier(0, 2.0), PointerButton.Secondary) })
    }

    @Test fun singleClicksAnywhereNeverChangeTheLabels() = safeMouseUi {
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

    @Test fun missingActionsUseV013DefaultsAndExplicitActionsAreKept() {
        val codec = AppSettings.serializer()
        val explicit = Workspace.json.decodeFromString(codec,
            """{ "mouse": { "tierClick": "select", "audioClick": "cursor", "audioRight": "play-span", "invertWheel": true },
                 "edit": { "dragThresholdDp": 3.0, "playOnDrag": true, "selectAfterDrag": false } }""")
        assertEquals(MouseActions.SELECT, explicit.mouse.tierClick)
        assertEquals(MouseActions.CURSOR, explicit.mouse.audioClick)
        assertEquals(MouseActions.PLAY_SPAN, explicit.mouse.audioRight)
        assertEquals(MouseActions.SPLIT_NAME, explicit.mouse.audioDouble)
        assertTrue(explicit.mouse.invertWheel)
        assertTrue(explicit.edit.playOnDrag)
        assertFalse(explicit.edit.selectAfterDrag)
        assertEquals(3f, explicit.edit.dragThresholdDp)
        assertEquals(6f, explicit.edit.grabRadiusDp)
        assertEquals(explicit, Workspace.json.decodeFromString(codec, Workspace.json.encodeToString(codec, explicit)))
        val untouched = Workspace.json.decodeFromString(codec, """{ "edit": { "nudgeMs": 2.0 } }""")
        assertEquals(MouseActions.RENAME, untouched.mouse.tierClick)
        assertEquals(MouseActions.PLAY_FROM, untouched.mouse.audioClick)
        assertEquals(MouseActions.PLAY_FROM, untouched.mouse.tierRight)
        assertEquals(MouseActions.SPLIT_NAME, untouched.mouse.audioDouble)
        assertEquals(MouseActions.PLAY, untouched.mouse.audioRight)
        assertEquals(MouseActions.RENAME, untouched.mouse.tierDouble)
        assertEquals(MouseActions.PLAY_FROM, untouched.mouse.audioCtrl)
        assertFalse("mouse" in Workspace.json.encodeToString(codec, untouched))
    }
}
