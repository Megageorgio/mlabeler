package mlabeler.core

import mlabeler.core.dsp.Peaks
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

class PeaksRangeTest {
    /** rangeInto is what range gives, without a Pair per call; and both match a plain scan of the samples. */
    @Test fun rangeIntoMatchesRangeAndAScan() {
        val rnd = Random(7)
        val samples = FloatArray(200_000) { rnd.nextFloat() * 2 - 1 }
        val peaks = Peaks.build(samples, 16000)
        val lo = FloatArray(3)
        val hi = FloatArray(3)
        repeat(2000) {
            val from = rnd.nextInt(-100, samples.size + 100)
            val to = from + rnd.nextInt(-5, 60_000)
            val at = rnd.nextInt(3)
            peaks.rangeInto(samples, from, to, lo, hi, at)
            val (rl, rh) = peaks.range(samples, from, to)
            assertEquals(rl, lo[at])
            assertEquals(rh, hi[at])
            val a = from.coerceIn(0, samples.size)
            val b = to.coerceIn(0, samples.size)
            if (b - a < 64) {
                // short spans are scanned sample by sample: exact
                var sl = if (b > a) Float.MAX_VALUE else 0f
                var sh = if (b > a) -Float.MAX_VALUE else 0f
                for (i in a until b) { sl = minOf(sl, samples[i]); sh = maxOf(sh, samples[i]) }
                assertEquals(sl, lo[at])
                assertEquals(sh, hi[at])
            }
        }
    }

    @Test fun emptyRangeIsZero() {
        val samples = FloatArray(1000) { 0.5f }
        val peaks = Peaks.build(samples, 16000)
        val lo = floatArrayOf(9f)
        val hi = floatArrayOf(9f)
        peaks.rangeInto(samples, 500, 500, lo, hi, 0)
        assertEquals(0f, lo[0]); assertEquals(0f, hi[0])
        peaks.rangeInto(samples, 2000, 3000, lo, hi, 0)
        assertEquals(0f, lo[0]); assertEquals(0f, hi[0])
        assertEquals(0f to 0f, peaks.range(samples, 10, 5))
    }
}
