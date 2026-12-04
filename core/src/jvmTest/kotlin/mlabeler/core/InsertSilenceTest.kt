package mlabeler.core

import mlabeler.core.audio.Audio
import mlabeler.core.audio.Wav
import mlabeler.core.audio.WavEdit
import mlabeler.core.edit.Edits
import mlabeler.core.model.IntervalTier
import mlabeler.core.model.LabelDoc
import mlabeler.core.model.Note
import mlabeler.core.model.NoteTier
import mlabeler.core.model.Point
import mlabeler.core.model.PointTier
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Silence put into a WAV file at a frame, and the labels that move with it. */
class InsertSilenceTest {
    private val sr = 8000
    private val n = 8000
    private fun tone() = FloatArray(n) { i -> (0.5 * sin(i * 0.07 + 0.3)).toFloat() }
    private fun wav() = Wav.encode16(Audio(sr, tone()))

    private fun u32(b: ByteArray, i: Int) = (b[i].toLong() and 0xFF) or ((b[i + 1].toLong() and 0xFF) shl 8) or
        ((b[i + 2].toLong() and 0xFF) shl 16) or ((b[i + 3].toLong() and 0xFF) shl 24)

    private fun dataSizeAt(b: ByteArray) = String(b, Charsets.ISO_8859_1).indexOf("data") + 4

    @Test fun theFileGetsLongerWithZerosAtThePlaceAndTheRestUnchanged() {
        val src = WavEdit(wav())
        val out = src.withInsertedSilence(3000, 800)
        val w = WavEdit(out)
        assertEquals(n + 800, w.frames)
        assertEquals(sr, w.sampleRate)
        assertEquals((out.size - 8).toLong(), u32(out, 4), "RIFF size")
        assertEquals((n + 800) * 2L, u32(out, dataSizeAt(out)), "data size")
        for (i in 0 until 3000) assertEquals(src.get(i, 0), w.get(i, 0), "before, sample $i")
        for (i in 3000 until 3800) assertEquals(0f, w.get(i, 0), "inserted, sample $i")
        for (i in 3800 until n + 800) assertEquals(src.get(i - 800, 0), w.get(i, 0), "after, sample $i")
    }

    @Test fun theOriginalBytesAreNotTouchedAndOtherChunksStay() {
        val base = wav()
        val extra = "LIST".encodeToByteArray() + byteArrayOf(4, 0, 0, 0) + "abcd".encodeToByteArray()
        val file = base + extra
        val riff = u32(file, 4) + extra.size
        for (k in 0 until 4) file[4 + k] = (riff shr (8 * k)).toByte()
        val copy = file.copyOf()
        val out = WavEdit(file).withInsertedSilence(100, 50)
        assertTrue(copy.contentEquals(file), "the source file is not changed")
        assertTrue(out.copyOfRange(out.size - extra.size, out.size).contentEquals(extra), "the chunk after the data stays")
        assertEquals((out.size - 8).toLong(), u32(out, 4))
        assertEquals(n + 50, WavEdit(out).frames)
    }

    @Test fun theEndsOfTheFileWork() {
        val src = WavEdit(wav())
        val start = WavEdit(src.withInsertedSilence(0, 100))
        assertEquals(n + 100, start.frames)
        for (i in 0 until 100) assertEquals(0f, start.get(i, 0))
        assertEquals(src.get(0, 0), start.get(100, 0))
        val end = WavEdit(src.withInsertedSilence(n, 100))
        assertEquals(n + 100, end.frames)
        for (i in n until n + 100) assertEquals(0f, end.get(i, 0))
        assertEquals(src.get(n - 1, 0), end.get(n - 1, 0))
        // a place outside the file is taken to its end; nothing to insert gives the same file
        assertEquals(n + 100, WavEdit(src.withInsertedSilence(n + 5000, 100)).frames)
        assertTrue(src.withInsertedSilence(10, 0).contentEquals(wav()))
    }

    private fun same(expected: List<Double>, actual: List<Double>) {
        assertEquals(expected.size, actual.size, actual.toString())
        for (i in expected.indices) assertEquals(expected[i], actual[i], 1e-9, "bound $i of $actual")
    }

    private fun intervals(vararg b: Double) = LabelDoc(listOf(IntervalTier("w", b.toList(), List(b.size - 1) { "p$it" })))
    private fun bounds(d: LabelDoc) = (d.tiers[0] as IntervalTier).bounds

    @Test fun boundariesAfterThePlaceMoveAndOnItStay() {
        val d = intervals(0.0, 1.0, 2.0, 3.0)
        same(listOf(0.0, 1.5, 2.5, 3.5), bounds(Edits.insertTime(d, 0.5, 0.5)))
        // exactly on a boundary: it stays, the later ones move
        same(listOf(0.0, 1.0, 2.5, 3.5), bounds(Edits.insertTime(d, 1.0, 0.5)))
        // inside an interval: it gets longer
        val inside = Edits.insertTime(d, 1.5, 0.5)
        same(listOf(0.0, 1.0, 2.5, 3.5), bounds(inside))
        assertEquals(listOf("p0", "p1", "p2"), (inside.tiers[0] as IntervalTier).texts)
        // at the very start the first boundary stays; at the end nothing moves
        same(listOf(0.0, 1.5, 2.5, 3.5), bounds(Edits.insertTime(d, 0.0, 0.5)))
        same(listOf(0.0, 1.0, 2.0, 3.0), bounds(Edits.insertTime(d, 3.0, 0.5)))
        assertEquals(d, Edits.insertTime(d, 1.0, 0.0))
    }

    @Test fun everyKindOfLayerMoves() {
        val d = LabelDoc(listOf(
            IntervalTier("w", listOf(0.0, 1.0, 2.0), listOf("a", "b")),
            NoteTier("n", listOf(Note(0.0, 1.0, 60.0), Note(1.0, 2.0, 62.0), Note(1.5, 2.0, 64.0))),
            PointTier("p", listOf(Point(0.5, "x"), Point(1.0, "y"), Point(1.5, "z"))),
        ))
        val r = Edits.insertTime(d, 1.0, 0.25)
        same(listOf(0.0, 1.0, 2.25), bounds(r))
        val notes = (r.tiers[1] as NoteTier).notes
        same(listOf(0.0, 1.0, 1.75), notes.map { it.start })
        same(listOf(1.0, 2.25, 2.25), notes.map { it.end })
        assertEquals(listOf(60.0, 62.0, 64.0), notes.map { it.pitch })
        val points = (r.tiers[2] as PointTier).points
        same(listOf(0.5, 1.0, 1.75), points.map { it.time })
        assertEquals(listOf("x", "y", "z"), points.map { it.text })
    }

    @Test fun fittingToTheNewDurationKeepsTheEnd() {
        val d = intervals(0.0, 0.5, 1.0)
        val r = Edits.fitToDuration(Edits.insertTime(d, 0.25, 0.1), 1.1)
        same(listOf(0.0, 0.6, 1.1), bounds(r))
    }
}
