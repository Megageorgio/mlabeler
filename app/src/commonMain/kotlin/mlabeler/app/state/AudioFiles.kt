package mlabeler.app.state

import mlabeler.app.Platform
import mlabeler.app.i18n.S
import mlabeler.core.audio.Audio
import mlabeler.core.audio.Wav
import mlabeler.core.io.FileSystem
import mlabeler.core.io.Paths

/**
 * Opening recordings with as little memory as it takes: a WAV is decoded straight from its file (only the
 * mono mix is held, never the file's bytes too), other formats go to the system decoder without being read first.
 */
object AudioFiles {
    /** Formats that are never WAV inside, handed to the system decoder at once. */
    private val compressed = setOf("mp3", "flac", "ogg", "oga", "opus", "m4a", "aac", "wma", "aif", "aiff", "caf", "webm", "mp4")

    /** The recording at [path]; throws with a message the user can read when it can't be opened. */
    fun read(fs: FileSystem, path: String): Audio = readOrNull(fs, path) ?: error(S.unsupportedAudio())

    /** The recording at [path], or null when it is in a format this platform can't decode (errors reading it are thrown). */
    fun readOrNull(fs: FileSystem, path: String): Audio? {
        val tried = Paths.ext(path) in compressed
        if (tried) Platform.decodeAudio(path)?.let { return it }
        fs.open(path).use { s -> Wav.decodeIfWav(s)?.let { return it } }
        return if (tried) null else Platform.decodeAudio(path)
    }

    /** A WAV's length in seconds from its header (without decoding it), else from decoding it; null if unreadable. */
    fun duration(fs: FileSystem, path: String): Double? =
        runCatching { fs.open(path).use { Wav.duration(it) } }.getOrNull() ?: runCatching { readOrNull(fs, path)?.duration }.getOrNull()
}
