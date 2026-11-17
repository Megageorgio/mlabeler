package mlabeler.app

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.*
import mlabeler.app.state.AppSettings
import mlabeler.app.state.AppState
import mlabeler.app.state.EditorState
import mlabeler.app.state.Selection
import mlabeler.core.audio.Audio
import mlabeler.core.audio.Wav
import mlabeler.core.edit.BoundRef
import mlabeler.core.edit.IntervalRef
import mlabeler.core.model.IntervalTier
import mlabeler.core.model.LabelDoc
import java.io.File
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Pictures of the whole editor at 1600x900 for the UX rounds: a short recording with a words and a phonemes tier,
 * a selected phoneme (or a selected boundary), the playhead and the cursor, in the themes that matter. They are
 * written to build/ux-shots/current/; a copy made before a change gives the "before" pictures of the same frames.
 * The modern-dark ones also get a greyscale copy: what is selected must be told apart without colour (UX spec C1).
 */
class UxShotsTest {
    private val themes = listOf("modern-dark", "modern-light", "calm-dark")

    /** What each picture shows: the selection, and whether the pitch lane is on. */
    private enum class Kind { Phoneme, Boundary, Pitch }

    @Test fun editorPictures() = runBlocking {
        val root = Files.createTempDirectory("mlabeler-shots-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        // in the project's build folder (tests run in app/)
        val project = generateSequence(File("").absoluteFile) { it.parentFile }.firstOrNull { File(it, "settings.gradle.kts").exists() } ?: File("")
        val out = File(project, "build/ux-shots/current").apply { mkdirs() }
        val saved = AppSettings.load()
        try {
            writeFile(root)
            val app = withContext(Dispatchers.Main) {
                AppState(scope).also {
                    // (the settings file of the tests is put back at the end)
                    it.update { s -> s.copy(setupDone = true, tipsAtStart = false, seenHelp = true) }
                    it.showTips = false
                    it.openFolder(root.path)
                }
            }
            val ed = awaitLoaded(app)
            val scene = withContext(Dispatchers.Main) {
                ImageComposeScene(1600, 900, Density(1f), coroutineContext = Dispatchers.Main).also { s -> s.setContent { App(app) } }
            }
            var time = 0L
            suspend fun render(): org.jetbrains.skia.Image {
                val img = withContext(Dispatchers.Main) { scene.render(time) }
                time += 16_000_000
                return img
            }
            repeat(30) { render(); delay(10) }
            val known = withContext(Dispatchers.Main) { mlabeler.app.theme.Themes.all.map { it.id } }
            for (theme in themes) {
                // calm-dark exists only from UX round 2 on: before it the picture would show the default
                if (theme !in known) continue
                for (kind in Kind.entries) {
                    withContext(Dispatchers.Main) {
                        // the pitch picture: its own lane with the piano keys
                        app.update { it.copy(theme = theme, layout = it.layout.copy(showPitch = kind == Kind.Pitch, pitchOverSpectrogram = false)) }
                        set(ed, kind)
                    }
                    var img: org.jetbrains.skia.Image? = null
                    // pictures made in the background (spectrogram tiles, pitch) need a moment
                    repeat(15) { delay(40); img = render() }
                    val bytes = img!!.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)!!.bytes
                    val name = "$theme-${kind.name.lowercase()}"
                    File(out, "$name.png").writeBytes(bytes)
                    if (theme.endsWith("-dark")) File(out, "$name-grey.png").writeBytes(greyscale(bytes))
                }
            }
            // without the minimap: the overview strip at the bottom of the ruler takes its place
            withContext(Dispatchers.Main) {
                app.update { it.copy(theme = "modern-dark", layout = it.layout.copy(showPitch = false, minimap = false)) }
                set(ed, Kind.Phoneme)
            }
            var plain: org.jetbrains.skia.Image? = null
            repeat(15) { delay(40); plain = render() }
            File(out, "modern-dark-no-minimap.png").writeBytes(plain!!.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)!!.bytes)
            withContext(Dispatchers.Main) {
                app.update { saved }
                scene.close()
            }
            assertTrue(File(out, "modern-dark-phoneme.png").length() > 0)
        } finally {
            scope.cancel()
            // whatever the closing app wrote, the settings other tests read stay as they were
            AppSettings.save(saved)
            root.deleteRecursively()
        }
    }

    private fun set(ed: EditorState, kind: Kind) {
        val phones = ed.doc!!.tiers[1] as IntervalTier
        // a notes tier too, one note per syllable (in the pitch lane they are bars at their pitch)
        if (ed.doc!!.tiers.size < 3) {
            val syllables = listOf(1 to 3, 4 to 5, 6 to 7, 8 to 9, 10 to 11, 12 to 14)
            val midi = listOf(55.0, 57.0, 59.0, 60.0, 57.0, 55.0)
            ed.commit(LabelDoc(ed.doc!!.tiers + mlabeler.core.model.NoteTier("notes", syllables.mapIndexed { i, (a, b) ->
                mlabeler.core.model.Note(phones.startOf(a), phones.endOf(b), midi[i])
            })))
        }
        ed.activeTier = 1
        ed.range = null
        ed.selection = when (kind) {
            // "i" of "konnichiwa"
            Kind.Phoneme, Kind.Pitch -> Selection.Interval(IntervalRef(1, 5))
            // between "e" and "k" of "sekai"
            Kind.Boundary -> Selection.Bound(BoundRef(1, 12))
        }
        if (kind == Kind.Boundary) ed.range = phones.startOf(13) to phones.endOf(14)
        // the playhead is only set by playback: a still picture sets it the way playback does
        EditorState::class.java.getDeclaredMethod("setPlayhead", java.lang.Double::class.java).apply { isAccessible = true }
            .invoke(ed, phones.startOf(8) + 0.04)
        // the mouse over the "a" of "konnichiwa", clear of any boundary
        ed.cursor = phones.startOf(9) + 0.11
    }

    private suspend fun awaitLoaded(app: AppState): EditorState {
        withTimeout(120_000) {
            while (withContext(Dispatchers.Main) {
                    val ed = app.editor
                    ed?.doc == null || ed.audio == null || ed.peaks == null || ed.spectrogram == null ||
                        ed.spectrogramProgress < ed.spectrogram!!.frames || ed.pitch == null
                }) delay(50)
        }
        return withContext(Dispatchers.Main) { app.editor!! }
    }

    /** Rec. 709 luma of each pixel. */
    private fun greyscale(png: ByteArray): ByteArray {
        val img = javax.imageio.ImageIO.read(png.inputStream())
        val g = java.awt.image.BufferedImage(img.width, img.height, java.awt.image.BufferedImage.TYPE_INT_RGB)
        for (y in 0 until img.height) for (x in 0 until img.width) {
            val p = img.getRGB(x, y)
            val l = (0.2126 * ((p shr 16) and 0xFF) + 0.7152 * ((p shr 8) and 0xFF) + 0.0722 * (p and 0xFF)).toInt().coerceIn(0, 255)
            g.setRGB(x, y, (l shl 16) or (l shl 8) or l)
        }
        val o = java.io.ByteArrayOutputStream()
        javax.imageio.ImageIO.write(g, "png", o)
        return o.toByteArray()
    }

    /**
     * "konnichiwa sekai": vowels voiced with a few formants, nasals quieter, consonants as noise, pauses nearly
     * silent; the labels match the sounds, so the picture looks like a real labelling.
     */
    private fun writeFile(root: File) {
        val sr = 16000
        val phones = listOf(
            "SP" to 0.30, "k" to 0.07, "o" to 0.14, "N" to 0.09, "n" to 0.06, "i" to 0.12, "ch" to 0.10, "i" to 0.10,
            "w" to 0.07, "a" to 0.20, "s" to 0.13, "e" to 0.15, "k" to 0.08, "a" to 0.16, "i" to 0.22, "SP" to 0.35,
        )
        val formants = mapOf("a" to (800.0 to 1200.0), "i" to (300.0 to 2300.0), "u" to (350.0 to 1300.0), "e" to (450.0 to 1900.0), "o" to (500.0 to 850.0))
        val bounds = ArrayList<Double>()
        bounds.add(0.0)
        for ((_, d) in phones) bounds.add(bounds[bounds.size - 1] + d)
        val n = (bounds.last() * sr).toInt()
        val s = FloatArray(n)
        val rnd = Random(7)
        var phase = 0.0
        for (i in 0 until n) {
            val t = i.toDouble() / sr
            val k = bounds.indexOfLast { it <= t }.coerceIn(0, phones.size - 1)
            val p = phones[k].first
            val a0 = bounds[k]; val a1 = bounds[k + 1]
            // soft edges, so the waveform has the shape of syllables
            val env = minOf(1.0, (t - a0) / 0.02, (a1 - t) / 0.02).coerceIn(0.0, 1.0)
            val f0 = 150 + 25 * sin(2 * PI * t * 0.8) - 20 * t
            phase += 2 * PI * f0 / sr
            fun voiced(f1: Double, f2: Double): Double {
                var v = 0.0
                for (h in 1..40) {
                    val f = h * f0
                    val w = exp(-((f - f1) / 140).let { it * it }) + 0.6 * exp(-((f - f2) / 200).let { it * it }) + 0.08 / h
                    v += w * sin(h * phase)
                }
                return v * 0.12
            }
            val noise = rnd.nextDouble(-1.0, 1.0)
            val v = when (p) {
                "SP" -> noise * 0.004
                "N", "n" -> voiced(250.0, 1100.0) * 0.45
                "w" -> voiced(350.0, 800.0) * 0.6
                "k" -> noise * (if (t - a0 < 0.03) 0.25 else 0.05)
                "s", "ch" -> noise * 0.18 * (0.5 + 0.5 * sin(i * 2.7))
                else -> formants[p]!!.let { (f1, f2) -> voiced(f1, f2) + noise * 0.01 }
            }
            s[i] = (v * env).toFloat().coerceIn(-0.98f, 0.98f)
        }
        root.resolve("hello.wav").writeBytes(Wav.encode16(Audio(sr, s)))
        val words = IntervalTier(
            "words",
            listOf(0.0, bounds[1], bounds[10], bounds[15], bounds[16]),
            listOf("", "konnichiwa", "sekai", ""),
        )
        val ph = IntervalTier("phones", bounds, phones.map { it.first })
        root.resolve("hello.TextGrid").writeText(mlabeler.core.format.TextGridFormat.write(LabelDoc(listOf(words, ph)), bounds.last()))
    }
}
