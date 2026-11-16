package mlabeler.core

import mlabeler.core.audio.Audio
import mlabeler.core.audio.Wav
import mlabeler.core.io.ByteArraySource
import mlabeler.core.io.ByteSource
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WavStreamTest {
    /** Gives at most [step] bytes per read, as a file or a pipe may. */
    private class Trickle(bytes: ByteArray, private val step: Int, private val known: Boolean = true) : ByteSource {
        private val inner = ByteArraySource(bytes)
        override val length = if (known) bytes.size.toLong() else -1L
        override fun read(buf: ByteArray, off: Int, len: Int) = inner.read(buf, off, minOf(len, step))
        override fun close() = Unit
    }

    private fun le(v: Long, n: Int) = ByteArray(n) { (v shr (8 * it)).toByte() }

    /** A stereo 24-bit WAV with an odd-sized LIST chunk before the data. */
    private fun stereo24(frames: Int, rate: Int = 8000, claimed: Long? = null): ByteArray {
        val fmt = le(1, 2) + le(2, 2) + le(rate.toLong(), 4) + le(rate * 6L, 4) + le(6, 2) + le(24, 2)
        val list = "abc".encodeToByteArray()
        val data = ByteArray(frames * 6)
        for (f in 0 until frames) {
            val l = (f * 100) - 4_000_000
            val r = -(f * 100)
            le(l.toLong(), 3).copyInto(data, f * 6)
            le(r.toLong(), 3).copyInto(data, f * 6 + 3)
        }
        val body = "WAVE".encodeToByteArray() +
            "fmt ".encodeToByteArray() + le(fmt.size.toLong(), 4) + fmt +
            "LIST".encodeToByteArray() + le(list.size.toLong(), 4) + list + byteArrayOf(0) +
            "data".encodeToByteArray() + le(claimed ?: data.size.toLong(), 4) + data
        return "RIFF".encodeToByteArray() + le(body.size.toLong(), 4) + body
    }

    @Test fun streamedDecodeMatchesWholeFile() {
        val bytes = stereo24(70_000)
        val whole = Wav.decode(bytes)
        val streamed = Wav.decode(Trickle(bytes, 777))
        assertEquals(2, streamed.channels)
        assertEquals(70_000, streamed.samples.size)
        for (i in whole.samples.indices) assertEquals(whole.samples[i], streamed.samples[i])
        val f = 12_345
        val expected = (((f * 100) - 4_000_000) / 8388608f + (-(f * 100)) / 8388608f) / 2
        assertTrue(abs(streamed.samples[f] - expected) < 1e-6f)
    }

    @Test fun headerClaimingMoreThanTheFileHoldsReadsWhatIsThere() {
        val bytes = stereo24(1000, claimed = 0xFFFFFFFFL)
        assertEquals(1000, Wav.decode(Trickle(bytes, 100)).samples.size)
        // unknown length (a pipe): stops at the end of the data
        assertEquals(1000, Wav.decode(Trickle(bytes, 100, known = false)).samples.size)
    }

    @Test fun durationFromTheHeaderOnly() {
        val bytes = stereo24(16_000)
        assertEquals(2.0, Wav.duration(Trickle(bytes, 50)))
        assertNull(Wav.duration(ByteArraySource("not a wav file at all".encodeToByteArray())))
    }

    @Test fun notAWavIsTold() {
        assertNull(Wav.decodeIfWav(ByteArraySource(ByteArray(100))))
        val sixteen = Wav.encode16(Audio(8000, FloatArray(800) { (it % 50) / 100f }))
        assertEquals(800, Wav.decodeIfWav(Trickle(sixteen, 3))!!.samples.size)
    }
}
