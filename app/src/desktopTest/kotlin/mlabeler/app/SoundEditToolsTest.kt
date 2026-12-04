package mlabeler.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import mlabeler.app.state.Cleanup
import mlabeler.app.ui.Commands
import mlabeler.app.ui.fillSegments
import mlabeler.app.ui.saveSegments
import mlabeler.core.audio.Audio
import mlabeler.core.audio.Wav
import mlabeler.core.audio.WavEdit
import mlabeler.core.model.IntervalTier
import java.io.File
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.*

/**
 * Sound editing after the tester's notes: silencing up to the file's own start or end leaves nothing there; brush
 * strokes add up and Ctrl+Z / Ctrl+Y take them back and bring them one by one; cutting into segments works in
 * sound editing and cuts the changed sound.
 */
class SoundEditToolsTest {
    private val sr = 8000
    private val n = 8000
    private fun tone() = FloatArray(n) { i -> (0.5 * sin(i * 0.07 + 0.3)).toFloat() }

    private fun silenced(range: Pair<Double, Double>): WavEdit =
        WavEdit(Wav.encode16(Audio(sr, tone()))).also { Cleanup.silenceChannel(it, 0, range) }

    @Test fun silencingToTheEndOfTheFileLeavesNoSoundThere() {
        val fade = sr / 200 // 5 ms toward the sound that stays before the part
        for (range in listOf(0.9 to 1.0, 0.9 to 0.9996, 0.9 to 1.3)) {
            val w = silenced(range)
            for (i in 7200 + fade until n) assertEquals(0f, w.get(i, 0), "sample $i of $range")
            assertEquals(0f, w.get(n - 1, 0), "the last sample of $range")
            // the side next to the sound that stays still fades, and the sound before is untouched
            assertTrue(abs(w.get(7200, 0)) > 0f, "a fade at the start of $range")
            val orig = WavEdit(Wav.encode16(Audio(sr, tone())))
            for (i in 0 until 7200) assertEquals(orig.get(i, 0), w.get(i, 0))
        }
    }

    @Test fun silencingFromTheStartOfTheFileLeavesNoSoundThere() {
        val fade = sr / 200
        for (range in listOf(0.0 to 0.1, 0.0004 to 0.1, -0.2 to 0.1)) {
            val w = silenced(range)
            for (i in 0 until 800 - fade) assertEquals(0f, w.get(i, 0), "sample $i of $range")
            assertEquals(0f, w.get(0, 0), "the first sample of $range")
            assertTrue(abs(w.get(799, 0)) > 0f, "a fade at the end of $range")
        }
        val all = silenced(0.0 to 1.0)
        for (i in 0 until n) assertEquals(0f, all.get(i, 0), "sample $i of the whole file")
    }

    @Test fun silencingInsideTheFileStillFadesAtBothSides() {
        val w = silenced(0.4 to 0.5)
        val orig = WavEdit(Wav.encode16(Audio(sr, tone())))
        assertTrue(abs(w.get(3200, 0)) > 0f && abs(w.get(3999, 0)) > 0f)
        for (i in 3200 + 40 until 4000 - 40) assertEquals(0f, w.get(i, 0))
        assertEquals(orig.get(3199, 0), w.get(3199, 0))
        assertEquals(orig.get(4000, 0), w.get(4000, 0))
    }

    @Test fun brushStrokesAddUpAndAreUndoneOneByOne() = timelineUi {
        main { ed.soundMode = true; ed.brush = true }
        render()
        assertTrue(g.specBottom > g.specTop, "the spectrogram is shown")
        val y = (g.specTop + g.specBottom) / 2
        fun span() = ed.spectralMask.span()
        drag(Offset(100f, y), Offset(200f, y))
        val one = main { span() } ?: fail("the first stroke painted nothing")
        drag(Offset(450f, y), Offset(500f, y))
        val two = main { span() }!!
        drag(Offset(750f, y), Offset(800f, y))
        val three = main { span() }!!
        // every stroke adds: the first one is still there
        assertEquals(one.first, two.first, 1e-9)
        assertEquals(one.first, three.first, 1e-9)
        assertTrue(two.second > 450 / TimelineHarness.PPS && three.second > 750 / TimelineHarness.PPS)
        // an erasing stroke (the right button) adds a step too
        val dabs = main { ed.spectralMask.dabs.size }
        drag(Offset(460f, y), Offset(480f, y), b = androidx.compose.ui.input.pointer.PointerButton.Secondary)
        assertTrue(main { ed.spectralMask.dabs.size } > dabs)
        assertTrue(main { ed.spectralMask.dabs.drop(dabs).all { it.erase } })

        main { assertTrue(Commands.undo.enabled(ed)); Commands.undo.run(ed, app) }
        assertEquals(dabs, main { ed.spectralMask.dabs.size })
        main { Commands.undo.run(ed, app) }
        assertEquals(two, main { span() })
        main { Commands.undo.run(ed, app) }
        assertEquals(one, main { span() })
        main { assertTrue(Commands.redo.enabled(ed)); Commands.redo.run(ed, app) }
        assertEquals(two, main { span() })
        main { Commands.undo.run(ed, app); Commands.undo.run(ed, app) }
        assertNull(main { span() })
        assertFalse(main { ed.canUndoBrush })
        // nothing else was undone: the labels and the sound are as they were
        assertFalse(main { ed.canUndo })

        // Esc clears the whole selection; it is not a step of its own
        drag(Offset(100f, y), Offset(200f, y))
        drag(Offset(300f, y), Offset(350f, y))
        key(Key.Escape)
        assertNull(main { span() })
        assertFalse(main { ed.canUndoBrush || ed.canRedoBrush })
    }

