package mlabeler.app

import mlabeler.core.audio.Audio
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.*

class AudioOutTest {
    /** Plays in real time like a sound card: the position runs on the clock while there is queued data. */
    private class FakeLine(val rate: Int, override val bufferFrames: Int = rate * 3 / 100) : PcmLine {
        val out = ArrayList<Short>()
        @Volatile var closed = false
        private var written = 0L
        private var played = 0L
        private var at = System.nanoTime()
        @Synchronized private fun advance() {
            val now = System.nanoTime()
            played = minOf(written, played + (now - at) * rate / 1_000_000_000L)
            at = now
        }
        @Synchronized override fun available(): Int { advance(); return (bufferFrames - (written - played)).toInt() }
        @Synchronized override fun write(data: ByteArray, frames: Int) {
            check(!closed)
            advance()
            check(written - played + frames <= bufferFrames) { "write would block" }
            for (i in 0 until frames) out += ((data[i * 2].toInt() and 0xff) or (data[i * 2 + 1].toInt() shl 8)).toShort()
            written += frames
        }
        // like Java Sound: the position jumps over what was dropped
        @Synchronized override fun flush() { advance(); written = played; out.subList(played.toInt(), out.size).clear() }
        @Synchronized override fun framePosition(): Long { advance(); return played }
        @Synchronized fun snapshot() = out.toList()
        override fun close() { closed = true }
    }

    private fun waitUntil(ms: Long = 3000, condition: () -> Boolean) {
        val deadline = System.nanoTime() + ms * 1_000_000
        while (!condition()) { assertTrue(System.nanoTime() < deadline, "Timed out"); Thread.sleep(2) }
    }

    private fun tone(rate: Int, frames: Int, amp: Double = 0.5) =
        Audio(rate, FloatArray(frames) { (sin(it * 2 * Math.PI * 440 / rate) * amp).toFloat() })

    private fun ms(nanos: Long) = "%.3f".format(nanos / 1e6)

    @Test fun manyPlaysReuseOneLineAndNeverBlockTheCaller() {
        val opened = CopyOnWriteArrayList<FakeLine>()
        val out = AudioOut({ FakeLine(it).also(opened::add) }, 10_000L, 0.003)
        try {
            val audio = tone(48000, 48000)
            var maxPlay = 0L
            var maxStop = 0L
            repeat(50) { i ->
                val a = System.nanoTime(); out.play(audio, i * 100, i * 100 + 2880, false); maxPlay = maxOf(maxPlay, System.nanoTime() - a)
                Thread.sleep(3)
                val b = System.nanoTime(); out.stop(); maxStop = maxOf(maxStop, System.nanoTime() - b)
            }
            out.play(audio, 1000, 20000, false)
            waitUntil { out.position() > 1000 }
            println("AudioOut fake line: max play() ${ms(maxPlay)} ms, max stop() ${ms(maxStop)} ms")
            assertTrue(maxPlay < 5_000_000L && maxStop < 5_000_000L)
            assertEquals(1, opened.size, "The line is opened once for one sample rate")
            out.stop()
            assertFalse(out.isPlaying)
            assertEquals(-1, out.position())
        } finally { out.release() }
        waitUntil { opened.all { it.closed } }
    }

    @Test fun rangesFadeInAndOutAndAreWrittenInFull() {
        lateinit var line: FakeLine
        val out = AudioOut({ FakeLine(it).also { l -> line = l } }, 10_000L, 0.003)
        try {
            val rate = 16000
            val audio = Audio(rate, FloatArray(1600) { 0.5f })
            out.play(audio, 100, 900, false)
            waitUntil { !out.isPlaying }
            val s = line.snapshot()
            val fade = (rate * 0.003).toInt()
            val full = (0.5f * 32767).toInt().toShort()
            assertTrue(s[0] < full / 4, "starts quietly: ${s[0]}")
            assertTrue((1 until fade).all { s[it] >= s[it - 1] }, "fades in")
            assertTrue(s.subList(fade, 800 - fade).all { it == full })
            assertTrue(s[799] < full / 4, "ends quietly: ${s[799]}")
            assertTrue(s.drop(800).all { it == 0.toShort() }, "silence after the range")
        } finally { out.release() }
    }

    @Test fun withFadesOffARangeIsWrittenAsItIsFromTheFirstToTheLastFrame() {
        lateinit var line: FakeLine
        val out = AudioOut({ FakeLine(it).also { l -> line = l } }, 10_000L, 0.003, { false })
        try {
            val rate = 16000
            val audio = Audio(rate, FloatArray(1600) { 0.5f })
            out.play(audio, 100, 900, false)
            waitUntil { !out.isPlaying }
            val s = line.snapshot()
            val full = (0.5f * 32767).toInt().toShort()
            assertTrue(s.subList(0, 800).all { it == full }, "no ramp at the start and none at the end")
            assertTrue(s.drop(800).all { it == 0.toShort() }, "silence after the range")
        } finally { out.release() }
    }

