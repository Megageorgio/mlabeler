package mlabeler.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import mlabeler.app.state.KeyLayout
import mlabeler.app.theme.AppTheme
import mlabeler.app.theme.Themes
import mlabeler.app.ui.EditorScreen
import mlabeler.app.ui.ExistingSegments
import mlabeler.app.ui.MiniMap
import mlabeler.app.ui.addSegment
import mlabeler.app.ui.fillSegments
import mlabeler.app.ui.saveSegments
import mlabeler.core.audio.Wav
import mlabeler.core.edit.IntervalRef
import mlabeler.core.model.IntervalTier
import java.io.File
import kotlin.test.*

/**
 * Sound editing as a whole, after the testers' notes: undo from the keyboard, nothing on screen goes away while a
 * changed recording is read again, labels edited in between, segments saved again, the strip at the end of the file.
 */
class SoundEditFlowTest {
    private suspend fun TimelineHarness.idle() = withTimeout(20_000) { while (main { ed.cleanup.busy || ed.loading }) delay(5) }
    private suspend fun TimelineHarness.analysed() = withTimeout(30_000) { while (main { ed.spectrogram == null || ed.pitch == null || ed.loading }) delay(5) }
    private suspend fun TimelineHarness.bytes() = main { ed.workspace.fs.read(ed.item!!.audioPath) }
    private suspend fun TimelineHarness.name(i: Int) = main { (ed.doc!!.tiers[0] as IntervalTier).texts[i] }
    private fun TimelineHarness.lane() = ed.doc!!.tiers[0] as IntervalTier

    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    private fun ctrl(key: Key) = KeyEvent(key = key, type = KeyEventType.KeyDown, codePoint = 0, isCtrlPressed = true)

    @Test fun theStripDrawsWithTheViewAtTheVeryEnd() = timelineUi {
        val strip = main {
            ImageComposeScene(1348, 30, Density(1f), coroutineContext = Dispatchers.Main).also { s ->
                s.setContent { AppTheme(Themes.byId(app.settings.theme)) { MiniMap(ed) } }
            }
        }
        try {
            for (start in listOf(0.0, 2.9, 2.9999, 3.0)) {
                main { ed.pixelsPerSecond = 20_000.0; ed.viewStart = start }
                main { strip.render(); strip.render(16_000_000) }
            }
        } finally { main { strip.close() } }
    }

    @Test fun ctrlZWorksAfterAToolEvenWhenItsButtonLostTheKeyboard() = timelineUi {
        val before = bytes()
        var focus: FocusManager? = null
        val screen = main {
            ImageComposeScene(1400, 800, Density(1f), coroutineContext = Dispatchers.Main).also { s ->
                s.setContent { AppTheme(Themes.byId(app.settings.theme)) { focus = LocalFocusManager.current; EditorScreen(app, ed) } }
            }
        }
        try {
            main { ed.soundMode = true }
            repeat(5) { main { screen.render() }; delay(10) }
            main { ed.cleanup.silence(0.5 to 1.0); focus!!.clearFocus(true) }
            idle()
            repeat(3) { main { screen.render() }; delay(10) }
            assertFalse(before.contentEquals(bytes()), "the part was not silenced")
            assertTrue(main { screen.sendKeyEvent(ctrl(Key.Z)) }, "Ctrl+Z went nowhere")
            idle()
            assertContentEquals(before, bytes(), "Ctrl+Z did not bring the sound back")
            assertTrue(main { screen.sendKeyEvent(ctrl(Key.Y)) })
            idle()
            assertFalse(before.contentEquals(bytes()), "Ctrl+Y did not repeat it")
        } finally { main { screen.close() } }
    }

