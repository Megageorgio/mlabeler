package mlabeler.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.*
import mlabeler.app.state.AppSettings
import mlabeler.app.state.AppState
import mlabeler.app.state.EditorState
import mlabeler.app.state.Mode
import mlabeler.app.theme.AppTheme
import mlabeler.app.theme.Themes
import mlabeler.app.ui.Command
import mlabeler.app.ui.Commands
import mlabeler.app.ui.Geom
import mlabeler.app.ui.Timeline
import mlabeler.app.ui.geom
import mlabeler.app.ui.laneTiers
import mlabeler.core.audio.Audio
import mlabeler.core.audio.Wav
import mlabeler.core.model.IntervalTier
import mlabeler.core.model.LabelDoc
import java.io.File
import java.nio.file.Files
import kotlin.math.sin

/** Runs [body] on a fresh [TimelineHarness] with [settings] applied to the defaults. */
internal fun timelineUi(settings: (AppSettings) -> AppSettings = { it }, body: suspend TimelineHarness.() -> Unit) = runBlocking {
    TimelineHarness.open(settings).use { it.body() }
}

/** Parts asked to play (seconds, rounded to µs) while [body] runs. */
internal suspend fun TimelineHarness.played(body: suspend () -> Unit): List<Pair<Double, Double>> {
    val got = ArrayList<Pair<Double, Double>>()
    main { ed.onPlay = { a, b -> got += Math.round(a * 1e6) / 1e6 to Math.round(b * 1e6) / 1e6 } }
    try { body() } finally { main { ed.onPlay = null } }
    return got
}

/**
 * The timeline of a small labelled recording in an [ImageComposeScene], driven by synthetic mouse events the way a
 * user drives it: press, move, release, with the time of each event (so double clicks are told from single ones).
 *
 * The recording is [SECONDS] long with [PHONEMES] equal phonemes; the view shows it from 0 at [PPS] pixels per
 * second, so every phoneme is 90 px wide.
 */
