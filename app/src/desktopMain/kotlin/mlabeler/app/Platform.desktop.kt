package mlabeler.app

import androidx.compose.runtime.Composable
import androidx.compose.ui.input.pointer.PointerIcon
import mlabeler.core.audio.Audio
import mlabeler.core.audio.Wav
import java.awt.Cursor
import java.awt.Desktop
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine

actual object Platform {
    private val os = System.getProperty("os.name").lowercase()
    actual val name: String = System.getProperty("os.name")
    actual val isMac: Boolean = os.contains("mac")
    actual val isMobile: Boolean = false
    actual val cores: Int get() = Runtime.getRuntime().availableProcessors()
    actual val systemLanguage: String = Locale.getDefault().language

    actual val portableDir: String? = System.getProperty("mlabeler.portable")?.takeIf { it.isNotBlank() }
    // Windows older than 10 (version 6.x); -Dmlabeler.legacy=1 pretends it, for trying it out
    actual val legacyWindows: Boolean = System.getProperty("mlabeler.legacy") == "1" || run {
        val os = System.getProperty("os.name").orEmpty()
        os.startsWith("Windows") && (System.getProperty("os.version")?.substringBefore('.')?.toIntOrNull() ?: 10) < 10
    }

    actual fun dataDir(): String {
        val home = System.getProperty("user.home")
        System.getenv("MLABELER_HOME")?.let { return it }
        return when {
            os.contains("win") -> File(System.getenv("APPDATA") ?: home, "mLabeler").path
            isMac -> File(home, "Library/Application Support/mLabeler").path
            else -> File(System.getenv("XDG_CONFIG_HOME") ?: "$home/.config", "mlabeler").path
        }
    }

    actual fun homeDir(): String = System.getProperty("user.home")

    actual fun places(): List<Pair<String, String>> {
        val home = homeDir()
        val list = mutableListOf("~" to home)
        for (n in listOf("Desktop", "Documents", "Music", "Downloads")) {
            val f = File(home, n)
            if (f.isDirectory) list += n to f.path
        }
        File.listRoots().forEach { list += it.path to it.path }
        return list
    }

    actual val hasNativeFolderPicker: Boolean = true

    actual suspend fun pickFileNative(title: String, extensions: List<String>, start: String?): String? {
        if (!isMac) runCatching { return NativeFolderDialog.pickFile(extensions, start) }
            .onFailure { System.err.println("native file dialog: $it") }
        return AwtFilePicker.pick(title, start, directories = false, extensions = extensions)
    }

    actual fun pickFolderNative(title: String, start: String?): String? {
        // the system folder dialog (Explorer on Windows, with the address bar; GTK/portal on Linux; Finder on macOS)
        if (!isMac) runCatching { return NativeFolderDialog.pick(start) }
            .onFailure { System.err.println("native folder dialog: $it") }
        return AwtFilePicker.pick(title, start, directories = true)
    }

    private val ffmpeg: String? by lazy {
        val names = if (os.contains("win")) listOf("ffmpeg.exe") else listOf("ffmpeg")
        val dirs = (System.getenv("PATH") ?: "").split(File.pathSeparatorChar) + listOf("/opt/homebrew/bin", "/usr/local/bin")
        dirs.flatMap { d -> names.map { File(d, it) } }.firstOrNull { it.canExecute() }?.path
    }

    actual fun decodeAudio(path: String): Audio? {
        val exe = ffmpeg ?: return null
        val p = ProcessBuilder(exe, "-v", "error", "-i", path, "-f", "wav", "-acodec", "pcm_s16le", "-ac", "1", "-")
            .redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val bytes = p.inputStream.readBytes()
        p.waitFor()
        if (bytes.size < 44) return null
        // ffmpeg writes an unknown data size when piping; patch it to the real length
        // (in place: the piped file is not needed afterwards, so it isn't copied)
        val fixed = bytes
        val dataAt = String(fixed, 0, minOf(fixed.size, 200), Charsets.ISO_8859_1).indexOf("data")
        if (dataAt > 0) {
            val n = fixed.size - dataAt - 8
            for (i in 0 until 4) fixed[dataAt + 4 + i] = (n shr (8 * i)).toByte()
        }
        return Wav.decode(fixed)
    }

    actual fun openInFileManager(path: String) {
        runCatching { Desktop.getDesktop().open(File(path)) }
    }
    actual fun applyScreen(orientation: String, fullscreen: Boolean) = Unit
}

actual val resizeHorizontalIcon: PointerIcon = PointerIcon(Cursor(Cursor.E_RESIZE_CURSOR))

