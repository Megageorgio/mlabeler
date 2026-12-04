package mlabeler.app

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import mlabeler.core.audio.Audio
import kotlin.test.*

class AndroidAudioPlayerTest {
    private class Device(
        override val bufferFrames: Int = 4096,
        val maxWrite: Int = Int.MAX_VALUE,
        val stall: Boolean = false,
        val failure: Boolean = false,
        val brokenStop: Boolean = false,
    ) : PlaybackTrack {
        val samples = ArrayList<Short>()
        val writes = AtomicInteger()
        val released = CountDownLatch(1)
        val releases = AtomicInteger()
        val plays = AtomicInteger()
        @Volatile var accepted = 0L
        @Volatile var flushes = 0
        @Volatile var playedOverride: Int? = null
        override fun play() { plays.incrementAndGet() }
        override fun write(data: ShortArray, offset: Int, count: Int): Int {
            val call = writes.incrementAndGet()
            if (failure) return -6
            if (stall || call % 3 == 0) return 0
            val n = minOf(count, maxWrite)
            // Model a non-blocking partial write. Capture only a bounded prefix for loop tests.
            synchronized(samples) { for (i in offset until offset+n) if (samples.size < 100_000) samples.add(data[i]) }
            accepted += n
            return n
        }
        override fun head(): Int = playedOverride ?: if (accepted < bufferFrames) 0 else accepted.toInt()
        override fun pause() {}
        // A real AudioTrack drops what is queued and restarts its frame counter.
        val cuts = CopyOnWriteArrayList<Int>()
        override fun flush() { cuts += synchronized(samples) { samples.size }; flushes++; accepted = 0 }
        override fun stop() { if (brokenStop) error("device gone") }
        override fun release() { releases.incrementAndGet(); released.countDown() }
        fun waitForRelease() { assertTrue(released.await(4, TimeUnit.SECONDS), "Track was not released") }
        fun snapshot() = synchronized(samples) { samples.toList() }
    }
    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 3_000_000_000L
        while (!condition()) { assertTrue(System.nanoTime() < deadline, "Timed out"); Thread.sleep(2) }
    }
    /** An idle track is let go quickly, so a test does not wait the ten seconds of the real player. */
    private fun player(create: (Int) -> PlaybackTrack, onFailure: (Exception) -> Unit = {}) =
        AndroidAudioPlayer(create, onFailure, idleMillis = 120L)

    @Test fun shortSelectionStartsWithoutLeadingSilenceAndWaitsForTheDevice() {
        val device = Device(maxWrite = 31)
        val errors = CopyOnWriteArrayList<Exception>()
        val player = player({ device }, errors::add)
        val audio = Audio(48000, FloatArray(20) { (it+1)/100f })
        device.playedOverride = 0
        player.play(audio, 5, 12, false)
        waitUntil { device.accepted >= device.bufferFrames + 7 }
        assertTrue(player.isPlaying, "Writing the selection is not the same as playing it")
        device.playedOverride = 7
        waitUntil { !player.isPlaying }
        assertEquals(-1, player.position())
        assertTrue(errors.isEmpty())
        val fade = 3 // 3 ms at 48 kHz is longer than half of a seven-frame selection
        val expected = (5 until 12).map { (audio.samples[it]*32767).toInt().toShort() }
        val got = device.snapshot().take(7)
        assertEquals(expected.size, got.size)
        // only the ends are quieter: no silence is inserted before the selection
        for (i in got.indices) {
            if (i in fade until 7 - fade) assertEquals(expected[i], got[i], "frame $i")
            else assertTrue(got[i] > 0 && got[i] <= expected[i], "frame $i faded: ${got[i]} of ${expected[i]}")
        }
        assertTrue(device.snapshot().drop(7).all { it == 0.toShort() })
        assertTrue(device.accepted >= device.bufferFrames)
        // the track stays open for the next sound, and is let go once nothing plays
        device.waitForRelease()
        assertEquals(1, device.releases.get())
    }

    @Test fun withFadesOffASelectionIsPlayedAsItIs() {
        val device = Device(maxWrite = 31)
        val player = AndroidAudioPlayer({ device }, {}, idleMillis = 120L, fadesOn = { false })
        val audio = Audio(48000, FloatArray(20) { (it + 1) / 100f })
        device.playedOverride = 0
        player.play(audio, 5, 12, false)
        waitUntil { device.accepted >= device.bufferFrames + 7 }
        device.playedOverride = 7
        waitUntil { !player.isPlaying }
        val expected = (5 until 12).map { (audio.samples[it] * 32767).toInt().toShort() }
        assertEquals(expected, device.snapshot().take(7), "no ramp at either edge")
        device.waitForRelease()
    }

    @Test fun partialWritesDoNotTruncateOrDuplicateLongRecordings() {
        val device = Device(bufferFrames = 64, maxWrite = 127)
        val errors = CopyOnWriteArrayList<Exception>()
        val player = player({ device }, errors::add)
        val samples = FloatArray(48_000) { ((it % 211)-105)/110f } // Three seconds, not a one-second cap.
        player.play(Audio(16000, samples), 0, samples.size, false)
        waitUntil { !player.isPlaying }
        assertTrue(errors.isEmpty())
        val fade = (16000 * 0.003).toInt()
        val expected = samples.map { (it*32767).toInt().toShort() }
        val got = device.snapshot()
        assertEquals(expected.subList(fade, samples.size - fade), got.subList(fade, samples.size - fade))
        assertEquals(samples.size + device.bufferFrames.toLong(), device.accepted)
        device.waitForRelease()
    }

    @Test fun oneFrameLoopRepeatsContinuouslyAndStopsWithoutJoiningTheWriter() {
        val device = Device(bufferFrames = 64, maxWrite = 13)
        val player = player({ device })
        player.play(Audio(44100, floatArrayOf(0.25f)), 0, 1, true)
        waitUntil { device.accepted >= 4096 }
        assertTrue(player.isPlaying)
        assertEquals(0, player.position())
        val before = System.nanoTime()
        player.stop()
        assertTrue(System.nanoTime() - before < 100_000_000L)
        device.waitForRelease()
        assertTrue(device.snapshot().all { it == (0.25f*32767).toInt().toShort() })
        assertFalse(player.isPlaying)
    }

    @Test fun emptyAndInvalidSelectionsDoNotOpenAudioHardware() {
        val created = AtomicInteger()
        val player = player({ created.incrementAndGet(); Device() })
        val a = Audio(16000, FloatArray(10))
        player.play(a, 4, 4, true)
        assertFalse(player.isPlaying)
        assertFailsWith<IllegalArgumentException> { player.play(a, -1, 3, false) }
        assertFailsWith<IllegalArgumentException> { player.play(a, 0, 11, false) }
        assertFailsWith<IllegalArgumentException> { player.play(a, 6, 2, false) }
        assertEquals(0, created.get())
    }

    @Test fun rapidReplacementReusesOneTrackAndKeepsTheNewSession() {
        val devices = CopyOnWriteArrayList<Device>()
        val player = player({ Device(stall = true).also(devices::add) })
        try {
            var maxPlay = 0L
            var maxStop = 0L
            repeat(40) { i ->
                val t = System.nanoTime()
                player.play(Audio(16000, FloatArray(100)), i, 100, true)
                maxPlay = maxOf(maxPlay, System.nanoTime() - t)
                assertEquals(i, player.position())
            }
            waitUntil { devices.size == 1 }
            Thread.sleep(50)
            // one track for all of them: building an AudioTrack per play was the delay this replaces
            assertEquals(1, devices.size)
            assertTrue(player.isPlaying)
            assertEquals(39, player.position())
            val t = System.nanoTime()
            player.stop()
            maxStop = maxOf(maxStop, System.nanoTime() - t)
            println("AndroidAudioPlayer: max play() ${maxPlay/1e6} ms, max stop() ${maxStop/1e6} ms")
            assertTrue(maxPlay < 5_000_000L && maxStop < 5_000_000L, "play $maxPlay ns, stop $maxStop ns")
            assertEquals(-1, player.position())
            devices.last().waitForRelease()
        } finally { player.release() }
    }

    @Test fun aReplacingSoundIsCutAtOnceAndFadesIn() {
        val device = Device(bufferFrames = 256)
        device.playedOverride = 0 // the device holds on to everything: the first sound is still queued
        val player = player({ device })
        try {
            val audio = Audio(16000, FloatArray(8000) { 0.5f })
            player.play(audio, 0, 8000, false)
            waitUntil { device.accepted >= 8000 }
            player.play(audio, 4000, 8000, false)
            waitUntil { device.flushes == 1 && device.accepted >= 256 }
            val cut = device.cuts.single()
            val s = device.snapshot()
            val full = (0.5f * 32767).toInt().toShort()
            val fade = (16000 * 0.003).toInt()
            // what was queued is dropped and the new sound comes next, from near silence
            assertTrue(s[cut] < full / 10, "starts quietly: ${s[cut]}")
            assertTrue((cut + 1 until cut + fade).all { s[it] >= s[it - 1] }, "fades in")
            assertEquals(full, s[cut + fade])
            assertEquals(4000, player.position())
        } finally { player.release() }
        device.waitForRelease()
        assertEquals(1, device.releases.get())
    }

    @Test fun aNewSampleRateReopensTheTrack() {
        val rates = CopyOnWriteArrayList<Int>()
        val devices = CopyOnWriteArrayList<Device>()
        val player = AndroidAudioPlayer({ rate -> rates += rate; Device(bufferFrames = 64).also(devices::add) }, idleMillis = 5_000L)
        try {
            player.play(Audio(16000, FloatArray(400)), 0, 400, false)
            waitUntil { !player.isPlaying }
            player.play(Audio(16000, FloatArray(400)), 0, 400, false)
            waitUntil { !player.isPlaying }
            assertEquals(listOf(16000), rates)
            player.play(Audio(44100, FloatArray(400)), 0, 400, false)
            waitUntil { !player.isPlaying }
            assertEquals(listOf(16000, 44100), rates)
            devices[0].waitForRelease()
        } finally { player.release() }
        devices.forEach { it.waitForRelease() }
    }

    @Test fun writeFailureAndStopFailureStillReleaseTheTrack() {
        val device = Device(failure = true, brokenStop = true)
        val errors = CopyOnWriteArrayList<Exception>()
        val player = player({ device }, errors::add)
        player.play(Audio(48000, FloatArray(100)), 0, 100, false)
        device.waitForRelease()
        assertFalse(player.isPlaying)
        assertEquals(1, errors.size)
        assertEquals(1, device.releases.get())
    }

    @Test fun aTrackThatCannotBeBuiltIsReportedOnce() {
        val errors = CopyOnWriteArrayList<Exception>()
        val attempts = AtomicInteger()
        val player = player({ attempts.incrementAndGet(); error("no audio device") }, errors::add)
        try {
            player.play(Audio(48000, FloatArray(100)), 0, 100, false)
            waitUntil { errors.isNotEmpty() }
            waitUntil { !player.isPlaying }
            assertEquals(-1, player.position())
            assertEquals(1, errors.size)
            assertEquals(1, attempts.get())
        } finally { player.release() }
    }

    @Test fun loopCursorTracksUnsignedPlaybackCounterAcrossWraparound() {
        val device = Device(stall = true)
        val player = player({ device })
        try {
            player.play(Audio(48000, FloatArray(200)), 7, 107, true)
            waitUntil { device.writes.get() > 0 }
            device.playedOverride = -16
            assertEquals(7 + (0xfffffff0L % 100).toInt(), player.position())
            device.playedOverride = 32
            assertEquals(7 + (0x100000020L % 100).toInt(), player.position())
        } finally { player.stop(); device.waitForRelease() }
    }
}
