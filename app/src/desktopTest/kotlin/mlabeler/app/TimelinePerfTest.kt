package mlabeler.app

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.*
import mlabeler.app.state.AppState
import mlabeler.app.state.EditorState
import mlabeler.app.theme.AppTheme
import mlabeler.app.theme.Themes
import mlabeler.app.ui.Timeline
import mlabeler.app.ui.TimelineStats
import mlabeler.core.audio.Audio
import mlabeler.core.audio.Wav
import java.nio.file.Files
import kotlin.math.sin
import kotlin.test.*

/**
 * What the timeline costs per frame while zooming and scrolling: the UI thread must not render the spectrogram
 * and must not lay out label texts again for labels it has already seen (UX spec A3-A5).
 *
 * A long recording with many phonemes is drawn at 1920 px; 60 zoom steps and 60 scroll steps are timed with the
 * work each frame did (new text layouts, spectrogram pictures, recompositions of the Timeline body).
 */
class TimelinePerfTest {

    private class Frames(val label: String) {
        var count = 0
        var nanos = 0L
        var worstNanos = 0L
        val each = ArrayList<Long>()
        var drawNanos = 0L
        var layouts = 0
        var newTexts = 0
        var measures = 0
        var compositions = 0
        var specRenders = 0
        private fun ms(n: Long) = "%.2f".format(n / 1e6)
        fun report(): String {
            val sorted = each.sorted()
            return "$label: ${count} frames, ${"%.2f".format(nanos / 1e6 / count)} ms/frame avg, median ${ms(sorted[count / 2])} ms, " +
                "p95 ${ms(sorted[(count * 95) / 100])} ms, worst ${ms(worstNanos)} ms (frame ${each.indexOf(worstNanos)}), " +
                "canvas draw ${"%.2f".format(drawNanos / 1e6 / count)} ms/frame, texts laid out again ${"%.2f".format(layouts.toDouble() / count)}/frame, " +
                "new texts ${"%.2f".format(newTexts.toDouble() / count)}/frame, " +
                "measure calls ${"%.1f".format(measures.toDouble() / count)}/frame, " +
                "Timeline compositions ${"%.2f".format(compositions.toDouble() / count)}/frame, " +
                "spectrogram pictures on the render thread ${specRenders}"
        }
    }

