package mlabeler.app

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.*
import mlabeler.app.state.AppSettings
import mlabeler.app.state.AppState
import mlabeler.app.state.Environments
import mlabeler.app.state.ToolbarGroups
import mlabeler.app.ui.EditorProbe
import mlabeler.app.ui.LocalWindowFrame
import mlabeler.app.ui.WindowFrame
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
 * Pictures of the toolbar (names of the groups under, over or off; with and without button names; computers, phones
 * and tablets) saved in build/ux-shots/toolbar. Not a check of looks: only that every picture is drawn, and the
 * widths by which the toolbar scrolls are written down next to them.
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

    private class Shot(
        val name: String, val width: Int, val height: Int, val language: String = "en", val theme: String = "modern-dark",
        val allGroups: Boolean = false, val scroll: Float = 0f, val density: Float = 1f, val touch: Boolean = false,
        val place: String = "bottom", val labels: Boolean = true, val big: Boolean = true,
    )

    private val shots = listOf(
        Shot("1366-en", 1366, 768),
        Shot("1366-ru", 1366, 768, language = "ru"),
        Shot("1920-en", 1920, 1080),
        Shot("1366-light-en", 1366, 768, theme = "modern-light"),
        // all the groups on: the toolbar is much wider than the window, shown scrolled half way
        Shot("1366-all-groups-middle-ru", 1366, 768, language = "ru", allGroups = true, scroll = 0.5f),
        Shot("1366-names-top-ru", 1366, 768, language = "ru", place = "top"),
        Shot("1366-names-off-ru", 1366, 768, language = "ru", place = "none"),
        // no names under the buttons: only icons (and the values of the text tools)
        Shot("1366-icons-only-ru", 1366, 768, language = "ru", labels = false),
    )

    /** Phones and tablets, drawn on the computer (not on a device): no menu bar, the size button as there. */
    private val touchShots = listOf(
        Shot("phone-landscape-851x393dp", 1702, 786, language = "ru", density = 2f, touch = true),
        Shot("phone-landscape-851x393dp-middle", 1702, 786, language = "ru", density = 2f, touch = true, scroll = 0.5f),
        Shot("tablet-landscape-1280x800dp", 1920, 1200, language = "ru", density = 1.5f, touch = true),
        Shot("tablet-portrait-800x1280dp", 1200, 1920, language = "ru", density = 1.5f, touch = true),
    )

    private fun settings(shot: Shot): AppSettings {
        val base = AppSettings(language = shot.language, theme = shot.theme, setupDone = true, seenHelp = true, tipsAtStart = false,
            updates = mlabeler.app.state.UpdateSettings(checkOnStart = false))
        val s = Environments.apply(base, Environments.byId(AppSettings().environment)!!)
        val tb = s.toolbar.copy(labelPlace = shot.place, labels = shot.labels, big = shot.big)
        val g = s.copy(toolbar = if (shot.allGroups) tb.copy(groups = ToolbarGroups.all) else tb)
        return if (shot.touch) g.copy(menuBar = false, toolbar = g.toolbar.copy(scaleButton = true)) else g
    }

    private fun writeFolder(root: File) {
        val sr = 16000
        val seconds = 4.0
        val n = (sr * seconds).toInt()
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

    private suspend fun shoot(root: File, shot: Shot, file: File): Int = coroutineScope {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        try {
            File(Platform.dataDir(), "settings.json").delete()
            val app = withContext(Dispatchers.Main) {
                AppState(scope).also {
                    it.update { settings(shot) }
                    it.showTips = false
                    it.openFolder(root.path)
                }
            }
            withTimeout(20000) { while (withContext(Dispatchers.Main) { app.editor?.doc == null }) delay(10) }
            val ed = withContext(Dispatchers.Main) { app.editor!! }
            withTimeout(20000) { while (withContext(Dispatchers.Main) { ed.loading }) delay(10) }
            EditorProbe.toolbar = null
            val scene = ImageComposeScene(shot.width, shot.height, Density(shot.density), coroutineContext = Dispatchers.Unconfined) {
                if (shot.touch) App(app) else CompositionLocalProvider(LocalWindowFrame provides Frame) { App(app) }
            }
            try {
                var t = 0L
                fun frame() = scene.render(t).also { t += 50_000_000L }
                withTimeout(20000) {
                    while (true) {
                        frame()
                        val s = withContext(Dispatchers.Main) { ed.spectrogram?.let { ed.spectrogramProgress >= it.frames } == true }
                        if (s) break
                        delay(50)
                    }
                }
                repeat(20) { frame(); delay(30) }
                val bar = EditorProbe.toolbar
                if (shot.scroll > 0f && bar != null) {
                    withContext(Dispatchers.Main) { bar.scrollTo((bar.maxValue * shot.scroll).toInt()) }
                    repeat(10) { frame(); delay(30) }
                }
                val image = frame()
                file.parentFile.mkdirs()
                file.writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
                bar?.maxValue ?: 0
            } finally {
                scene.close()
            }
        } finally {
            scope.cancel()
            File(Platform.dataDir(), "settings.json").delete()
        }
    }

    private fun outDir(): File {
        val here = File(System.getProperty("user.dir")).absoluteFile
        return (if (here.name == "app") here.parentFile else here).resolve("build/ux-shots/toolbar").also { it.mkdirs() }
    }

    private fun take(list: List<Shot>, measurements: String) = runBlocking {
        val root = Files.createTempDirectory("mlabeler-toolbar-").toFile()
        val out = outDir()
        val report = StringBuilder()
        try {
            writeFolder(root)
            for (shot in list) {
                val over = shoot(root, shot, File(out, shot.name + ".png"))
                assertTrue(File(out, shot.name + ".png").length() > 0, shot.name)
                report.append(shot.name).append(": toolbar ").append(if (over > 0) "scrolls by $over px" else "fits").append('\n')
            }
        } finally {
            root.deleteRecursively()
        }
        println(report)
        File(out, measurements).writeText(report.toString())
    }

    @Test fun pictures() = take(shots, "measurements.txt")

    @Test fun touchPictures() = take(touchShots, "measurements-touch.txt")
}
