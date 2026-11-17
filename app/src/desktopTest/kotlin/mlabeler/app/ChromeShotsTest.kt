package mlabeler.app

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.*
import mlabeler.app.state.AppSettings
import mlabeler.app.state.AppState
import mlabeler.app.state.Environments
import mlabeler.app.state.StatusSettings
import mlabeler.app.ui.EditorProbe
import mlabeler.app.ui.LocalWindowFrame
import mlabeler.app.ui.WindowFrame
import mlabeler.app.ui.geom
import mlabeler.app.ui.laneTiers
import mlabeler.core.audio.Audio
import mlabeler.core.audio.Wav
import mlabeler.core.model.IntervalTier
import mlabeler.core.model.LabelDoc
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.*

/**
 * Pictures of the editor as a new user first sees it (UX spec C5), saved in build/ux-shots: a computer window at
 * 1366x768 and 1920x1080 with the program's own title bar, and a phone held sideways (640x320 dp, the compact
 * layout). Each is drawn twice: "classic" is the interface of the version before C5 (the "basic" environment
 * and the old status bar), "default" is what a new user gets by closing the first-start dialog.
 *
 * Measured on each: the share of the window height that the waveform and the spectrogram get, and whether the
 * toolbar's buttons fit without scrolling sideways.
 */
class ChromeShotsTest {
    private class Shot(val name: String, val width: Int, val height: Int, val density: Float, val frame: Boolean)

    private class Measure(val share: Double, val overflowPx: Int)

    private object Frame : WindowFrame {
        override val maximized = true
        override val systemButtons = false
        override val icon: androidx.compose.ui.graphics.painter.Painter? = null
        override fun minimize() {}
        override fun toggleMaximize() {}
        override fun close() {}
        @Composable override fun DragArea(modifier: Modifier, content: @Composable () -> Unit) = Box(modifier) { content() }
    }

    private val shots = listOf(
        Shot("1366x768", 1366, 768, 1f, frame = true),
        Shot("1920x1080", 1920, 1080, 1f, frame = true),
        // a phone held sideways: 640x320 dp at 2 px per dp
        Shot("phone-640x320dp", 1280, 640, 2f, frame = false),
    )

    /** The interface before C5: the "basic" environment with the status bar it had. */
    private fun classic(base: AppSettings): AppSettings =
        Environments.apply(base, Environments.byId("basic")!!).copy(
            status = StatusSettings(StatusSettings.leftBefore, StatusSettings.rightBefore),
        )

    /** A new user who closes the first-start dialog: the environment it applies. */
    private fun fresh(base: AppSettings): AppSettings = Environments.apply(base, Environments.byId(AppSettings().environment)!!)

    private fun base(language: String) = AppSettings(language = language, setupDone = true, seenHelp = true, tipsAtStart = false,
        updates = mlabeler.app.state.UpdateSettings(checkOnStart = false))

    private fun writeFolder(root: File) {
        val sr = 16000
        val seconds = 4.0
        val n = (sr * seconds).toInt()
        // a sung-like line: a few notes with harmonics and a breath of noise between them
        val rnd = java.util.Random(7)
        val notes = doubleArrayOf(220.0, 247.0, 262.0, 294.0, 330.0, 294.0, 262.0, 247.0)
        val samples = FloatArray(n) { i ->
            val t = i.toDouble() / sr
            val k = (t / seconds * notes.size).toInt().coerceIn(0, notes.size - 1)
            val local = t * notes.size / seconds - k
            val env = if (local < 0.1 || local > 0.9) 0.15 else 1.0
            val f = notes[k]
            var v = 0.0
            for (h in 1..6) v += sin(2 * PI * f * h * t) / h
            (v * 0.25 * env + rnd.nextGaussian() * 0.01).toFloat()
        }
        root.resolve("song.wav").writeBytes(Wav.encode16(Audio(sr, samples)))
        val names = listOf("SP", "k", "a", "s", "a", "n", "o", "t", "a", "m", "i", "SP", "h", "a", "r", "u", "SP")
        val bounds = List(names.size + 1) { it * seconds / names.size }
        root.resolve("song.lab").writeText(mlabeler.core.format.HtkLab.write(LabelDoc(listOf(IntervalTier("phones", bounds, names)))))
    }

