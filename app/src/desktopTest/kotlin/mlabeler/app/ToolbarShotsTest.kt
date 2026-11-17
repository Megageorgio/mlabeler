package mlabeler.app

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.*
import mlabeler.app.state.AppSettings
import mlabeler.app.state.AppState
import mlabeler.app.state.EditorState
import mlabeler.app.state.Environments
import mlabeler.app.ui.LocalWindowFrame
import mlabeler.app.ui.WindowFrame
import mlabeler.core.audio.Audio
import mlabeler.core.audio.Wav
import mlabeler.core.edit.IntervalRef
import mlabeler.core.model.IntervalTier
import mlabeler.core.model.LabelDoc
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.*

/**
 * Pictures of the top toolbar on a computer (build/ux-shots/toolbar): the default and the labelled style in English
 * and Russian, a narrow window, playback and a selection. Each frame is saved whole and as a strip of the bar.
 */
class ToolbarShotsTest {
    private object Frame : WindowFrame {
        override val maximized = true
        override val systemButtons = false
        override val icon: androidx.compose.ui.graphics.painter.Painter? = null
        override fun minimize() {}
        override fun toggleMaximize() {}
        override fun close() {}
        @Composable override fun DragArea(modifier: Modifier, content: @Composable () -> Unit) = Box(modifier) { content() }
    }

    private fun base(language: String) = AppSettings(language = language, setupDone = true, seenHelp = true, tipsAtStart = false,
        updates = mlabeler.app.state.UpdateSettings(checkOnStart = false))

    internal fun quiet(language: String) = Environments.apply(base(language), Environments.byId(AppSettings().environment)!!)
    internal fun labelled(language: String) = Environments.apply(base(language), Environments.byId("basic")!!)

    internal fun writeFolder(root: File, files: List<String> = listOf("song", "song2", "song3")) {
        val sr = 16000
        val seconds = 4.0
        val n = (sr * seconds).toInt()
        val notes = doubleArrayOf(220.0, 247.0, 262.0, 294.0, 330.0, 294.0, 262.0, 247.0)
        val samples = FloatArray(n) { i ->
            val t = i.toDouble() / sr
            val k = (t / seconds * notes.size).toInt().coerceIn(0, notes.size - 1)
            var v = 0.0
            for (h in 1..6) v += sin(2 * PI * notes[k] * h * t) / h
            (v * 0.25).toFloat()
        }
        for (name in files) {
            root.resolve("$name.wav").writeBytes(Wav.encode16(Audio(sr, samples)))
            val names = listOf("SP", "k", "a", "s", "a", "n", "o", "t", "a", "m", "i", "SP")
            val bounds = List(names.size + 1) { it * seconds / names.size }
            root.resolve("$name.lab").writeText(mlabeler.core.format.HtkLab.write(LabelDoc(listOf(IntervalTier("phones", bounds, names)))))
        }
    }

    /** Playback without a sound device: the state the program shows while playing. */
    @Suppress("UNCHECKED_CAST")
    private fun fakePlaying(ed: EditorState, at: Double) {
        fun state(name: String) = EditorState::class.java.getDeclaredField("$name\$delegate").also { it.isAccessible = true }.get(ed) as MutableState<Any?>
        state("playing").value = true
        state("playhead").value = at
    }

    internal suspend fun shoot(root: File, out: File, name: String, width: Int, height: Int, settings: AppSettings, inspect: () -> Unit = {}, prepare: (EditorState) -> Unit = {}): Unit = coroutineScope {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        try {
            File(Platform.dataDir(), "settings.json").delete()
            val app = withContext(Dispatchers.Main) {
                AppState(scope).also { it.update { settings }; it.showTips = false; it.openFolder(root.path) }
            }
            withTimeout(20000) { while (withContext(Dispatchers.Main) { app.editor?.doc == null }) delay(10) }
            val ed = withContext(Dispatchers.Main) { app.editor!! }
            withTimeout(20000) { while (withContext(Dispatchers.Main) { ed.loading }) delay(10) }
            withContext(Dispatchers.Main) { ed.cursor = 1.234; prepare(ed) }
            val scene = ImageComposeScene(width, height, Density(1f), coroutineContext = Dispatchers.Unconfined) {
                CompositionLocalProvider(LocalWindowFrame provides Frame) { App(app) }
            }
            try {
                var t = 0L
                fun frame() = scene.render(t).also { t += 50_000_000L }
                repeat(30) { frame(); delay(30) }
                val image = frame()
                // the last frame is still on: what it placed can be looked at before the scene goes
                inspect()
                val png = image.encodeToData(EncodedImageFormat.PNG)!!.bytes
                File(out, "$name.png").writeBytes(png)
                // the bar alone, under the window title, for comparing
                val full = javax.imageio.ImageIO.read(png.inputStream())
                javax.imageio.ImageIO.write(full.getSubimage(0, 0, width, 84), "png", File(out, "$name-bar.png"))
            } finally {
                scene.close()
            }
        } finally {
            scope.cancel()
            File(Platform.dataDir(), "settings.json").delete()
        }
    }

    @Test fun pictures(): Unit = runBlocking {
        val root = Files.createTempDirectory("mlabeler-toolbar-").toFile()
        val here = File(System.getProperty("user.dir")).absoluteFile
        val out = (if (here.name == "app") here.parentFile else here).resolve("build/ux-shots/toolbar").also { it.mkdirs() }
        try {
            writeFolder(root)
            for (lang in listOf("en", "ru")) {
                shoot(root, out, "1366x768-$lang", 1366, 768, quiet(lang))
                shoot(root, out, "1920x1080-$lang", 1920, 1080, quiet(lang))
                shoot(root, out, "labelled-1366x768-$lang", 1366, 768, labelled(lang))
            }
            // wide enough for every labelled group, the language dropdown included
            shoot(root, out, "labelled-1920x1080-en", 1920, 1080, labelled("en"))
            shoot(root, out, "narrow-1000x700-en", 1000, 700, quiet("en"))
            shoot(root, out, "narrow-720x700-en", 720, 700, quiet("en"))
            shoot(root, out, "labelled-narrow-1000x700-en", 1000, 700, labelled("en"))
            shoot(root, out, "playing-1366x768-en", 1366, 768, quiet("en")) { fakePlaying(it, 2.345) }
            shoot(root, out, "selection-1366x768-en", 1366, 768, quiet("en")) { it.selectInterval(IntervalRef(0, 3), reveal = false) }
        } finally {
            root.deleteRecursively()
        }
    }
}