    @Test fun zoomAndScrollDoNoHeavyWorkOnTheUiThread() = runBlocking {
        val root = Files.createTempDirectory("mlabeler-perf-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        try {
            writeSyntheticFile(root, seconds = 600.0, sampleRate = 16000, phonemes = 2000)
            val app = withContext(Dispatchers.Main) { AppState(scope).also { it.openFolder(root.path) } }
            val ed = awaitLoaded(app)
            // a compared labelling, shifted a little, so the reference lane is drawn too
            withContext(Dispatchers.Main) {
                val own = ed.doc!!.tiers[0] as mlabeler.core.model.IntervalTier
                val shifted = own.copy(bounds = own.bounds.mapIndexed { i, b -> if (i == 0 || i == own.bounds.lastIndex) b else b + (i % 7) * 0.006 },
                    texts = own.texts.mapIndexed { i, t -> if (i % 11 == 0) "x" else t })
                ed.modelResults[ed.item!!.id] = listOf(EditorState.Reference("model", "", mlabeler.core.model.LabelDoc(listOf(shifted))))
                ed.loadReferences()
            }

            // the picture is made on this thread: anything the test counts here is work the user waits for
            val renderThread = withContext(Dispatchers.Main) { Thread.currentThread() }
            var specOnRenderThread = 0
            TimelineStats.onSpecRender = { if (Thread.currentThread() === renderThread) specOnRenderThread++ }
            TimelineStats.track = true

            val scene = withContext(Dispatchers.Main) {
                ImageComposeScene(1920, 1080, Density(1f), coroutineContext = Dispatchers.Main).also { s ->
                    s.setContent {
                        AppTheme(Themes.byId(app.settings.theme)) {
                            Timeline(ed, app.settings.layout, app.settings.view, {}, Modifier.fillMaxSize())
                        }
                    }
                }
            }
            var time = 0L
            suspend fun frame(): Long {
                val t0 = System.nanoTime()
                withContext(Dispatchers.Main) { scene.render(time) }
                time += 16_000_000
                return System.nanoTime() - t0
            }
            // settle: the first frames lay out every label and build the first pictures; the fade-ins are over
            repeat(40) { frame(); delay(5) }

            // frames kept for comparing the picture before and after a change of the drawing code
            val out = java.io.File("build/timeline-frames").apply { mkdirs() }
            suspend fun shot(name: String, change: () -> Unit) {
                withContext(Dispatchers.Main) {
                    change()
                    // the view starts on a whole pixel, so pictures from different versions of the drawing match
                    ed.viewStart = kotlin.math.round(ed.viewStart * ed.pixelsPerSecond) / ed.pixelsPerSecond
                }
                var img: org.jetbrains.skia.Image? = null
                // pictures made in the background need a moment
                repeat(12) { delay(40); img = withContext(Dispatchers.Main) { scene.render(time) }; time += 16_000_000 }
                out.resolve("$name.png").writeBytes(img!!.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)!!.bytes)
            }
            val home = withContext(Dispatchers.Main) { ed.viewStart to ed.pixelsPerSecond }
            shot("a-start") {}
            shot("b-zoomed") { ed.zoom(2.7, ed.viewStart + 3.0) }
            shot("c-scrolled") { ed.scrollBy(777.0) }
            shot("d-far") { ed.zoom(0.05, ed.viewStart) }
            shot("e-overlay") {
                app.update { it.copy(layout = it.layout.copy(overlay = true, namesOnAudio = true)) }
                ed.zoom(20.0, ed.viewStart)
            }
            shot("f-close") { ed.zoom(40.0, ed.viewStart + 1.0) }
            withContext(Dispatchers.Main) {
                app.update { it.copy(layout = it.layout.copy(overlay = false, namesOnAudio = false)) }
                ed.pixelsPerSecond = home.second; ed.viewStart = home.first
            }
            repeat(20) { frame(); delay(5) }

            suspend fun measure(label: String, steps: Int, step: suspend (Int) -> Unit): Frames {
                val f = Frames(label)
                // the tiles for the current view are there; what follows is the cost of moving the view
                repeat(6) { frame(); delay(10) }
                TimelineStats.reset()
                specOnRenderThread = 0
                for (i in 0 until steps) {
                    withContext(Dispatchers.Main) { step(i) }
                    val n = frame()
                    f.count++
                    f.nanos += n
                    f.each += n
                    if (n > f.worstNanos) f.worstNanos = n
                }
                f.drawNanos = TimelineStats.drawNanos
                f.layouts = TimelineStats.textLayouts
                f.newTexts = TimelineStats.newTexts
                f.measures = TimelineStats.textMeasures
                f.compositions = TimelineStats.compositions
                f.specRenders = specOnRenderThread
                return f
            }

            // zoom in and out around the middle of the view, as a wheel or a pinch does
            val zoom = measure("zoom", 60) { i ->
                ed.zoom(if (i % 20 < 10) 1.08 else 1 / 1.08, ed.viewStart + ed.visibleDuration / 2)
            }
            // scroll at a fixed scale, forward then back
            val scroll = measure("scroll", 60) { i -> ed.scrollBy(if (i % 20 < 10) 120.0 else -120.0) }

            println("[timeline-perf] " + zoom.report())
            println("[timeline-perf] " + scroll.report())
            for (f in listOf(zoom, scroll)) println("[timeline-perf] ${f.label} frames, ms: " + f.each.joinToString(" ") { "%.1f".format(it / 1e6) })

            withContext(Dispatchers.Main) { scene.close() }

            // A4: the spectrogram is rendered in the background, never while a frame is being drawn
            assertEquals(0, zoom.specRenders, "zoom frames rendered the spectrogram on the UI thread")
            assertEquals(0, scroll.specRenders, "scroll frames rendered the spectrogram on the UI thread")
            // A5: scrolling without zooming measures no text it has already seen
            assertEquals(0, scroll.layouts, "scroll frames laid out text again")
            // A3: moving the view redraws the canvas only
            assertEquals(0, zoom.compositions, "zooming recomposed the Timeline body")
            assertEquals(0, scroll.compositions, "scrolling recomposed the Timeline body")
        } finally {
            TimelineStats.onSpecRender = null
            TimelineStats.track = false
            scope.cancel()
            root.deleteRecursively()
        }
    }

    private suspend fun awaitLoaded(app: AppState): EditorState {
        withTimeout(600_000) {
            // all of the analysis: a pitch curve arriving in the middle of the measurement recomposes the timeline
            // once (its piano roll buttons), which is not the cost of moving the view
            while (withContext(Dispatchers.Main) {
                    val ed = app.editor
                    ed?.doc == null || ed.audio == null || ed.peaks == null || ed.spectrogram == null ||
                        ed.spectrogramProgress < ed.spectrogram!!.frames || ed.pitch == null || ed.power == null
                }) delay(50)
        }
        return withContext(Dispatchers.Main) { app.editor!! }
    }

    /** A recording with speech-like noise and a labelling of [phonemes] intervals over it. */
    private fun writeSyntheticFile(root: java.io.File, seconds: Double, sampleRate: Int, phonemes: Int) {
        val n = (seconds * sampleRate).toInt()
        val samples = FloatArray(n)
        var phase = 0.0
        for (i in 0 until n) {
            val t = i.toDouble() / sampleRate
            // a tone that slides, with some noise: the spectrogram and the waveform both have something to show
            phase += 2 * Math.PI * (180 + 120 * sin(t * 1.7)) / sampleRate
            samples[i] = (0.4 * sin(phase) + 0.05 * sin(i * 0.37)).toFloat()
        }
        root.resolve("long.wav").writeBytes(Wav.encode16(Audio(sampleRate, samples)))
        val names = listOf("a", "i", "u", "e", "o", "k", "s", "t", "n", "h", "m", "r", "w", "g", "z", "d", "b", "p")
        val lab = StringBuilder()
        for (i in 0 until phonemes) {
            val s = seconds * i / phonemes
            val e = seconds * (i + 1) / phonemes
            lab.append((s * 1e7).toLong()).append(' ').append((e * 1e7).toLong()).append(' ')
                .append(names[i % names.size]).append('\n')
        }
        root.resolve("long.lab").writeText(lab.toString())
    }
}