    @Test fun theOldPictureStaysUntilTheChangedSoundIsRead() = timelineUi {
        analysed()
        // (a scale at which the file is wider than the view, so nothing has to fit it again)
        main { ed.pixelsPerSecond = 600.0; ed.viewStart = 0.7 }
        val spec = main { ed.spectrogram }
        val audio = main { ed.audio }
        val view = main { ed.viewStart to ed.pixelsPerSecond }
        main { ed.cleanup.silence(0.5 to 1.0) }
        withTimeout(30_000) {
            while (true) {
                val done = main {
                    assertNotNull(ed.audio, "the sound went away")
                    assertNotNull(ed.peaks, "the waveform went away")
                    assertNotNull(ed.spectrogram, "the spectrogram went away")
                    assertNotNull(ed.power, "the loudness went away")
                    if (ed.spectrogram !== spec) assertTrue(ed.spectrogram!!.ready >= ed.spectrogram!!.frames, "an unfinished spectrogram was shown")
                    ed.spectrogram !== spec && ed.audio !== audio && !ed.cleanup.busy
                }
                if (done) break
                delay(1)
            }
        }
        assertEquals(view, main { ed.viewStart to ed.pixelsPerSecond })
    }

    @Test fun labelsAreLockedUntilAllowedAndUndoGoesInOrder() = timelineUi {
        val sound = bytes()
        main { ed.soundMode = true; ed.setText(IntervalRef(0, 0), "x") }
        assertEquals("a", name(0), "locked by default")
        main { ed.editingText = IntervalRef(0, 0) }
        assertNull(main { ed.editingText }, "the name field opened over locked labels")

        main { app.update { it.copy(layout = it.layout.copy(soundEditLabels = true)) } }
        main { ed.setText(IntervalRef(0, 0), "x") }
        main { ed.cleanup.silence(0.5 to 1.0) }
        idle()
        main { ed.setText(IntervalRef(0, 1), "y") }
        assertEquals(listOf("x", "y"), listOf(name(0), name(1)))
        // a boundary can be dragged on its lane too
        val b = main { bound(0, 4) }
        drag(onTier(0, b), onTier(0, b + 0.1))
        assertEquals(b + 0.1, main { bound(0, 4) }, 0.02)
        val silenced = bytes()
        assertFalse(sound.contentEquals(silenced))

        main { ed.undo() }
        assertEquals(b, main { bound(0, 4) }, 1e-6)
        main { ed.undo() }
        assertEquals(listOf("x", "k"), listOf(name(0), name(1)))
        assertContentEquals(silenced, bytes(), "the sound was undone before its turn")
        main { ed.undo() }
        idle()
        assertContentEquals(sound, bytes())
        assertEquals("x", name(0))
        main { ed.undo() }
        assertEquals("a", name(0))
    }

    @Test fun savingSegmentsAgainAsksOnlyAboutThoseThatDiffer() = timelineUi {
        main { ed.soundMode = true; fillSegments(ed, listOf(0.0 to 1.00003, 1.5 to 2.5)) }
        val first = saveSegments(ed, "parts", withLabels = true, niao = false)
        assertEquals(2, first.written)
        val dir = File(first.base)
        val one = dir.resolve("a_01.wav")
        val two = dir.resolve("a_02.wav")

        // no sliver after the last phoneme: the labels end with the samples
        val wav = Wav.decode(one.readBytes())
        val lines = dir.resolve("a_01.lab").readLines().filter { it.isNotBlank() }.map { it.trim().split(Regex("\\s+")) }
        for (l in lines) assertTrue(l[1].toLong() - l[0].toLong() > 10_000, "a tiny label: $l")
        assertEquals(wav.samples.size.toDouble() / wav.sampleRate, lines.last()[1].toLong() / 1e7, 1e-6)

        val again = saveSegments(ed, "parts", withLabels = true, niao = false)
        assertEquals(0 to 2, again.written to again.same)
        assertTrue(again.different.isEmpty())

        main { ed.cleanup.silence(0.2 to 0.6) }
        idle()
        val oldOne = one.readBytes()
        val oldTwo = two.readBytes()
        val ask = saveSegments(ed, "parts", withLabels = true, niao = false)
        assertEquals(listOf("a_01"), ask.different)
        assertEquals(0, ask.written)
        assertContentEquals(oldOne, one.readBytes(), "written without asking")

        // a new segment next to the changed one
        main { addSegment(ed, 2.6, 2.9) }
        val keep = saveSegments(ed, "parts", withLabels = true, niao = false, existing = ExistingSegments.Keep)
        assertEquals(1, keep.written)
        assertTrue(dir.resolve("a_03.wav").isFile)
        assertContentEquals(oldOne, one.readBytes())

        val replace = saveSegments(ed, "parts", withLabels = true, niao = false, existing = ExistingSegments.Replace)
        assertEquals(1, replace.written)
        assertFalse(oldOne.contentEquals(one.readBytes()))
        assertContentEquals(oldTwo, two.readBytes())
    }