    private suspend fun shoot(root: File, shot: Shot, settings: AppSettings, file: File, guide: Boolean = false): Measure = coroutineScope {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        try {
            // a fresh start: no settings of earlier tests (an update check or a tip at start)
            File(Platform.dataDir(), "settings.json").delete()
            val app = withContext(Dispatchers.Main) {
                AppState(scope).also {
                    it.update { settings }
                    it.showTips = false
                    it.openFolder(root.path)
                }
            }
            withTimeout(20000) { while (withContext(Dispatchers.Main) { app.editor?.doc == null }) delay(10) }
            val ed = withContext(Dispatchers.Main) { app.editor!! }
            withTimeout(20000) { while (withContext(Dispatchers.Main) { ed.loading }) delay(10) }
            if (guide) withContext(Dispatchers.Main) { mlabeler.app.ui.HelpGuide.firstOpen = true; app.showHelp = true }
            EditorProbe.timeline = IntSize.Zero
            EditorProbe.toolbar = null
            val scene = ImageComposeScene(shot.width, shot.height, Density(shot.density), coroutineContext = Dispatchers.Unconfined) {
                if (shot.frame) CompositionLocalProvider(LocalWindowFrame provides Frame) { App(app) } else App(app)
            }
            try {
                var t = 0L
                fun frame() = scene.render(t).also { t += 50_000_000L }
                // until the spectrogram is drawn (it is made in the background) and the panels have settled
                withTimeout(20000) {
                    while (true) {
                        frame()
                        val s = withContext(Dispatchers.Main) { ed.spectrogram?.let { ed.spectrogramProgress >= it.frames } == true }
                        if (s) break
                        delay(50)
                    }
                }
                repeat(20) { frame(); delay(30) }
                val image = frame()
                file.parentFile.mkdirs()
                file.writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)

                val size = EditorProbe.timeline
                assertTrue(size.height > 0, "the timeline was laid out")
                val g = withContext(Dispatchers.Main) { geom(size, shot.density, app.settings.layout, ed.laneTiers()) }
                val audio = (g.waveBottom - g.waveTop) + (g.specBottom - g.specTop)
                // sideways scroll (the phone bar) or groups put into the overflow menu (the top bar): either means it did not fit
                Measure(audio.toDouble() / shot.height, (EditorProbe.toolbar?.maxValue ?: 0) + EditorProbe.collapsed)
            } finally {
                scene.close()
            }
        } finally {
            scope.cancel()
            File(Platform.dataDir(), "settings.json").delete()
        }
    }

    private fun report(results: Map<String, Measure>): String = results.entries.joinToString("\n") { (k, m) ->
        "$k: waveform + spectrogram ${"%.1f".format(m.share * 100)}% of the window height, toolbar " +
            (if (m.overflowPx > 0) "does not fit (${m.overflowPx} px scrolled or groups in the overflow menu)" else "fits")
    }

    @Test fun theDefaultEditorGivesTheRoomToTheAudio() = runBlocking {
        val root = Files.createTempDirectory("mlabeler-shots-").toFile()
        // the worktree's build/ux-shots (tests run in the app module's folder)
        val here = File(System.getProperty("user.dir")).absoluteFile
        val out = (if (here.name == "app") here.parentFile else here).resolve("build/ux-shots").also { it.mkdirs() }
        try {
            writeFolder(root)
            val results = linkedMapOf<String, Measure>()
            for (shot in shots) for ((look, make) in listOf("classic" to ::classic, "default" to ::fresh)) {
                results["$look ${shot.name}"] = shoot(root, shot, make(base("en")), File(out, "c5-${shot.name}-$look.png"))
            }
            // the longer Russian names must fit too
            results["default 1366x768 ru"] = shoot(root, shots[0], fresh(base("ru")), File(out, "c5-1366x768-default-ru.png"))
            // the short guide of the first open, on top of the default editor
            shoot(root, shots[0], fresh(base("en")), File(out, "c5-1366x768-first-open-guide.png"), guide = true)
            shoot(root, shots[2], fresh(base("en")), File(out, "c5-phone-640x320dp-first-open-guide.png"), guide = true)
            withContext(Dispatchers.Main) { mlabeler.app.ui.HelpGuide.firstOpen = false }
            val text = report(results)
            println(text)
            File(out, "c5-measurements.txt").writeText(text + "\n")
            // the goal of C5: on a computer the toolbar fits without scrolling and the audio gets at least 55%
            for ((k, m) in results) if (k.startsWith("default")) {
                assertEquals(0, m.overflowPx, "$k: the toolbar must not scroll sideways\n$text")
                if ("phone" !in k) assertTrue(m.share >= 0.55, "$k: waveform + spectrogram under 55%\n$text")
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