internal class TimelineHarness private constructor(
    val app: AppState, val ed: EditorState, val scene: ImageComposeScene, private val root: File, private val scope: CoroutineScope,
) : AutoCloseable {
    /** Event time, ms: separate clicks are a second apart, so none of them is a double click by accident. */
    var time = 10_000L

    val g: Geom get() = geom(IntSize(W, H), 1f, app.settings.layout, ed.laneTiers())

    fun x(t: Double) = ((t - ed.viewStart) * ed.pixelsPerSecond).toFloat()
    fun bound(k: Int, b: Int) = (ed.doc!!.tiers[k] as IntervalTier).bounds[b]
    /** A point in the lower half of a label lane (away from the label text near the top). */
    fun onTier(k: Int, t: Double) = Offset(x(t), g.tierTop(k) + g.tierH * 0.8f)
    /** A point near the top of a label lane, where the label text is. */
    fun onTierTop(k: Int, t: Double) = Offset(x(t), g.tierTop(k) + g.tierH * 0.15f)
    fun onAudio(t: Double) = Offset(x(t), (g.waveTop + g.waveBottom) / 2)

    suspend fun render() = withContext(Dispatchers.Main) { scene.render(time * 1_000_000) }

    /** Saves the current frame as build/ux-shots/[name].png. */
    suspend fun shot(name: String): File {
        val img = render()
        val out = File("build/ux-shots").apply { mkdirs() }.resolve("$name.png")
        out.writeBytes(img.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)!!.bytes)
        return out
    }

    private suspend fun send(type: PointerEventType, p: Offset, buttons: PointerButtons, button: PointerButton?) {
        withContext(Dispatchers.Main) {
            scene.sendPointerEvent(type, p, timeMillis = time, type = PointerType.Mouse, buttons = buttons, button = button)
        }
        render()
    }

    private fun pressed(b: PointerButton) = PointerButtons(isPrimaryPressed = b == PointerButton.Primary, isSecondaryPressed = b == PointerButton.Secondary)

    suspend fun press(p: Offset, b: PointerButton = PointerButton.Primary) = send(PointerEventType.Press, p, pressed(b), b)
    suspend fun moveTo(p: Offset, b: PointerButton = PointerButton.Primary) { time += 8; send(PointerEventType.Move, p, pressed(b), null) }
    suspend fun release(p: Offset, b: PointerButton = PointerButton.Primary) { time += 8; send(PointerEventType.Release, p, PointerButtons(), b) }
    suspend fun hover(p: Offset) { time += 8; send(PointerEventType.Move, p, PointerButtons(), null) }

    suspend fun click(p: Offset, b: PointerButton = PointerButton.Primary) {
        time += 1000
        hover(p)
        press(p, b)
        release(p, b)
    }

    suspend fun wheel(p: Offset, delta: Offset, modifiers: androidx.compose.ui.input.pointer.PointerKeyboardModifiers = androidx.compose.ui.input.pointer.PointerKeyboardModifiers()) {
        time += 100
        withContext(Dispatchers.Main) {
            scene.sendPointerEvent(PointerEventType.Scroll, p, scrollDelta = delta, timeMillis = time,
                type = PointerType.Mouse, keyboardModifiers = modifiers)
        }
        render()
    }

    suspend fun doubleClick(p: Offset) {
        click(p)
        time += 60
        press(p); release(p)
    }

    /** Press at [from], [steps] moves to [to], release there. */
    suspend fun drag(from: Offset, to: Offset, steps: Int = 10, b: PointerButton = PointerButton.Primary) {
        time += 1000
        hover(from)
        press(from, b)
        for (i in 1..steps) moveTo(from + (to - from) * (i.toFloat() / steps), b)
        release(to, b)
    }

    /** Runs the command a key without modifiers is bound to, as the editor's key handler would. */
    suspend fun key(k: androidx.compose.ui.input.key.Key) = withContext(Dispatchers.Main) {
        val c: Command = Commands.all.first { c -> (c.mode == null || c.mode == Mode.Labels) && c.keys.any { it.key == k && !it.ctrl && !it.shift && !it.alt } }
        c.run(ed, app)
    }

    suspend fun <T> main(body: () -> T): T = withContext(Dispatchers.Main) { body() }

    override fun close() {
        runBlocking(Dispatchers.Main) { scene.close() }
        scope.cancel()
        root.deleteRecursively()
    }

    companion object {
        const val W = 1000
        const val H = 500
        const val SECONDS = 3.0
        const val PHONEMES = 10
        const val PPS = 300.0

        /** Opens the recording with [settings] (the defaults unless given) and shows it. */
        suspend fun open(settings: (AppSettings) -> AppSettings = { it }): TimelineHarness {
            val root = Files.createTempDirectory("mlabeler-ui-").toFile()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            val sr = 16000
            val n = (SECONDS * sr).toInt()
            root.resolve("a.wav").writeBytes(Wav.encode16(Audio(sr, FloatArray(n) { i -> (0.3 * sin(i * 0.05) + 0.05 * sin(i * 0.71)).toFloat() })))
            val bounds = List(PHONEMES + 1) { it * SECONDS / PHONEMES }
            val names = List(PHONEMES) { listOf("a", "k", "i", "s", "u")[it % 5] }
            root.resolve("a.lab").writeText(mlabeler.core.format.HtkLab.write(LabelDoc(listOf(IntervalTier("phones", bounds, names)))))
            val app = withContext(Dispatchers.Main) {
                AppState(scope).also { a ->
                    // the defaults of this version, whatever an earlier test left in the test settings file
                    a.update { settings(AppSettings(setupDone = true, seenHelp = true, tipsAtStart = false)) }
                    a.openFolder(root.path)
                }
            }
            withTimeout(30_000) {
                while (withContext(Dispatchers.Main) { app.editor.let { it?.doc == null || it.audio == null || it.loading } }) delay(10)
            }
            val ed = withContext(Dispatchers.Main) { app.editor!! }
            val scene = withContext(Dispatchers.Main) {
                ImageComposeScene(W, H, Density(1f), coroutineContext = Dispatchers.Main).also { s ->
                    s.setContent {
                        AppTheme(Themes.byId(app.settings.theme)) {
                            Timeline(ed, app.settings.layout, app.settings.view, {}, Modifier.fillMaxSize())
                        }
                    }
                }
            }
            val h = TimelineHarness(app, ed, scene, root, scope)
            h.render()
            withContext(Dispatchers.Main) {
                ed.setViewWidth(W.toFloat())
                ed.pixelsPerSecond = PPS
                ed.viewStart = 0.0
            }
            repeat(3) { h.render(); delay(5) }
            return h
        }
    }
}