    @Test fun withFadesOffACutOffRangeStopsAtOnceWithoutAFadeOut() {
        lateinit var line: FakeLine
        val out = AudioOut({ FakeLine(it).also { l -> line = l } }, 10_000L, 0.003, { false })
        try {
            val audio = Audio(8000, FloatArray(80000) { 0.5f })
            out.play(audio, 0, 80000, true)
            waitUntil { out.position() > 400 }
            out.stop()
            Thread.sleep(150)
            val s = line.snapshot()
            val full = (0.5f * 32767).toInt().toShort()
            assertTrue(s.isNotEmpty())
            assertTrue(s.all { it == full }, "only the sound as it is: no ramp in, no ramp out")
        } finally { out.release() }
    }

    @Test fun replacingARangeFadesTheOldOneAndCountsFromTheNewStart() {
        lateinit var line: FakeLine
        val out = AudioOut({ FakeLine(it).also { l -> line = l } }, 10_000L, 0.003)
        try {
            val audio = Audio(8000, FloatArray(80000) { 0.5f })
            out.play(audio, 0, 80000, true)
            waitUntil { out.position() > 400 }
            out.play(audio, 50000, 50100, true)
            // a loop of 100 frames: the position stays inside it
            waitUntil { line.framePosition() > 2000 }
            repeat(20) { assertTrue(out.position() in 50000 until 50100, "position ${out.position()}"); Thread.sleep(3) }
            val s = line.snapshot()
            // nowhere a jump from full level to silence or back: the steps are limited by the fades
            val step = s.zipWithNext { a, b -> abs(a - b) }.maxOrNull() ?: 0
            assertTrue(step < 32767 / 2 / 10, "largest step $step")
            out.stop()
            assertEquals(-1, out.position())
        } finally { out.release() }
    }

    @Test fun newRateReopensAndIdleLineIsClosed() {
        val opened = CopyOnWriteArrayList<FakeLine>()
        val out = AudioOut({ FakeLine(it).also(opened::add) }, 150L, 0.003)
        try {
            out.play(tone(16000, 1600), 0, 400, false)
            waitUntil { !out.isPlaying }
            out.play(tone(16000, 1600), 0, 400, false)
            waitUntil { !out.isPlaying }
            assertEquals(1, opened.size)
            out.play(tone(44100, 4410), 0, 400, false)
            waitUntil { !out.isPlaying }
            assertEquals(listOf(16000, 44100), opened.map { it.rate })
            assertTrue(opened[0].closed)
            waitUntil { opened[1].closed }
            out.play(tone(44100, 4410), 0, 400, false)
            waitUntil { opened.size == 3 }
        } finally { out.release() }
    }

    @Test fun writerFailuresAreReportedAndEndPlayback() {
        val before = PlaybackProblems.report
        val errors = CopyOnWriteArrayList<Throwable>()
        PlaybackProblems.report = { errors += it }
        val attempts = AtomicInteger()
        val out = AudioOut({ attempts.incrementAndGet(); error("no device") }, 10_000L, 0.003)
        try {
            out.play(tone(16000, 1600), 0, 1600, false)
            waitUntil { !out.isPlaying }
            assertEquals(1, errors.size)
            assertEquals(-1, out.position())
            assertFailsWith<IllegalArgumentException> { out.play(tone(16000, 10), 0, 11, false) }
            out.play(tone(16000, 10), 4, 4, true)
            assertFalse(out.isPlaying)
            assertEquals(1, attempts.get())
        } finally { out.release(); PlaybackProblems.report = before }
    }

    /** The same on the real sound card; skipped when the test machine has none. */
    @Test fun realDeviceStartsAtOnce() {
        val available = runCatching {
            val fmt = AudioFormat(44100f, 16, 1, true, false)
            AudioSystem.getSourceDataLine(fmt).apply { open(fmt); close() }
        }.isSuccess
        if (!available) { println("AudioOut real device: skipped, no audio output in this JVM"); return }
        val before = PlaybackProblems.report
        val errors = CopyOnWriteArrayList<Throwable>()
        PlaybackProblems.report = { errors += it }
        val out = AudioOut()
        try {
            // nearly silent, the test should not be heard
            val audio = tone(44100, 44100, amp = 0.001)
            var maxPlay = 0L
            var maxStop = 0L
            var firstSound = Long.MAX_VALUE
            repeat(50) { i ->
                val a = System.nanoTime(); out.play(audio, i * 200, i * 200 + 2646, false); maxPlay = maxOf(maxPlay, System.nanoTime() - a)
                Thread.sleep(5)
                val b = System.nanoTime(); out.stop(); maxStop = maxOf(maxStop, System.nanoTime() - b)
            }
            val t = System.nanoTime()
            out.play(audio, 1000, 40000, false)
            while (out.position() <= 1000 && System.nanoTime() - t < 2_000_000_000L) Thread.sleep(1)
            if (out.position() > 1000) firstSound = System.nanoTime() - t
            println("AudioOut real device: max play() ${ms(maxPlay)} ms, max stop() ${ms(maxStop)} ms, position moves ${ms(firstSound)} ms after play()")
            assertTrue(errors.isEmpty(), errors.toString())
            assertTrue(maxPlay < 5_000_000L && maxStop < 5_000_000L)
            assertTrue(firstSound < 500_000_000L, "position did not advance")
            Thread.sleep(100)
            val p = out.position()
            assertTrue(p in 1001 until 40000, "position $p")
            out.stop()
            assertFalse(out.isPlaying)
            assertEquals(-1, out.position())
        } finally { out.release(); PlaybackProblems.report = before }
    }
}