    @Test fun aSegmentFromTheSelectionLeavesTheOtherNames() = timelineUi {
        fun named() = lane().let { t -> (0 until t.size).filter { t.texts[it].isNotBlank() }.map { t.texts[it] } }
        main { fillSegments(ed, listOf(0.0 to 1.0, 1.5 to 2.0), listOf("intro", "verse")) }
        main { addSegment(ed, 2.2, 2.8) }
        assertEquals(listOf("intro", "verse", "a_01"), main { named() })
        // selected more exactly: the same segment, the same name
        main { addSegment(ed, 1.4, 2.1) }
        assertEquals(listOf("intro", "verse", "a_01"), main { named() })
        main { addSegment(ed, 1.1, 1.3) }
        assertEquals(listOf("intro", "a_02", "verse", "a_01"), main { named() })
    }

    @Test fun segmentsMayNotShareANameOrReplaceTheRecording() = timelineUi {
        val before = bytes()
        main { fillSegments(ed, listOf(0.0 to 1.0, 1.5 to 2.0), listOf("one", "One")) }
        assertFails { saveSegments(ed, "parts", withLabels = false, niao = false) }
        main { fillSegments(ed, listOf(0.0 to 1.0), listOf("a")) }
        assertFails { saveSegments(ed, ".", withLabels = false, niao = false, existing = ExistingSegments.Replace) }
        assertContentEquals(before, bytes())
    }

    @Test fun theDrawnLoudnessGoesOnceItIsInTheSound() = timelineUi {
        analysed()
        withTimeout(30_000) { while (main { ed.power == null }) delay(5) }
        main { ed.beginGainStroke(); ed.drawGain(2.0, -30f, 3.0, -30f); ed.endGainStroke() }
        val folder = main { File(ed.workspace.metaDir, "gain") }
        assertEquals(1, folder.list()?.size, "the drawing is kept on disk")
        val before = Wav.decode(bytes())
        main { ed.cleanup.applyDrawnLoudness() }
        idle()
        analysed()
        assertNull(main { ed.gainEdits })
        assertEquals(0, folder.list()?.size ?: 0, "the drawing came back from the disk")
        // the change reaches the very end of the recording
        val after = Wav.decode(bytes())
        fun peak(x: FloatArray) = x.takeLast(160).maxOf { kotlin.math.abs(it) }
        assertTrue(peak(after.samples) < peak(before.samples) * 0.5f, "the end kept its loudness: ${peak(before.samples)} → ${peak(after.samples)}")
    }

    @Test fun phonemesTypedInTheRussianLayoutAreFixedWhenAskedFor() = timelineUi {
        assertEquals("SP", KeyLayout.toEnglish("ЫЗ"))
        assertEquals("ap", KeyLayout.toEnglish("фз"))
        assertEquals("k'", KeyLayout.toEnglish("k'"))
        main { ed.setTypedText(IntervalRef(0, 0), "ЫЗ") }
        assertEquals("ЫЗ", name(0), "off by default")
        main { app.update { it.copy(edit = it.edit.copy(fixKeyLayout = true)) } }
        main { ed.setTypedText(IntervalRef(0, 1), "ЫЗ") }
        assertEquals("SP", name(1))
        assertTrue(main { app.message?.accent == true })
    }
}