    @Test fun theBrushShowsItsSoftEdge() = timelineUi({ it.copy(clean = it.clean.copy(brushSize = 40f, brushSoftness = 0.7f)) }) {
        main { ed.soundMode = true; ed.brush = true }
        withTimeout(30_000) { while (main { ed.spectrogram == null }) delay(10) }
        repeat(3) { render(); delay(5) }
        // away from the line of the tone on the spectrogram
        val y = g.specTop + (g.specBottom - g.specTop) * 0.3f
        val bare = render()
        hover(Offset(500f, y))
        val shot = shot("w3-brush-cursor")
        main { ed.app.update { it.copy(clean = it.clean.copy(brushSoftness = 0f)) } }
        shot("w3-brush-cursor-hard")
        main { ed.app.update { it.copy(clean = it.clean.copy(brushSoftness = 0.7f)) } }
        assertTrue(shot.isFile)
        val img = render()
        fun px(i: org.jetbrains.skia.Image, x: Int, yy: Int): Int {
            val bmp = org.jetbrains.skia.Bitmap(); bmp.allocN32Pixels(i.width, i.height); i.readPixels(bmp, 0, 0)
            return bmp.getColor(x, yy)
        }
        // inside the hard core, in the soft edge and outside the brush
        val yi = y.toInt()
        assertNotEquals(px(bare, 505, yi), px(img, 505, yi), "the core is tinted")
        assertNotEquals(px(bare, 530, yi), px(img, 530, yi), "the soft edge is tinted")
        assertEquals(px(bare, 560, yi), px(img, 560, yi), "outside the brush nothing changes")
    }

    @Test fun segmentsAreCutInSoundEditingFromTheChangedSound() = timelineUi {
        main { ed.soundMode = true }
        // a change of the sound first: the first second becomes silence
        main { ed.cleanup.silence(0.0 to 1.0) }
        withTimeout(20_000) { while (main { ed.cleanup.busy }) delay(10) }
        main { fillSegments(ed, listOf(0.0 to 1.0, 1.5 to 2.5)) }
        val lane = main { ed.doc!!.tiers[0] } as IntervalTier
        assertEquals("segments", lane.name)
        assertEquals(listOf("a_01", "a_02"), lane.texts.filter { it.isNotBlank() })

        val (count, base) = saveSegments(ed, "a_parts", withLabels = true, niao = false)
        assertEquals(2, count)
        val dir = File(base)
        val first = dir.resolve("a_01.wav")
        val second = dir.resolve("a_02.wav")
        assertTrue(first.isFile && second.isFile && dir.resolve("a_01.lab").isFile, dir.list()?.toList().toString())
        val a = Wav.decode(first.readBytes())
        assertEquals(a.sampleRate, a.samples.size, "one second")
        // (its last 5 ms fade toward the sound after the silenced part)
        assertTrue(a.samples.dropLast(a.sampleRate / 200).all { it == 0f }, "cut from the silenced sound")
        val b = Wav.decode(second.readBytes())
        assertTrue(b.samples.any { abs(it) > 0.1f }, "the rest keeps its sound")
    }

    // ---------- cutting out at the edge of the file leaves nothing mixed in ----------

    private fun cutOf(range: Pair<Double, Double>): Pair<WavEdit, ByteArray> {
        val w = WavEdit(Wav.encode16(Audio(sr, tone())))
        val (from, to) = Cleanup.cutSpan(range, w)
        return w to w.withoutFrames(from, to, Cleanup.cutFade(w, from, to))
    }

    @Test fun cuttingToTheEndOfTheFileMixesNothingIntoTheNewEnd() {
        val orig = WavEdit(Wav.encode16(Audio(sr, tone())))
        // the last two are within 1 ms of the end: taken to it
        for (range in listOf(0.9 to 1.0, 0.9 to 0.9996, 0.9 to 1.3)) {
            val (_, out) = cutOf(range)
            val w = WavEdit(out)
            assertEquals(7200, w.frames, "length after $range")
            for (i in 0 until 7200) assertEquals(orig.get(i, 0), w.get(i, 0), "sample $i after $range")
        }
    }

    @Test fun cuttingFromTheStartOfTheFileLeavesTheRestAsItWas() {
        val orig = WavEdit(Wav.encode16(Audio(sr, tone())))
        for (range in listOf(0.0 to 0.1, 0.0004 to 0.1, -0.2 to 0.1)) {
            val (_, out) = cutOf(range)
            val w = WavEdit(out)
            assertEquals(7200, w.frames, "length after $range")
            for (i in 0 until 7200) assertEquals(orig.get(i + 800, 0), w.get(i, 0), "sample $i after $range")
        }
    }