/** A started PCM16 mono output that stays open between ranges. Sizes are in frames. */
internal interface PcmLine {
    val bufferFrames: Int
    /** Frames that can be written now without blocking. */
    fun available(): Int
    fun write(data: ByteArray, frames: Int)
    /** Drops what is queued and not played yet. */
    fun flush()
    /** Frames played since the line was opened. */
    fun framePosition(): Long
    fun close()
}

private class JavaSoundLine(rate: Int) : PcmLine {
    private val line: SourceDataLine
    init {
        val fmt = AudioFormat(rate.toFloat(), 16, 1, true, false)
        val l = AudioSystem.getSourceDataLine(fmt)
        // ~30 ms: a new range is heard at once, yet the writer has time to keep the line fed
        l.open(fmt, maxOf(256, rate * 3 / 100) * 2)
        try { l.start() } catch (e: Exception) { l.close(); throw e }
        line = l
    }
    override val bufferFrames get() = line.bufferSize / 2
    override fun available() = line.available() / 2
    override fun write(data: ByteArray, frames: Int) { line.write(data, 0, frames * 2) }
    override fun flush() = line.flush()
    override fun framePosition() = line.longFramePosition
    override fun close() { runCatching { line.stop() }; line.close() }
}

/**
 * One line per sample rate is kept open and fed by one daemon writer: opening a line and starting a thread on
 * every play cost a noticeable delay on each key press. Callers only hand over a range and return at once.
 */
