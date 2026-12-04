package mlabeler.app

import mlabeler.core.audio.Audio
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport

/** Non-blocking PCM16 mono output. The device buffer is measured in frames, not bytes. */
internal interface PlaybackTrack {
    val bufferFrames: Int
    fun play()
    fun write(data: ShortArray, offset: Int, count: Int): Int
    fun head(): Int
    fun pause()
    fun flush()
    fun stop()
    fun release()
}

/**
 * One track per sample rate is kept open and fed by one daemon writer: building an AudioTrack on every play cost
 * tens of milliseconds, which was heard as a delay on each tap. A play only hands over its range and returns;
 * the writer drops what is queued and starts the new range, with short fades so the cut is not a click.
 * An idle track is released, so the app does not hold the sound device while nothing plays.
 */
internal class AndroidAudioPlayer(
    private val createTrack: (Int) -> PlaybackTrack,
    private val onFailure: (Exception) -> Unit = {},
    private val idleMillis: Long = 10_000L,
    private val fadeSeconds: Double = 0.003,
    // asked when a range starts: off = the exact edge, no ramps
    private val fadesOn: () -> Boolean = { true },
) {
    /** AudioTrack exposes an unsigned 32-bit frame counter which can wrap during a long loop. */
    private class Head(val track: PlaybackTrack) {
        private var last = 0L
        private var wraps = 0L
        @Synchronized fun absolute(): Long {
            val h = track.head().toLong() and 0xffffffffL
            // a small step back is a late reset by a flush, not a wrap: the count then stays where it was
            if (h < last) wraps += if (last - h > 1L shl 31) 1L shl 32 else last - h
            last = h
            return wraps + h
        }
        /** After a flush (which may reset the counter) the next absolute value is this one. */
        @Synchronized fun rebase(): Long {
            val h = track.head().toLong() and 0xffffffffL
            last = h
            wraps = 0
            return h
        }
    }

    private class Range(val audio: Audio, val from: Int, val length: Int, val loop: Boolean, val fades: Boolean) {
        @Volatile var head: Head? = null
        // where in the track's frame counter the first frame of the range plays; -1 until the writer took it
        @Volatile var startFrame = -1L
    }
    // each play/stop is a new object, so the writer sees every change even when ranges are equal
    private class Request(val range: Range?)

    private val control = Any()
    private val active = AtomicReference<Range?>(null)
    @Volatile private var request = Request(null)
    @Volatile private var writer: Thread? = null

    fun play(audio: Audio, from: Int, to: Int, loop: Boolean) {
        require(audio.sampleRate > 0) { "Invalid sample rate" }
        require(from >= 0 && to >= from && to <= audio.samples.size) { "Invalid playback range" }
        if (from == to) return stop()
        val r = Range(audio, from, to - from, loop, fadesOn())
        active.set(r)
        submit(Request(r))
    }

    // no join and no device call here: the writer cuts the sound within a millisecond or two
    fun stop() {
        active.set(null)
        if (writer != null) submit(Request(null))
    }

    val isPlaying: Boolean get() = active.get() != null

    fun position(): Int {
        val r = active.get() ?: return -1
        val head = r.head
        val start = r.startFrame
        if (head == null || start < 0) return r.from
        val played = ((runCatching { head.absolute() }.getOrNull() ?: start) - start).coerceAtLeast(0)
        return r.from + if (r.loop) (played % r.length).toInt() else minOf(played, r.length.toLong()).toInt()
    }

    fun release() = synchronized(control) {
        active.set(null)
        request = Request(null)
        val w = writer
        writer = null
        if (w != null) LockSupport.unpark(w)
    }

    private fun submit(q: Request) = synchronized(control) {
        request = q
        val w = writer ?: Thread(::write, "mlabeler-audio").apply { isDaemon = true; writer = this; start() }
        LockSupport.unpark(w)
    }

    private fun write() {
        val me = Thread.currentThread()
        val buf = ShortArray(2048)
        var track: PlaybackTrack? = null
        var head: Head? = null
        var rate = 0
        var handled: Request? = null
        var playing: Range? = null
        var written = 0L // frames of [playing] built so far
        var padLeft = 0 // silence after the sound, so its last frames leave the device buffer
        var baseline = 0L // frame counter value where the queue written since the last flush starts
        var fill = 0 // frames in [buf] waiting for the device
        var sent = 0 // frames of [buf] the device already took
        var idleSince = System.nanoTime()
        var paused = false
        var lastProgress = System.nanoTime()
        var lastHead = -1L

        fun put(k: Int, v: Float) { buf[k] = (v.coerceIn(-1f, 1f) * 32767).toInt().toShort() }
        fun fadeFrames(r: Range) = if (r.fades) minOf((r.audio.sampleRate * fadeSeconds).toInt(), buf.size, r.length / 2) else 0
        fun checkProgress() =
            check(System.nanoTime() - lastProgress < 10_000_000_000L) { "Audio output stopped responding" }
        /** Hands [buf] to the device; false while it has no room (a non-blocking write takes what fits). */
        fun pushOut(): Boolean {
            val t = track ?: return true
            while (sent < fill) {
                val n = t.write(buf, sent, fill - sent)
                check(n in 0..(fill - sent)) { "AudioTrack.write failed: $n" }
                if (n == 0) {
                    if (playing != null) checkProgress()
                    return false
                }
                sent += n
                lastProgress = System.nanoTime()
            }
            fill = 0
            sent = 0
            return true
        }
        fun releaseTrack() {
            track?.let { t ->
                runCatching { t.pause() }
                runCatching { t.stop() }
                // release must still happen if stop throws (e.g. the audio device disappeared)
                runCatching { t.release() }
            }
            track = null
            head = null
            paused = false
            fill = 0; sent = 0; baseline = 0; padLeft = 0
        }
        fun fail(e: Exception) {
            // told only when a sound was asked for: a device that stops while it only plays out silence is not
            val wanted = active.get()?.takeIf { it === playing || it === handled?.range }
            if (wanted != null) active.compareAndSet(wanted, null)
            playing = null
            if (wanted != null) onFailure(e)
            releaseTrack()
            idleSince = System.nanoTime()
        }
        // nothing played for a while: let other apps have the sound device, and end this thread (it would keep
        // the last recording reachable); the next play starts a new one
        fun quit() {
            releaseTrack()
            synchronized(control) { if (request === handled && writer === me) writer = null }
        }

        while (writer === me) {
            try {
                val q = request
                if (q !== handled) {
                    handled = q
                    lastProgress = System.nanoTime()
                    val next = q.range
                    playing = null
                    padLeft = 0
                    if (next != null && track != null && rate != next.audio.sampleRate) releaseTrack()
                    track?.let { t ->
                        // drops what the old sound still had queued (the system ramps its volume down on pause,
                        // so the cut is not a click); the queue is empty then, so the next sound is heard at once
                        runCatching { t.pause() }
                        t.flush()
                        fill = 0; sent = 0
                        baseline = head!!.rebase()
                        paused = true
                    }
                    if (next == null) {
                        idleSince = System.nanoTime()
                    } else {
                        if (track == null) {
                            val t2 = createTrack(next.audio.sampleRate)
                            check(t2.bufferFrames > 0) { "Invalid audio buffer size" }
                            track = t2
                            head = Head(t2)
                            rate = next.audio.sampleRate
                            baseline = head!!.rebase()
                        }
                        next.head = head
                        next.startFrame = baseline
                        playing = next
                        written = 0
                        padLeft = track!!.bufferFrames
                        lastHead = -1
                        track!!.play()
                        paused = false
                    }
                }
                val t = track
                if (t == null) {
                    // no track (opening it failed): the thread ends, the next play starts a new one
                    quit()
                    continue
                }
                if (!pushOut()) {
                    // a device that takes nothing is still let go when nothing has been asked of it for a while
                    if (playing == null && System.nanoTime() - idleSince > idleMillis * 1_000_000) quit()
                    else LockSupport.parkNanos(2_000_000)
                    continue
                }
                val r = playing
                if (r != null && (r.loop || written < r.length)) {
                    val n = if (r.loop) buf.size else minOf(buf.size.toLong(), r.length - written).toInt()
                    val fi = fadeFrames(r)
                    for (k in 0 until n) {
                        val at = written + k
                        val i = if (r.loop) (at % r.length).toInt() else at.toInt()
                        var g = 1f
                        if (at < fi) g = (at + 1).toFloat() / fi
                        if (!r.loop && r.length - at <= fi) g = minOf(g, (r.length - at).toFloat() / fi)
                        put(k, r.audio.samples[r.from + i] * g)
                    }
                    fill = n
                    sent = 0
                    written += n
                    continue
                }
                // A streaming AudioTrack may not start or resume until its whole device buffer is filled.
                // Pad AFTER the sound, never before it: short sounds start and the cursor has no offset.
                if (padLeft > 0) {
                    val n = minOf(padLeft, buf.size)
                    buf.fill(0, 0, n)
                    fill = n
                    sent = 0
                    padLeft -= n
                    continue
                }
                if (r != null) {
                    val h = head!!.absolute()
                    if (h != lastHead) { lastHead = h; lastProgress = System.nanoTime() }
                    if (h - r.startFrame >= r.length) {
                        active.compareAndSet(r, null)
                        playing = null
                        idleSince = System.nanoTime()
                    } else { checkProgress(); LockSupport.parkNanos(2_000_000) }
                    continue
                }
                val quiet = System.nanoTime() - idleSince
                if (!paused && quiet > 300_000_000L) {
                    // the sound has played out: a paused track does not keep the audio path busy
                    runCatching { t.pause() }
                    paused = true
                }
                val left = idleMillis * 1_000_000 - quiet
                if (left > 0) { LockSupport.parkNanos(if (paused) left else minOf(left, 300_000_000L - quiet + 1)); continue }
                quit()
            } catch (e: Exception) {
                fail(e)
            }
        }
        releaseTrack()
    }
}