    @Test fun cuttingInsideTheFileStillCrossfadesTheJoin() {
        val orig = WavEdit(Wav.encode16(Audio(sr, tone())))
        val (w0, out) = cutOf(0.4 to 0.5)
        assertEquals(40, Cleanup.cutFade(w0, 3200, 4000 - 800), "5 ms in the middle")
        val w = WavEdit(out)
        assertEquals(7200, w.frames)
        assertEquals(orig.get(0, 0), w.get(0, 0))
        assertEquals(orig.get(4000, 0), w.get(3200, 0), "the sound after the cut follows")
        assertTrue((3200 - 40 until 3200).any { w.get(it, 0) != orig.get(it, 0) }, "the join is mixed as before")
    }

    private suspend fun TimelineHarness.idle() = withTimeout(20_000) { while (main { ed.cleanup.busy }) delay(10) }
    private suspend fun TimelineHarness.file() = main { WavEdit(ed.workspace.fs.read(ed.item!!.audioPath)) }
    private suspend fun TimelineHarness.bounds() = main { (ed.doc!!.tiers[0] as IntervalTier).bounds.toList() }

    @Test fun cuttingTheEndOfTheRecordingKeepsTheRestSampleForSample() = timelineUi {
        val before = file()
        main { ed.cleanup.cut(2.7 to 3.0) }
        idle()
        val after = file()
        assertEquals(before.frames - 4800, after.frames)
        for (i in 0 until after.frames) assertEquals(before.get(i, 0), after.get(i, 0), "sample $i")
    }

    // ---------- silence put into the recording ----------

    @Test fun silenceIsPutInAndTheLabelsMoveAndUndoBringsItAllBack() = timelineUi {
        val before = file()
        val sr0 = before.sampleRate
        val b0 = bounds()
        main { ed.cleanup.insertSilence(0.45, 0.5) } // inside the second phoneme
        idle()
        val after = file()
        val add = (0.5 * sr0).toInt()
        val at = (0.45 * sr0).toInt()
        assertEquals(before.frames + add, after.frames)
        for (i in 0 until at) assertEquals(before.get(i, 0), after.get(i, 0), "before the place, sample $i")
        for (i in at until at + add) assertEquals(0f, after.get(i, 0), "inserted, sample $i")
        for (i in at + add until after.frames) assertEquals(before.get(i - add, 0), after.get(i, 0), "after the place, sample $i")
        val b1 = bounds()
        assertEquals(b0.size, b1.size)
        for (k in b0.indices) {
            val expected = if (b0[k] > 0.45 + 1e-6) b0[k] + 0.5 else b0[k]
            assertEquals(expected, b1[k], 1e-6, "boundary $k")
        }
        assertEquals(b0.last() + 0.5, b1.last(), 1e-6, "the labels end where the recording does")
        assertTrue(main { ed.cleanup.hasOriginal() }, "the original is kept")
        assertTrue(main { ed.cleanup.canUndo })

        main { ed.cleanup.undo() }
        idle()
        val back = file()
        assertEquals(before.frames, back.frames)
        for (i in 0 until back.frames) assertEquals(before.get(i, 0), back.get(i, 0), "undone, sample $i")
        assertEquals(b0, bounds())
    }

    @Test fun silenceOnABoundaryLeavesItInPlace() = timelineUi {
        val b0 = bounds()
        val on = b0[3]
        main { ed.cleanup.insertSilence(on, 0.2) }
        idle()
        val b1 = bounds()
        for (k in 0..3) assertEquals(b0[k], b1[k], 1e-6, "boundary $k stays")
        for (k in 4 until b0.size) assertEquals(b0[k] + 0.2, b1[k], 1e-6, "boundary $k moves")
    }

    // ---------- folding sections of the sound tools ----------

    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    @Test fun foldedSectionsAreKeptInTheSettings() {
        val s = mlabeler.app.state.AppSettings().let { it.copy(layout = it.layout.copy(cleanFolded = setOf("noise", "silence"))) }
        val back = json.decodeFromString(mlabeler.app.state.AppSettings.serializer(), json.encodeToString(mlabeler.app.state.AppSettings.serializer(), s))
        assertEquals(setOf("noise", "silence"), back.layout.cleanFolded)
        assertTrue(mlabeler.app.state.AppSettings().layout.cleanFolded.isEmpty(), "nothing is folded by default")
    }

    @Test fun settingsSavedByOlderVersionsStillRead() {
        val old = json.decodeFromString(mlabeler.app.state.AppSettings.serializer(),
            """{"language":"ru","layout":{"showInspector":false,"inspectorFolded":["tiers"],"tiersOnTop":true},"clean":{"gainDb":6.0}}""")
        assertTrue(old.layout.cleanFolded.isEmpty())
        assertEquals(setOf("tiers"), old.layout.inspectorFolded)
        assertEquals(6f, old.clean.gainDb)
        assertEquals(500f, old.clean.silenceMs, "the length of the inserted silence has its default")
    }
}