actual class AudioOut internal constructor(
    private val openLine: (Int) -> PcmLine,
    private val idleMillis: Long,
    private val fadeSeconds: Double,
    // asked when a range starts and when one is cut off: off = the exact edge, no ramps
    private val fadesOn: () -> Boolean = { true },
) {
    actual constructor() : this(::JavaSoundLine, 10_000L, 0.003, { mlabeler.app.state.PlaybackFades.enabled })

    private class Range(val audio: Audio, val from: Int, val length: Int, val loop: Boolean, val fades: Boolean) {
        @Volatile var line: PcmLine? = null
        // the line's frame position at which the first frame of the range plays; -1 until the writer took it
        @Volatile var startFrame = -1L
    }
    // each play/stop is a new object, so the writer sees every change even when ranges are equal
    private class Request(val range: Range?)

    private val control = Any()
    private val active = AtomicReference<Range?>(null)
    @Volatile private var request = Request(null)
    @Volatile private var writer: Thread? = null

    actual fun play(audio: Audio, from: Int, to: Int, loop: Boolean) {
        require(audio.sampleRate > 0) { "Invalid sample rate" }
        require(from >= 0 && to >= from && to <= audio.samples.size) { "Invalid playback range" }
        if (from == to) return stop()
        val r = Range(audio, from, to - from, loop, fadesOn())
        active.set(r)
        submit(Request(r))
    }

    // no join and no device call here: the writer flushes the line (with a short fade) within a millisecond or two
    actual fun stop() {
        active.set(null)
        if (writer != null) submit(Request(null))
    }

    actual val isPlaying: Boolean get() = active.get() != null

    actual fun position(): Int {
        val r = active.get() ?: return -1
        val start = r.startFrame
        val l = r.line
        if (start < 0 || l == null) return r.from
        val played = ((runCatching { l.framePosition() }.getOrNull() ?: start) - start).coerceAtLeast(0)
        return r.from + if (r.loop) (played % r.length).toInt() else minOf(played, r.length.toLong()).toInt()
    }

    actual fun release() = synchronized(control) {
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

    private fun fadeFrames(rate: Int, length: Int, fades: Boolean) = if (fades) minOf((rate * fadeSeconds).toInt(), length / 2) else 0

    private fun write() {
        val me = Thread.currentThread()
        val buf = ByteArray(8192)
        var line: PcmLine? = null
        var lineRate = 0
        var handled: Request? = null
        var playing: Range? = null
        var written = 0L // frames of [playing] written so far
        var padLeft = 0 // silence after a range, so its last frames are pushed out of the device buffer
        var endBy = 0L
        var tailEnd = 0L // line position where the last fade-out written ends
        var idleSince = System.nanoTime()

        fun put(i: Int, v: Float) {
            val s = (v.coerceIn(-1f, 1f) * 32767).toInt()
            buf[i * 2] = s.toByte()
            buf[i * 2 + 1] = (s shr 8).toByte()
        }
        // continues [r] from frame [played] (where the device was before the flush) and ramps it down to silence,
        // so cutting it does not click
        fun fadeOut(l: PcmLine, r: Range, played: Long): Int {
            if (!fadesOn() || played < 0 || (!r.loop && played >= r.length)) return 0
            val n = minOf((r.audio.sampleRate * fadeSeconds).toInt(), l.available(), buf.size / 2)
            if (n <= 0) return 0
            var i = if (r.loop) played % r.length else played
            for (k in 0 until n) {
                put(k, if (i < r.length) r.audio.samples[r.from + i.toInt()] * (n - k - 1) / n else 0f)
                i++
                if (r.loop && i == r.length.toLong()) i = 0
            }
            l.write(buf, n)
            return n
        }
        fun closeLine() {
            line?.let { runCatching { it.close() } }
            line = null
            tailEnd = 0
        }
        fun fail(e: Throwable) {
            playing?.let { active.compareAndSet(it, null) }
            // also a range whose line could not be opened
            handled?.range?.let { active.compareAndSet(it, null) }
            playing = null
            closeLine()
            idleSince = System.nanoTime()
            PlaybackProblems.report?.invoke(e) ?: System.err.println("audio playback: $e")
        }

        while (writer === me) {
            try {
                val q = request
                if (q !== handled) {
                    handled = q
                    val next = q.range
                    val old = playing
                    playing = null
                    val l0 = line
                    if (next != null && l0 != null && lineRate != next.audio.sampleRate) closeLine()
                    var at = 0L
                    var queued = 0
                    line?.let { l ->
                        val pos = l.framePosition()
                        if (old == null && pos < tailEnd) {
                            // only the fade-out of a just stopped range is queued (play() after stop()):
                            // it is let finish, so the new range starts right after it without a click
                            at = tailEnd
                        } else {
                            val played = if (old != null) pos - old.startFrame else -1
                            // drops what the old range (or the silence after it) still had queued; the queue is
                            // empty then, so whatever is written next is heard right away
                            l.flush()
                            at = l.framePosition()
                            if (old != null) queued = fadeOut(l, old, played)
                        }
                        tailEnd = at + queued
                    }
                    if (next == null) {
                        idleSince = System.nanoTime()
                    } else {
                        if (line == null) {
                            line = openLine(next.audio.sampleRate)
                            lineRate = next.audio.sampleRate
                            at = line!!.framePosition()
                        }
                        val l = line!!
                        next.line = l
                        next.startFrame = at + queued
                        playing = next
                        written = 0
                        padLeft = l.bufferFrames
                        endBy = 0
                    }
                }
                val r = playing
                val l = line
                if (r == null || l == null) {
                    val left = idleMillis * 1_000_000 - (System.nanoTime() - idleSince)
                    if (left > 0) { LockSupport.parkNanos(left); continue }
                    // nothing played for a while: let other programs have the sound device, and end this thread
                    // (it would keep the last recording reachable); the next play starts a new one
                    closeLine()
                    synchronized(control) { if (request === handled && writer === me) writer = null }
                    continue
                }
                val free = minOf(l.available(), buf.size / 2)
                if (r.loop || written < r.length) {
                    if (free <= 0) { LockSupport.parkNanos(1_000_000); continue }
                    val n = if (r.loop) free else minOf(free.toLong(), r.length - written).toInt()
                    val fi = fadeFrames(r.audio.sampleRate, r.length, r.fades)
                    for (k in 0 until n) {
                        val at = written + k
                        val i = if (r.loop) (at % r.length).toInt() else at.toInt()
                        var g = 1f
                        if (fi > 0) {
                            if (at < fi) g = (at + 1).toFloat() / fi
                            if (!r.loop && r.length - at <= fi) g = minOf(g, (r.length - at).toFloat() / fi)
                        }
                        put(k, r.audio.samples[r.from + i] * g)
                    }
                    l.write(buf, n)
                    written += n
                    continue
                }
                if (endBy == 0L) endBy = System.nanoTime() + l.bufferFrames * 2_000_000_000L / r.audio.sampleRate + 500_000_000L
                if (padLeft > 0 && free > 0) {
                    val n = minOf(free, padLeft)
                    buf.fill(0, 0, n * 2)
                    l.write(buf, n)
                    padLeft -= n
                }
                if (l.framePosition() - r.startFrame >= r.length || System.nanoTime() > endBy) {
                    active.compareAndSet(r, null)
                    playing = null
                    idleSince = System.nanoTime()
                } else LockSupport.parkNanos(2_000_000)
            } catch (e: Exception) {
                fail(e)
            }
        }
        closeLine()
    }
}

@Composable
actual fun StorageAccess(content: @Composable () -> Unit) = content()

actual fun builtinAsset(path: String): ByteArray? =
    Platform::class.java.classLoader?.getResourceAsStream(path)?.use { it.readBytes() }
