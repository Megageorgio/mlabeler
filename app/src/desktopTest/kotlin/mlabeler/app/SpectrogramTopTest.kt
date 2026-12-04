package mlabeler.app

import mlabeler.app.ui.renderSpectrogram
import mlabeler.core.dsp.Spectrogram
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The spectrogram is computed up to 24 kHz; the setting of the highest frequency only crops the picture. */
class SpectrogramTopTest {
    private fun tone(rate: Int, seconds: Int) = FloatArray(rate * seconds) { (0.3 * sin(it * 2 * PI * 3000 / rate) + 0.2 * sin(it * 2 * PI * 15000 / rate)).toFloat() }

    private fun build(samples: FloatArray, rate: Int, top: Double): Spectrogram {
        val b = Spectrogram.Builder(samples, rate, hopSeconds = 0.0025, windowSeconds = 0.025, bands = 192, maxFreq = top, minDb = -100f, maxDb = -10f)
        b.fill(0, b.frames)
        b.setReady(b.frames)
        return b.result
    }

    @Test fun theTopFollowsTheFileUpToHalfTheSampleRate() {
        val s48 = build(tone(48000, 2), 48000, 24000.0)
        val s441 = build(tone(44100, 2), 44100, 24000.0)
        val s16 = build(tone(16000, 2), 16000, 24000.0)
        assertEquals(24000.0, s48.maxFreq)
        assertEquals(22050.0, s441.maxFreq)
        assertEquals(8000.0, s16.maxFreq)
    }

    @Test fun theSettingCropsThePictureByTheSmallerOfItAndTheSpectrogramTop() {
        val lut = IntArray(256) { it }
        for ((rate, top) in listOf(48000 to 24000.0, 44100 to 22050.0)) {
            val spec = build(tone(rate, 2), rate, 24000.0)
            val whole = assertNotNull(renderSpectrogram(spec, 0.0, 100.0, 100, 24000f, lut))
            assertEquals(192, whole.height, "24 kHz setting on $rate Hz shows every row (top $top)")
            val over = assertNotNull(renderSpectrogram(spec, 0.0, 100.0, 100, 24000f, lut))
            assertEquals(whole.height, over.height)
            val eight = assertNotNull(renderSpectrogram(spec, 0.0, 100.0, 100, 8000f, lut))
            assertTrue(eight.height in 100 until 192, "8 kHz crops: ${eight.height} rows at $rate Hz")
        }
    }

    /** Same work for the same file: only the band edges move, so time and memory do not depend on the top. */
    @Test fun costOfTheHigherTop() {
        val rate = 48000
        val samples = tone(rate, 120)
        fun run(top: Double): Pair<Long, Long> {
            System.gc()
            val m0 = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()
            val t = System.nanoTime()
            val s = build(samples, rate, top)
            val ms = (System.nanoTime() - t) / 1_000_000
            val m1 = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()
            println("Spectrogram 120 s at 48 kHz, top ${top.toInt()}: ${ms} ms, picture ${s.data.size / 1024} KB, heap growth ${(m1 - m0) / 1024} KB")
            return ms to s.data.size.toLong()
        }
        run(16000.0) // warm-up
        val a = run(16000.0)
        val b = run(24000.0)
        assertEquals(a.second, b.second, "the picture takes the same memory")
        assertTrue(b.first < a.first * 2 + 200, "24 kHz costs about the same time as 16 kHz: ${a.first} ms vs ${b.first} ms")
    }
}
