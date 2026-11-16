package mlabeler.app

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.PointerIcon
import mlabeler.core.audio.Audio

expect object Platform {
    val name: String
    val isMac: Boolean
    /** Phones and tablets: touch first, no hover. */
    val isMobile: Boolean
    /** Processor cores for parallel work. */
    val cores: Int
    /** Two-letter code of the system language. */
    val systemLanguage: String
    /** Folder for settings and caches. */
    fun dataDir(): String
    /** The program folder of the fully portable Windows build, where everything is kept; null otherwise. */
    val portableDir: String?
    /** Running on old Windows (7, 8.1): no toolkit of its own, drawing through OpenGL. */
    val legacyWindows: Boolean
    /** Where the folder browser starts. */
    fun homeDir(): String
    /** Shortcuts to show in the folder browser (name to path). */
    fun places(): List<Pair<String, String>>
    /** Opens the system folder dialog; null when cancelled or not available. */
    /** Blocking system folder dialog (call off the UI thread); [start] = folder to open in. */
    fun pickFolderNative(title: String, start: String? = null): String?
    val hasNativeFolderPicker: Boolean
    /** Blocking system dialog for one file ([extensions] without dots; empty = any); null when cancelled or not available. */
    suspend fun pickFileNative(title: String, extensions: List<String> = emptyList(), start: String? = null): String?
    /** Decodes audio formats other than WAV; null if not supported here. */
    fun decodeAudio(path: String): Audio?
    fun openInFileManager(path: String)
    /** Phones: screen orientation ("auto", "landscape", "portrait") and full screen without system bars. */
    fun applyScreen(orientation: String, fullscreen: Boolean)
}

/** Creates an image from ARGB pixels. */
expect fun imageFromArgb(width: Int, height: Int, pixels: IntArray): ImageBitmap

/** A PNG, JPEG, WebP… picture from its file bytes, or null. */
/** [maxSide]: the longest side needed; where the platform can, a bigger picture is decoded at a fraction of its size. */
expect fun decodeImage(bytes: ByteArray, maxSide: Int = Int.MAX_VALUE): ImageBitmap?

/**
 * This image, made ready to be drawn many times over: drawing it then no longer copies its pixels each time
 * (it must not be drawn into afterwards).
 */
expect fun ImageBitmap.readyToDraw(): ImageBitmap

expect val resizeHorizontalIcon: PointerIcon

/** Audio output for one clip at a time. */
expect class AudioOut() {
    /** Plays samples [from, to) of [audio]; [loop] repeats until stopped. */
    fun play(audio: Audio, from: Int, to: Int, loop: Boolean)
    fun stop()
    val isPlaying: Boolean
    /** Current position as a sample index in the played audio, or -1. */
    fun position(): Int
    fun release()
}

/** Asks for storage access where the platform needs it; shows [content] when access is granted. */
@Composable
expect fun StorageAccess(content: @Composable () -> Unit)

/** Microphone input; [onChunk] is called from a background thread with samples in -1..1. */
expect class AudioIn() {
    /** Asks for microphone access where needed; [onResult] gets true when recording is allowed. */
    fun requestPermission(onResult: (Boolean) -> Unit)
    fun start(sampleRate: Int, onChunk: (FloatArray) -> Unit)
    fun stop()
    val isRecording: Boolean
}

/** Font families installed in the system (empty where they can't be listed). */
expect fun systemFontNames(): List<String>

/** A system font by family name, or null. */
expect fun systemFontFamily(name: String): androidx.compose.ui.text.font.FontFamily?

/** Date and time of [epochMs] in the local time zone, e.g. "2026-10-06 17:42". */
expect fun formatDateTime(epochMs: Long): String

/** A file that comes with the program (app/builtin/[path]), null when this build has none. */
expect fun builtinAsset(path: String): ByteArray?

/** Web edition's project importer; native editions use their folder picker. */
expect fun openBrowserImport()

/**
 * The system Back action (Android's back button and gesture): while [enabled], it runs [onBack] instead of leaving
 * the app. The innermost one shown wins (an open dialog before the screen under it). Nothing elsewhere.
 */
@Composable
expect fun SystemBack(enabled: Boolean = true, onBack: () -> Unit)

/** Where audio output reports a failure that happened away from the caller (on its own thread). */
object PlaybackProblems {
    var report: ((Throwable) -> Unit)? = null
}

/** Whether the app is on screen; background work that only keeps the view fresh waits while it isn't. */
object AppVisibility {
    private val state = androidx.compose.runtime.mutableStateOf(true)
    var foreground: Boolean
        get() = state.value
        set(v) { state.value = v }
}
