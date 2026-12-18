package mlabeler.app.ui

import androidx.compose.ui.graphics.graphicsLayer

import androidx.compose.material3.Text
import androidx.compose.foundation.clickable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isAltPressed
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import mlabeler.app.Platform
import mlabeler.app.imageFromArgb
import mlabeler.app.resizeHorizontalIcon
import mlabeler.app.state.EditorState
import mlabeler.app.state.MouseActions
import mlabeler.app.state.LayoutSettings
import mlabeler.app.state.Mode
import mlabeler.core.format.get
import mlabeler.app.state.Selection
import mlabeler.app.state.ViewSettings
import mlabeler.app.theme.T
import mlabeler.app.theme.Themes
import mlabeler.app.theme.Tokens
import mlabeler.core.check.Problem
import mlabeler.core.check.Severity
import mlabeler.core.dsp.Spectrogram
import mlabeler.core.edit.BoundRef
import mlabeler.core.edit.IntervalRef
import mlabeler.core.model.IntervalTier
import mlabeler.core.model.LabelDoc
import mlabeler.core.model.NoteTier
import mlabeler.core.model.PointTier
import mlabeler.core.model.name
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.time.TimeSource

/** Width of the piano keys at the left of the pitch lane, dp. */
internal const val PIANO_KEYS = 22f

internal sealed interface Region {
    data object Ruler : Region
    data object Wave : Region
    data object Spec : Region
    data class Tier(val index: Int) : Region
    data object WaveSpecSplit : Region
    data object TierSplit : Region
    /** The line between two lanes ([above], [below] are lane ids), dragged to share the height differently. */
    data class LaneSplit(val above: String, val below: String) : Region
}

/** Vertical layout of the timeline in pixels. */
internal class Geom(
    val width: Float,
    val height: Float,
    val ruler: Float,
    val waveTop: Float,
    val waveBottom: Float,
    val specTop: Float,
    val specBottom: Float,
    val tiersTop: Float,
    val tierH: Float,
    val tierCount: Int,
    val pitchTop: Float = 0f,
    val pitchBottom: Float = 0f,
    val powerTop: Float = 0f,
    val powerBottom: Float = 0f,
    val overlay: Boolean = false,
    val tiersOnTop: Boolean = false,
    val dim: Float = 0f,
    val waveFill: Float = 0f,
    val namesOnAudio: Boolean = false,
    val namesX: Float = 0.5f,
    val namesY: Float = 0.5f,
    /** Lines between neighbouring lanes: y and the lanes above and below. */
    val splits: List<Triple<Float, String, String>> = emptyList(),
    /** Each shown lane's top and bottom, by id. */
    val lanes: Map<String, Pair<Float, Float>> = emptyMap(),
    /** Height shared by the audio lanes (for dragging their lines). */
    val audioArea: Float = 0f,
    /** Lane sizes can't be changed (no grips, the lines between lanes are not grabbed). */
    val locked: Boolean = false,
    /** Tiers hidden from the picture (ascending): they get no lane, the tiers after them move up. */
    val hiddenTiers: List<Int> = emptyList(),
) {
    val tiersBottom: Float get() = tiersTop + tierH * tierCount
    val audioTop: Float get() = min(waveTop, specTop)
    val audioBottom: Float get() = maxOf(waveBottom, specBottom, pitchBottom, powerBottom)
    /** Line between the waveform and the spectrogram lanes (whichever is on top). */
    val waveSpecLine: Float get() = if (specTop >= waveBottom) waveBottom else specBottom

    fun region(y: Float, grab: Float): Region? {
        if (y < ruler) return Region.Ruler
        if (!locked) for ((ly, a, b) in splits) if (abs(y - ly) < grab / 2) return Region.LaneSplit(a, b)
        if (tierCount > 0 && y >= tiersTop && y < tiersBottom) {
            return Region.Tier(tierInLane(((y - tiersTop) / tierH).toInt().coerceIn(0, tierCount - 1)))
        }
        if (!locked) for ((ly, a, b) in splits) if (abs(y - ly) < grab / 2) return Region.LaneSplit(a, b)
        if (y in specTop..specBottom && specBottom > specTop) return Region.Spec
        if (y in waveTop..waveBottom) return Region.Wave
        if (y in pitchTop..pitchBottom && pitchBottom > pitchTop) return Region.Spec
        if (y in powerTop..powerBottom && powerBottom > powerTop) return Region.Spec
        return null
    }

    /** Top of tier [k] (reference tiers counted on after the tiers): hidden tiers before it take no room. */
    fun tierTop(k: Int) = tiersTop + lane(k) * tierH

    /** The lane of tier [k]. */
    fun lane(k: Int): Int = if (hiddenTiers.isEmpty()) k else k - hiddenTiers.count { it < k }

    /** The tier drawn in [lane] (the inverse of [lane]). */
    fun tierInLane(lane: Int): Int {
        var k = lane
        for (h in hiddenTiers) if (h <= k) k++
        return k
    }

    fun isHidden(k: Int) = hiddenTiers.isNotEmpty() && k in hiddenTiers
}

/** Lane ids in their default order from the old switches (labels on top, spectrogram first). */
fun defaultLaneOrder(l: LayoutSettings): List<String> {
    val audio = if (l.spectrogramFirst) listOf("spec", "wave", "pitch", "power") else listOf("wave", "spec", "pitch", "power")
    return if (l.tiersOnTop) listOf("labels") + audio else audio + "labels"
}

/** The user's lane order, completed with lanes it lacks. */
fun laneOrder(l: LayoutSettings): List<String> {
    val all = defaultLaneOrder(l)
    val saved = l.laneOrder.filter { it in all }.distinct()
    return if (saved.isEmpty()) all else saved + all.filter { it !in saved }
}

/** Shares of the audio area for the shown audio lanes (summing to 1). */
fun laneShares(l: LayoutSettings, shown: List<String>): Map<String, Float> {
    val ps = if ("pitch" in shown) l.pitchShare.coerceIn(0.1f, 0.6f) else 0f
    val pw = if ("power" in shown) l.powerShare.coerceIn(0.08f, 0.5f) else 0f
    val main = (1f - ps - pw).coerceAtLeast(0.1f)
    val both = "wave" in shown && "spec" in shown
    fun default(id: String) = when (id) {
        "wave" -> if (both) main * l.waveShare.coerceIn(0.1f, 0.9f) else main
        "spec" -> if (both) main * (1 - l.waveShare.coerceIn(0.1f, 0.9f)) else main
        "pitch" -> ps
        else -> pw
    }
    val raw = shown.associateWith { (l.laneWeights[it] ?: default(it)).coerceAtLeast(0.03f) }
    val sum = raw.values.sum().coerceAtLeast(1e-6f)
    return raw.mapValues { it.value / sum }
}

internal fun geom(size: IntSize, density: Float, layout: LayoutSettings, tiers: Int, hidden: List<Int> = emptyList()): Geom {
    val w = size.width.toFloat()
    val h = size.height.toFloat()
    val ruler = 22f * density
    val tierH = max(layout.tierHeight.coerceIn(14f, 96f), layout.labelFontSize.coerceIn(8f, 48f) * 1.3f + 2f) * density * (if (Platform.isMobile) 1.15f else 1f)
    val minAudio = 48f * density
    val overlay = layout.overlay
    var tiersH = tierH * tiers
    val audioH = if (overlay) h - ruler else max(minAudio, h - ruler - tiersH)
    if (!overlay) tiersH = h - ruler - audioH else tiersH = min(tiersH, (h - ruler) * 0.6f)
    val tierHeight = if (tiers > 0) min(tierH, tiersH / tiers) else tierH
    val showW = layout.showWaveform
    val showS = layout.showSpectrogram
    val pitchOwn = layout.showPitch && !layout.pitchOverSpectrogram
    val common = { g: Geom -> g }
    if (overlay) {
        // one picture: the waveform over the spectrogram, labels over both; pitch and loudness lanes below it
        val audioTop = ruler
        val tiersTop = if (layout.tiersOnTop) ruler else h - tiersH
        val order = laneOrder(layout).filter { it == "pitch" && pitchOwn || it == "power" && layout.showPower }
        val shares = laneShares(layout, listOf("main") .let { listOf("wave", "spec").filter { id -> id == "wave" && showW || id == "spec" && showS }.ifEmpty { listOf("spec") } } + order)
        val mainShare = shares.filterKeys { it == "wave" || it == "spec" }.values.sum()
        val mainH = audioH * mainShare
        var y = audioTop + mainH
        val lanes = mutableMapOf<String, Pair<Float, Float>>()
        val splits = mutableListOf<Triple<Float, String, String>>()
        var prev = "main"
        for (id in order) {
            val hh = audioH * (shares[id] ?: 0f)
            splits += Triple(y, prev, id)
            lanes[id] = y to y + hh
            y += hh
            prev = id
        }
        // the top of the labels laid over the picture can be dragged too
        if (tiers > 0) splits += if (layout.tiersOnTop) Triple(tiersTop + tiersH, "labels", "main") else Triple(tiersTop, "main", "labels")
        val (pt, pb) = lanes["pitch"] ?: (0f to 0f)
        val (wt, wb) = lanes["power"] ?: (0f to 0f)
        return Geom(w, h, ruler, audioTop, if (showW) audioTop + mainH else audioTop, audioTop, if (showS) audioTop + mainH else audioTop,
            tiersTop, tierHeight, tiers, pt, pb, wt, wb, true, layout.tiersOnTop, layout.overlayDim.coerceIn(0f, 0.8f),
            layout.overlayWaveFillAlpha.coerceIn(0.05f, 1f), layout.namesOnAudio, layout.namesX.coerceIn(0f, 1f), layout.namesY.coerceIn(0f, 1f),
            splits, lanes + ("main" to (audioTop to audioTop + mainH)), audioH, layout.locked, hidden)
    }
    // stacked lanes in the user's order
    val visible = laneOrder(layout).filter { id ->
        when (id) {
            "wave" -> showW
            "spec" -> showS
            "pitch" -> pitchOwn
            "power" -> layout.showPower
            else -> tiers > 0
        }
    }.toMutableList()
    if (visible.none { it != "labels" }) visible.add(if (layout.tiersOnTop) visible.size else 0, "spec")
    val audioIds = visible.filter { it != "labels" }
    val shares = laneShares(layout, audioIds)
    var y = ruler
    val lanes = mutableMapOf<String, Pair<Float, Float>>()
    val splits = mutableListOf<Triple<Float, String, String>>()
    for ((k, id) in visible.withIndex()) {
        val hh = if (id == "labels") tiersH else audioH * (shares[id] ?: 0f)
        if (k > 0) splits += Triple(y, visible[k - 1], id)
        lanes[id] = y to y + hh
        y += hh
    }
    fun top(id: String) = lanes[id]?.first ?: 0f
    fun bottom(id: String) = lanes[id]?.second ?: 0f
    val tiersTop = lanes["labels"]?.first ?: (ruler + audioH)
    return Geom(w, h, ruler, top("wave"), bottom("wave"), top("spec"), bottom("spec"), tiersTop, tierHeight, tiers,
        top("pitch"), bottom("pitch"), top("power"), bottom("power"), false, layout.tiersOnTop, layout.overlayDim.coerceIn(0f, 0.8f),
        layout.overlayWaveFillAlpha.coerceIn(0.05f, 1f), layout.namesOnAudio, layout.namesX.coerceIn(0f, 1f), layout.namesY.coerceIn(0f, 1f),
        splits, lanes, audioH, layout.locked, hidden)
}

/** Colour lookup for spectrogram values 0..255 with brightness and contrast applied. */
internal fun lut(colors: List<Color>, brightness: Float, contrast: Float): IntArray {
    val argb = colors.map { it.toArgb() }
    return IntArray(256) { v ->
        var x = ((v / 255f - 0.5f) * contrast + 0.5f + brightness).coerceIn(0f, 1f)
        val pos = x * (argb.size - 1)
        val i = floor(pos).toInt().coerceIn(0, argb.size - 2)
        val t = pos - i
        val a = argb[i]
        val b = argb[i + 1]
        fun ch(shift: Int) = (((a shr shift) and 0xFF) * (1 - t) + ((b shr shift) and 0xFF) * t).toInt()
        x = 0f
        (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}

/**
 * Draws [spec] from [viewStart] at [pps], one column per pixel, using the first [ready] frames. Gives up (null) as
 * soon as [cancelled] says so: it runs in the background and the view may have moved on.
 */
internal fun renderSpectrogram(
    spec: Spectrogram, viewStart: Double, pps: Double, widthPx: Int, maxFreq: Float, lut: IntArray,
    ready: Int = spec.ready, cancelled: () -> Boolean = { false },
): ImageBitmap? {
    if (widthPx <= 0) return null
    TimelineStats.onSpecRender?.invoke(widthPx)
    val melTop = Spectrogram.hzToMel(min(maxFreq.toDouble(), spec.maxFreq)) / Spectrogram.hzToMel(spec.maxFreq)
    val bands = max(8, (spec.bands * melTop).toInt())
    val h = bands
    val pixels = IntArray(widthPx * h)
    val framesPerSec = spec.sampleRate.toDouble() / spec.hop
    val bg = lut[0]
    for (x in 0 until widthPx) {
        if (x and 63 == 0 && cancelled()) return null
        val t0 = viewStart + x / pps
        val t1 = viewStart + (x + 1) / pps
        var f0 = floor(t0 * framesPerSec).toInt()
        var f1 = floor(t1 * framesPerSec).toInt()
        if (f1 <= f0) f1 = f0 + 1
        if (f0 < 0 || f0 >= ready) {
            for (y in 0 until h) pixels[y * widthPx + x] = bg
            continue
        }
        f1 = min(f1, ready)
        if (f1 - f0 > 8) {
            // many frames per pixel: sample a few
            val step = (f1 - f0) / 8
            for (b in 0 until bands) {
                var m = 0
                var f = f0
                while (f < f1) {
                    val v = spec.value(f, b)
                    if (v > m) m = v
                    f += step
                }
                pixels[(h - 1 - b) * widthPx + x] = lut[m]
            }
        } else if (f1 - f0 == 1 && pps > framesPerSec) {
            // zoomed in past one column per pixel: blend the two nearest columns instead of repeating one
            val pos = ((t0 + t1) / 2) * framesPerSec - 0.5
            val a = floor(pos).toInt().coerceIn(0, ready - 1)
            val b1 = min(a + 1, ready - 1)
            val k = (pos - a).toFloat().coerceIn(0f, 1f)
            for (b in 0 until bands) {
                val v = (spec.value(a, b) * (1 - k) + spec.value(b1, b) * k).toInt().coerceIn(0, 255)
                pixels[(h - 1 - b) * widthPx + x] = lut[v]
            }
        } else {
            for (b in 0 until bands) {
                var m = 0
                for (f in f0 until f1) {
                    val v = spec.value(f, b)
                    if (v > m) m = v
                }
                pixels[(h - 1 - b) * widthPx + x] = lut[m]
            }
        }
        f0 = 0
    }
    return imageFromArgb(widthPx, h, pixels)
}

/** A spectrogram picture from [start] at [pps] (one column per pixel) and what it was made from. */
internal class SpecTile(
    val image: ImageBitmap, val start: Double, val pps: Double, val viewWidth: Int,
    val spec: Spectrogram, val ready: Int, val maxFreq: Float, val lut: IntArray,
) {
    val end: Double get() = start + image.width / pps

    fun sameLook(maxFreq: Float, lut: IntArray) = this.maxFreq == maxFreq && this.lut === lut

    /** Whether frames computed after this picture was made ([progress] of them are known now) fall inside it. */
    fun fresh(progress: Int): Boolean {
        val fps = spec.sampleRate.toDouble() / spec.hop
        val first = floor(start * fps).toInt()
        val last = ceil(end * fps).toInt()
        return min(progress, last) <= max(ready, first)
    }

    /** The share of [from]..[to] this picture covers. */
    fun coverage(from: Double, to: Double): Double =
        if (to <= from) 0.0 else ((min(to, end) - max(from, start)) / (to - from)).coerceIn(0.0, 1.0)
}

/**
 * Spectrogram pictures for the timeline, made in the background (UX spec A4): no frame waits for one.
 *
 * The picture is wider than the view (half a view each side) and is only shifted while the view scrolls; a new one
 * is asked for before the view reaches its edge. While the scale changes the pictures are made at the power of two
 * below it (at most two views wide, as before), so a few of them serve a whole zoom; until the right one is there the
 * nearest picture is drawn stretched. Once the scale rests a picture at the exact scale replaces it, the same pixels
 * the timeline drew before. One picture is made at a time, so a fast zoom doesn't pile up work.
 */
internal class SpecTiles(private val scope: CoroutineScope) {
    /** Changed when a picture is ready or the scale has come to rest; read while drawing, so only drawing is redone. */
    val version = mutableIntStateOf(0)
    private val tiles = ArrayList<SpecTile>()
    private var job: Job? = null
    /** What the running job makes. */
    private var making: Plan? = null
    private var settle: Job? = null
    private var lastPps = 0.0
    private var zoomedAt: TimeSource.Monotonic.ValueTimeMark? = null
    /** When a picture was last made again for frames computed since (the spectrogram is still being built). */
    private var grownAt: TimeSource.Monotonic.ValueTimeMark? = null
    private var growWake: Job? = null
    /** The recording the pictures are of. */
    private var file: String? = null

    private class Plan(val spec: Spectrogram, val start: Double, val end: Double, val pps: Double, val w: Int, val maxFreq: Float, val lut: IntArray)

    fun clear() {
        job?.cancel(); job = null; making = null
        settle?.cancel(); settle = null
        growWake?.cancel(); growWake = null
        tiles.clear()
    }

    /** The picture to draw for this view; asks for a better one in the background when it isn't the right one. */
    fun pick(file: String?, spec: Spectrogram, progress: Int, vs: Double, pps: Double, w: Int, maxFreq: Float, lut: IntArray): SpecTile? {
        // a picture of another file is never shown; one of the same recording before its sound was changed stays
        // until the new spectrogram has a picture, so an edit of the sound doesn't blink
        if (file != this.file) { this.file = file; tiles.removeAll { it.spec !== spec } }
        if (tiles.any { it.spec === spec }) tiles.removeAll { it.spec !== spec }
        if (pps != lastPps) {
            // the first picture of a view is made at its scale right away
            if (lastPps != 0.0) zoomedAt = TimeSource.Monotonic.markNow()
            lastPps = pps
            // a frame once the scale rests, so the exact picture is asked for even if nothing else is drawn then
            settle?.cancel()
            settle = scope.launch { delay(SETTLE_MS); version.intValue++ }
        }
        val zooming = zoomedAt.let { it != null && it.elapsedNow().inWholeMilliseconds < SETTLE_MS }
        val target = if (zooming) 2.0.pow(floor(log2(pps))) else pps
        val viewEnd = vs + w / pps
        // the next picture is asked for while a quarter of a view is still left on this one
        val keep = w / 4 / pps
        fun suits(tPps: Double, tw: Int, tMaxFreq: Float, tLut: IntArray, start: Double, end: Double) =
            tPps == target && tMaxFreq == maxFreq && tLut === lut && (zooming || tw == w) && start <= vs - keep && end >= viewEnd + keep
        val suiting = tiles.filter { it.spec === spec && suits(it.pps, it.viewWidth, it.maxFreq, it.lut, it.start, it.end) }
        var have = suiting.any { it.fresh(progress) }
        val growing = !have && suiting.isNotEmpty()
        if (growing) {
            // new frames of a spectrogram being built: the picture is made again twice a second at most
            val wait = GROW_MS - (grownAt?.elapsedNow()?.inWholeMilliseconds ?: GROW_MS)
            if (wait > 0) {
                have = true
                if (growWake?.isActive != true) growWake = scope.launch { delay(wait); version.intValue++ }
            }
        }
        val plan = making
        val coming = plan != null && plan.spec === spec && suits(plan.pps, plan.w, plan.maxFreq, plan.lut, plan.start, plan.end)
        if (plan != null && !coming) {
            // a picture that will still show most of the view is finished; the next one is asked for when it's there
            val useful = plan.spec === spec && plan.maxFreq == maxFreq && plan.lut === lut &&
                (min(plan.end, viewEnd) - max(plan.start, vs)) >= (viewEnd - vs) / 2
            if (!useful) { job?.cancel(); job = null; making = null }
        }
        if (!have && making == null) {
            if (growing) grownAt = TimeSource.Monotonic.markNow()
            val margin = w / 2
            val start = vs - margin / pps
            val cols = ceil((w + 2 * margin) * target / pps).toInt()
            val ready = spec.ready
            val p = Plan(spec, start, start + cols / target, target, w, maxFreq, lut)
            making = p
            job = scope.launch {
                val img = withContext(Dispatchers.Default) {
                    renderSpectrogram(spec, start, target, cols, maxFreq, lut, ready) { !isActive }
                }
                if (making === p) { making = null; job = null }
                if (img != null) {
                    val tile = SpecTile(img, start, target, w, spec, ready, maxFreq, lut)
                    tiles.removeAll { it.spec !== spec }
                    // the new picture replaces older ones it covers; first in the list, it wins ties
                    tiles.removeAll { it.pps == target && it.sameLook(maxFreq, lut) && it.start >= tile.start && it.end <= tile.end }
                    tiles.add(0, tile)
                    // a few pictures are kept, those that suit the view best (a zoom often goes back)
                    while (tiles.size > MAX_TILES) tiles.remove(tiles.maxBy { score(it, lastVs, lastPps, lastW, maxFreq, lut) })
                }
                // drawn again: with the new picture, or to ask for the one that is needed now
                version.intValue++
            }
        }
        lastVs = vs
        lastW = w
        return tiles.minByOrNull { score(it, vs, pps, w, maxFreq, lut) }
    }

    private var lastVs = 0.0
    private var lastW = 0

    /** Lower is better: covers the view, has the right colours, is near the scale. */
    private fun score(t: SpecTile, vs: Double, pps: Double, w: Int, maxFreq: Float, lut: IntArray): Double =
        (1 - t.coverage(vs, vs + w / pps)) * 20 + (if (t.sameLook(maxFreq, lut)) 0 else 10) + abs(ln(t.pps / pps))

    private companion object {
        const val SETTLE_MS = 150L
        const val GROW_MS = 500L
        /** Each about two views wide by the number of bands: a few MB at 1920 px. */
        const val MAX_TILES = 3
    }
}

/** What the timeline did, counted for tests that measure its work per frame. */
internal object TimelineStats {
    var compositions = 0
    var frames = 0
    var drawNanos = 0L
    var textMeasures = 0
    /** Texts laid out again although the same text in the same style was laid out before; counted while [track] is on. */
    var textLayouts = 0
    /** Texts laid out for the first time (a label scrolled into view, a new ruler time). */
    var newTexts = 0
    var track = false
    /** Frames that drew the numbers of a dragged boundary, and the last text drawn ("line 1 | line 2"). */
    var readouts = 0
    var lastReadout: String? = null
    private val paragraphs = HashSet<Any>()
    private val texts = HashSet<Pair<String, TextStyle>>()
    fun reset() { compositions = 0; frames = 0; drawNanos = 0; textMeasures = 0; textLayouts = 0; newTexts = 0; readouts = 0; lastReadout = null }
    fun counted(r: androidx.compose.ui.text.TextLayoutResult): androidx.compose.ui.text.TextLayoutResult {
        textMeasures++
        // a hit in the measurer's own cache gives back the same paragraph: only new paragraphs are real layouts
        if (track && paragraphs.add(r.multiParagraph)) {
            if (texts.add(r.layoutInput.text.text to r.layoutInput.style)) newTexts++ else textLayouts++
        }
        return r
    }
    /** Called with the width of every spectrogram picture made (tests check which thread makes them). */
    var onSpecRender: ((Int) -> Unit)? = null
}

internal fun niceStep(minSeconds: Double): Double {
    val steps = doubleArrayOf(0.001, 0.002, 0.005, 0.01, 0.02, 0.05, 0.1, 0.2, 0.5, 1.0, 2.0, 5.0, 10.0, 15.0, 30.0, 60.0, 120.0, 300.0)
    return steps.firstOrNull { it >= minSeconds } ?: 600.0
}

@Composable
fun Timeline(ed: EditorState, layout: LayoutSettings, view: ViewSettings, onLayout: (LayoutSettings) -> Unit, modifier: Modifier = Modifier) {
    TimelineStats.compositions++
    val c = T.c
    val density = LocalDensity.current.density
    val measurer = rememberTextMeasurer(cacheSize = 256)
    // label texts, waveform and the like kept between frames (UX spec A5)
    val cache = remember(measurer) { TimelineCache(measurer) }
    // the body reads only the number of lanes: a dragged boundary or a moved view redraws the canvas alone (A3)
    val tierCountState = remember(ed) { derivedStateOf { ed.laneTiers() } }
    val tierCount = tierCountState.value
    val palette = Themes.palettes[view.palette] ?: c.spectrogram
    val colorLut = remember(palette, view.brightness, view.contrast) { lut(palette, view.brightness, view.contrast) }
    var hoverIcon by remember { mutableStateOf(PointerIcon.Default) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val layoutState = rememberUpdatedState(layout)
    val onLayoutState = rememberUpdatedState(onLayout)
    val lastTap = remember { mutableStateOf(Triple(0L, Offset.Zero, 0)) }
    val lastWheelStep = remember { mutableStateOf(0L) }

    // the numbers next to a dragged boundary (UX spec B6): only the overlay's drawing reads them, so a drag still
    // recomposes nothing; they fade out [READOUT_MS] after the release
    val readout = remember { mutableStateOf<DragReadout?>(null) }
    val readoutAlpha = remember { androidx.compose.animation.core.Animatable(1f) }
    val readoutScope = rememberCoroutineScope()
    val readoutFadeMs = rememberUpdatedState(Motion.ms(200))
    val readoutJob = remember { arrayOfNulls<Job>(1) }
    // the menu of a problem opened by a right click on its mark, and where
    val problemMenu = remember { mutableStateOf<Pair<Problem, Offset>?>(null) }
    fun showReadout(r: DragReadout) {
        readoutJob[0]?.cancel()
        readout.value = r
        readoutJob[0] = readoutScope.launch { readoutAlpha.snapTo(1f) }
    }
    fun hideReadout() {
        readoutJob[0]?.cancel()
        val fade = readoutFadeMs.value
        readoutJob[0] = readoutScope.launch {
            delay((READOUT_MS - fade).toLong())
            if (fade > 0) readoutAlpha.animateTo(0f, androidx.compose.animation.core.tween(fade))
            readout.value = null
        }
    }

    // spectrogram pictures, made in the background and picked while drawing
    val spec = ed.spectrogram
    val specScope = rememberCoroutineScope()
    val specTiles = remember(ed) { SpecTiles(specScope) }
    DisposableEffect(specTiles) { onDispose { specTiles.clear() } }

    // a new file fades in instead of popping, and its spectrogram fades in once it is there (Settings → Interface →
    // Animations; at once when they are off)
    val motionOn = Motion.on()
    val fadeMs = Motion.ms(180)
    val fileAppear = remember(ed.item?.id) { androidx.compose.animation.core.Animatable(if (motionOn) 0.35f else 1f) }
    androidx.compose.runtime.LaunchedEffect(ed.item?.id) { fileAppear.animateTo(1f, androidx.compose.animation.core.tween(fadeMs)) }
    val specAppear = remember(spec != null, ed.item?.id) { androidx.compose.animation.core.Animatable(if (motionOn && spec == null) 0f else 1f) }
    val specMs = Motion.ms(260)
    androidx.compose.runtime.LaunchedEffect(spec != null, ed.item?.id) { if (spec != null) specAppear.animateTo(1f, androidx.compose.animation.core.tween(specMs)) }

    Box(modifier.background(c.laneBg).graphicsLayer { alpha = fileAppear.value }) {
        val tierStyle = TextStyle(fontSize = (layout.labelFontSize.coerceIn(8f, 48f) + if (Platform.isMobile) 2f else 0f).sp, color = c.tierText, fontFamily = T.font)
        val smallStyle = TextStyle(fontSize = 10.sp, color = c.muted, fontFamily = T.font)
        // figures of equal width, so the numbers don't shake while they change
        val readoutStyle = TextStyle(fontSize = 11.sp, color = c.text, fontFamily = T.font, fontFeatureSettings = "tnum")

        Canvas(
            Modifier.fillMaxSize()
                .clipToBounds()
                .pointerHoverIcon(hoverIcon)
                .pointerInput(ed) {
                    // hover, wheel
                    awaitPointerEventScope {
                        while (true) {
                            val e = awaitPointerEvent()
                            val ch = e.changes.firstOrNull() ?: continue
                            when (e.type) {
                                PointerEventType.Move, PointerEventType.Enter -> if (ch.type == PointerType.Mouse && !ch.pressed) {
                                    val g = geom(this.size, density, layoutState.value, ed.laneTiers(), ed.hiddenTierIndices)
                                    val t = ed.viewStart + ch.position.x / ed.pixelsPerSecond
                                    ed.cursor = t
                                    val r = g.region(ch.position.y, 8 * density)
                                    val near = hitBound(ed, g, r, ch.position.x, grabReach(ed, g, ch.position.y, false, density))
                                    val hb = if (ed.app.settings.hoverBoundary && ed.mode == Mode.Labels) near else null
                                    if (hb != ed.hoverBound) ed.hoverBound = hb
                                    // the brush of sound editing shows its circle over the spectrogram
                                    val onSpec = ed.soundMode && ed.brush && g.specBottom > g.specTop && ch.position.y in g.specTop..g.specBottom
                                    ed.brushAt = if (onSpec) ch.position.x to ch.position.y else null
                                    hoverIcon = when {
                                        onSpec -> PointerIcon.Crosshair
                                        r is Region.LaneSplit -> PointerIcon.Hand
                                        near != null -> resizeHorizontalIcon
                                        hitOto(ed, g, r, ch.position.x, grabMouse(ed) * density) != null -> resizeHorizontalIcon
                                        // the selected part can be dragged with its boundaries
                                        (r == Region.Wave || r == Region.Spec) && ed.mode == Mode.Labels &&
                                            ed.range?.let { (a, b) -> t > a && t < b } == true -> PointerIcon.Hand
                                        else -> PointerIcon.Default
                                    }
                                }
                                PointerEventType.Exit -> if (ch.type == PointerType.Mouse) { ed.cursor = null; ed.hoverBound = null; ed.brushAt = null }
                                PointerEventType.Scroll -> {
                                    val d = e.wheelSteps(ch.scrollDelta)
                                    val mods = e.keyboardModifiers
                                    val mouse = ed.app.settings.mouse
                                    val wheelY = if (mouse.invertWheel) -d.y else d.y
                                    val gw = geom(this.size, density, layoutState.value, ed.laneTiers(), ed.hiddenTierIndices)
                                    if (mods.isAltPressed && gw.waveBottom > gw.waveTop && ch.position.y in gw.waveTop..gw.waveBottom) {
                                        // the waveform: Alt+wheel zooms it vertically
                                        val l = layoutState.value
                                        val f = if (mlabeler.app.AppInfo.WEB) 1.25f.pow(-d.y) else if (d.y < 0) 1.25f else 0.8f
                                        onLayoutState.value(l.copy(waveGain = (l.waveGain * f).coerceIn(1f, 64f).let { v -> if (abs(v - 1f) < 0.05f) 1f else v }))
                                    } else if (mods.isAltPressed && gw.pitchBottom > gw.pitchTop && ch.position.y in gw.pitchTop..gw.pitchBottom) {
                                        // the piano roll: Alt+wheel moves it up and down, Ctrl+Alt+wheel zooms it
                                        ed.scrollPitch(if (mods.isCtrlPressed) d.y.toDouble() else -d.y.toDouble() * 2, zoom = mods.isCtrlPressed)
                                    } else if (mods.isCtrlPressed || mods.isMetaPressed) {
                                        val anchor = ed.viewStart + ch.position.x / ed.pixelsPerSecond
                                        ed.zoom(1.15.pow(-d.y.toDouble()), anchor)
                                    } else if (mouse.wheel == "phonemes" && !mods.isShiftPressed && ed.mode == Mode.Labels && abs(d.y) >= abs(d.x)) {
                                        // the wheel walks through the phonemes (Shift+wheel still scrolls)
                                        val now = ch.uptimeMillis
                                        if (now - lastWheelStep.value > 60 && d.y != 0f) {
                                            lastWheelStep.value = now
                                            ed.stepInterval(if (wheelY > 0) 1 else -1)
                                        }
                                    } else {
                                        val dx = if (abs(d.x) > abs(d.y)) d.x else wheelY
                                        ed.scrollBy(dx * 60.0 * density)
                                    }
                                    ch.consume()
                                }
                            }
                        }
                    }
                }
                .pointerInput(ed) {
                    awaitEachGesture {
                        val down = awaitAnyButtonDown()
                        // a click anywhere on the picture finishes typing a label (focus leaves the field)
                        ed.requestFocus()
                        val first = currentEvent
                        val touch = down.type == PointerType.Touch || down.type == PointerType.Stylus
                        val g = geom(size, density, layoutState.value, ed.laneTiers(), ed.hiddenTierIndices)
                        val grab = grabReach(ed, g, down.position.y, touch, density)
                        val region = g.region(down.position.y, (if (touch) 16f else 8f) * density)
                        val mods = first.keyboardModifiers
                        fun timeAt(x: Float) = ed.viewStart + x / ed.pixelsPerSecond
                        // a second finger turns any touch into a pinch: it zooms and pans until the fingers are up,
                        // whatever the first finger touched (a boundary, the brush…)
                        suspend fun AwaitPointerEventScope.pinch(start: PointerEvent) {
                            var ev = start
                            while (true) {
                                val pressed = ev.changes.filter { it.pressed }
                                if (pressed.isEmpty()) break
                                if (pressed.size >= 2) {
                                    val zoom = ev.calculateZoom()
                                    val centroid = ev.calculateCentroid(useCurrent = true)
                                    val prevCentroid = ev.calculateCentroid(useCurrent = false)
                                    if (zoom != 1f) ed.zoom(zoom.toDouble(), ed.viewStart + centroid.x / ed.pixelsPerSecond)
                                    ed.scrollBy((prevCentroid.x - centroid.x).toDouble())
                                }
                                ev.changes.forEach { it.consume() }
                                ev = awaitPointerEvent()
                            }
                        }
                        fun twoFingers(ev: PointerEvent) = ev.changes.count { it.pressed } >= 2
                        // If enabled in Mouse settings, wait for the drag threshold (touch slop for a finger).
                        // With the default of 0, the first pointer move moves the boundary.
                        val dragSlop = ed.app.settings.edit.dragThresholdDp.let { if (it <= 0f) 0f else if (touch) viewConfiguration.touchSlop else it * density }
                        fun pastDragSlop(p: Offset) = dragSlop <= 0f || (p - down.position).getDistance() >= dragSlop
                        val downTime = timeAt(down.position.x)

                        // lines between lanes: the two lanes share their height differently (labels: their row height)
                        if (region is Region.LaneSplit) {
                            while (true) {
                                val ev = awaitPointerEvent()
                                val chg = ev.changes.first()
                                if (!chg.pressed) break
                                val dy = chg.positionChange().y
                                chg.consume()
                                val l = layoutState.value
                                val (a, b) = region.above to region.below
                                if (a == "labels" || b == "labels") {
                                    if (g.tierCount > 0) {
                                        // the labels grow when the line moves away from them
                                        val grow = if (b == "labels") -dy else dy
                                        onLayoutState.value(l.copy(tierHeight = (l.tierHeight + grow / density / g.tierCount).coerceIn(14f, 96f)))
                                    }
                                } else {
                                    val shown = g.lanes.keys.filter { it != "labels" && it != "main" }
                                    val shares = laneShares(l, shown).toMutableMap()
                                    // in the overlaid picture "main" is the waveform and spectrogram together
                                    fun idsOf(x: String) = if (x == "main") listOf("wave", "spec").filter { it in shares } else listOf(x)
                                    val up = idsOf(a)
                                    val down = idsOf(b)
                                    val d = dy / g.audioArea.coerceAtLeast(1f)
                                    val upSum = up.sumOf { (shares[it] ?: 0f).toDouble() }.toFloat()
                                    val downSum = down.sumOf { (shares[it] ?: 0f).toDouble() }.toFloat()
                                    if (upSum + d >= 0.05f && downSum - d >= 0.05f) {
                                        for (id in up) shares[id] = (shares[id] ?: 0f) * (upSum + d) / upSum
                                        for (id in down) shares[id] = (shares[id] ?: 0f) * (downSum - d) / downSum
                                        onLayoutState.value(l.copy(laneWeights = l.laneWeights + shares))
                                    }
                                }
                            }
                            return@awaitEachGesture
                        }

                        // the loudness lane with the pencil: the drawn line is the new loudness, right button erases
                        if (ed.dynPencil && ed.power != null && ed.mode == Mode.Labels && g.powerBottom > g.powerTop &&
                            down.position.y in g.powerTop..g.powerBottom && !first.buttons.isTertiaryPressed) {
                            val top = g.powerTop
                            val bottom = g.powerBottom
                            fun dbAt(yy: Float) = (bottom - yy.coerceIn(top, bottom)) / (bottom - top) * 60f - 60f
                            val erase = first.buttons.isSecondaryPressed
                            ed.beginGainStroke()
                            var lt = downTime
                            var ld = dbAt(down.position.y)
                            ed.drawGain(lt, if (erase) null else ld, lt, if (erase) null else ld)
                            while (true) {
                                val ev = awaitPointerEvent()
                                val chg = ev.changes.firstOrNull { it.id == down.id } ?: break
                                if (!chg.pressed) break
                                if (chg.positionChange() != Offset.Zero) {
                                    val t = timeAt(chg.position.x)
                                    val d = dbAt(chg.position.y)
                                    ed.drawGain(lt, if (erase) null else ld, t, if (erase) null else d)
                                    lt = t
                                    ld = d
                                    ed.cursor = t
                                    chg.consume()
                                }
                            }
                            ed.endGainStroke()
                            return@awaitEachGesture
                        }

                        // sound editing with the brush: paints a part of the spectrogram. Every stroke adds to the
                        // selection (Ctrl+Z takes strokes back one by one, Esc clears it), Alt or the right button erases
                        if (ed.soundMode && ed.brush && ed.mode == Mode.Labels && g.specBottom > g.specTop &&
                            down.position.y in g.specTop..g.specBottom && !first.buttons.isTertiaryPressed) {
                            val erase = first.buttons.isSecondaryPressed || mods.isAltPressed
                            ed.beginBrushStroke()
                            val cs = ed.app.settings.clean
                            val r = cs.brushSize * density
                            val h = g.specBottom - g.specTop
                            val melTop = brushMelTop(ed)
                            fun dab(p: Offset) {
                                val mel = ((g.specBottom - p.y) / h).coerceIn(0f, 1f) * melTop
                                ed.spectralMask.add(mlabeler.core.dsp.SpectralMask.Dab(timeAt(p.x), mel, r / ed.pixelsPerSecond, r / h * melTop, cs.brushSoftness, erase))
                            }
                            dab(down.position)
                            ed.maskVersion++
                            var last = down.position
                            while (true) {
                                val ev = awaitPointerEvent()
                                if (twoFingers(ev)) { pinch(ev); return@awaitEachGesture }
                                val chg = ev.changes.firstOrNull { it.id == down.id } ?: break
                                if (!chg.pressed) break
                                val p = chg.position
                                val dist = hypot(p.x - last.x, p.y - last.y)
                                val spacing = (r / 4).coerceAtLeast(1f)
                                if (dist >= spacing) {
                                    val steps = (dist / spacing).toInt()
                                    for (s in 1..steps) dab(last + (p - last) * (s.toFloat() / steps))
                                    last = p
                                    ed.maskVersion++
                                }
                                ed.brushAt = p.x to p.y
                                chg.consume()
                            }
                            return@awaitEachGesture
                        }

                        // the piano roll (pitch in its own lane): notes move up and down, the pencil draws f0
                        val pitchLane = g.pitchBottom > g.pitchTop && down.position.y in g.pitchTop..g.pitchBottom &&
                            ed.pitch != null && ed.mode == Mode.Labels && !first.buttons.isTertiaryPressed
                        if (pitchLane) {
                            val top = g.pitchTop
                            val bottom = g.pitchBottom
                            val rowH = ((bottom - top) / (ed.pitchHi - ed.pitchLo)).toFloat()
                            fun midiAt(yy: Float) = ed.pitchLo + (bottom - yy) / (bottom - top) * (ed.pitchHi - ed.pitchLo)
                            fun yOf(m: Double) = (bottom - (m - ed.pitchLo) / (ed.pitchHi - ed.pitchLo) * (bottom - top)).toFloat()
                            if (down.position.x < PIANO_KEYS * density) {
                                // a click on the keys fits the range to the singing
                                ed.fitPitchRange()
                                return@awaitEachGesture
                            }
                            if (ed.vuvTool) {
                                // left button: unvoiced, right button: voiced again
                                val voiced = first.buttons.isSecondaryPressed
                                ed.beginF0Stroke()
                                var lt = downTime
                                ed.setVoicing(lt, lt, voiced)
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    val chg = ev.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!chg.pressed) break
                                    if (chg.positionChange() != Offset.Zero) {
                                        val t = timeAt(chg.position.x)
                                        ed.setVoicing(lt, t, voiced)
                                        lt = t
                                        ed.cursor = t
                                        chg.consume()
                                    }
                                }
                                ed.endF0Stroke()
                                return@awaitEachGesture
                            }
                            if (ed.f0Pencil) {
                                val erase = first.buttons.isSecondaryPressed
                                ed.beginF0Stroke()
                                // Shift: the drawn line keeps to the notes of the song's key
                                val key = ed.detectedKey()
                                fun snap(m: Double, shift: Boolean) = if (shift && key != null) ed.snapToKey(m, key) else m
                                var lt = downTime
                                var lm = snap(midiAt(down.position.y), mods.isShiftPressed)
                                ed.drawF0(lt, if (erase) null else lm, lt, if (erase) null else lm)
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    val chg = ev.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!chg.pressed) break
                                    if (chg.positionChange() != Offset.Zero) {
                                        val t = timeAt(chg.position.x)
                                        val m = snap(midiAt(chg.position.y.coerceIn(top, bottom)), ev.keyboardModifiers.isShiftPressed)
                                        ed.drawF0(lt, if (erase) null else lm, t, if (erase) null else m)
                                        lt = t
                                        lm = m
                                        ed.cursor = t
                                        chg.consume()
                                    }
                                }
                                ed.endF0Stroke()
                                return@awaitEachGesture
                            }
                            val noteK = ed.doc?.tiers?.indexOfFirst { it is NoteTier } ?: -1
                            val nt = ed.doc?.tiers?.getOrNull(noteK) as? NoteTier
                            val hitI = if (nt == null) -1 else nt.notes.indexOfFirst { n ->
                                n.pitch != null && downTime in n.start..n.end && abs(yOf(n.pitch!!) - down.position.y) <= max(rowH / 2, 6 * density)
                            }
                            if (nt != null && hitI >= 0) {
                                val n = nt.notes[hitI]
                                val edge = when {
                                    abs(down.position.x - ((n.start - ed.viewStart) * ed.pixelsPerSecond).toFloat()) <= grab -> true
                                    abs(down.position.x - ((n.end - ed.viewStart) * ed.pixelsPerSecond).toFloat()) <= grab -> false
                                    else -> null
                                }
                                // right click: on a border joins the two notes, inside puts the pitch back to the sung one
                                if (!touch && first.buttons.isSecondaryPressed) {
                                    when (edge) {
                                        true -> ed.mergeNotes(noteK, hitI - 1)
                                        false -> ed.mergeNotes(noteK, hitI)
                                        null -> ed.restoreNotePitch(noteK, hitI)
                                    }
                                    return@awaitEachGesture
                                }
                                // Ctrl+click inside a note cuts it there (the second part is a slur)
                                val ctrlDown = if (Platform.isMac) mods.isMetaPressed else mods.isCtrlPressed
                                if (!touch && ctrlDown && edge == null) {
                                    ed.splitNoteAt(noteK, downTime)
                                    return@awaitEachGesture
                                }
                                val key = ed.detectedKey()
                                ed.selectNote(noteK, hitI)
                                ed.beginNoteDrag()
                                val base = n.pitch!!
                                var moved = false
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    val chg = ev.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!chg.pressed) break
                                    if (chg.positionChange() != Offset.Zero) {
                                        moved = true
                                        if (edge != null) ed.noteDragTo(noteK, hitI, edge, timeAt(chg.position.x))
                                        else {
                                            val raw = base + (down.position.y - chg.position.y) / rowH
                                            // semitones; with Alt in cents; with Shift only the notes of the key
                                            val km = ev.keyboardModifiers
                                            ed.notePitchDragTo(noteK, hitI, when {
                                                km.isAltPressed -> kotlin.math.round(raw * 100) / 100
                                                km.isShiftPressed && key != null -> ed.snapToKey(raw, key)
                                                else -> kotlin.math.round(raw)
                                            })
                                        }
                                        chg.consume()
                                    }
                                }
                                ed.endNoteDrag()
                                if (!moved) ed.cursor = downTime
                                return@awaitEachGesture
                            }
                        }

                        // Right click follows Mouse settings. In oto mode it plays the entry unless set to play-span.
                        if (!touch && first.buttons.isSecondaryPressed) {
                            // on the mark of a found problem: its menu (skip it, turn its kind off)
                            hitProblem(ed, g, region, down.position.x, down.position.y, density)?.let {
                                problemMenu.value = it to down.position
                                return@awaitEachGesture
                            }
                            val act = mouseFor(ed, region, Gesture.Right)
                            if (ed.mode == Mode.Oto) { if (act == MouseActions.PLAY_SPAN) ed.playSpanAt(downTime) else ed.playOtoEntry() }
                            else mouseAction(ed, region, downTime, act)
                            return@awaitEachGesture
                        }

                        val otoMarker = hitOto(ed, g, region, down.position.x, grab)
                        if (otoMarker != null && !first.buttons.isTertiaryPressed) {
                            val e = ed.oto.current()!!
                            val offset = ed.oto.absolute(e).get(otoMarker) / 1000 - downTime
                            // a finger would hide the marker, and past a drag threshold the mouse would make it jump: then it
                            // keeps its distance to the pointer (without a threshold a mouse puts it right under the pointer)
                            val follow = if (touch || dragSlop > 0f) offset else 0.0
                            ed.oto.beginDrag()
                            var moved = false
                            while (true) {
                                val ev = awaitPointerEvent()
                                if (moved && ev.changes.none { it.id == down.id && it.pressed }) hideReadout()
                                val chg = ev.changes.firstOrNull { it.id == down.id } ?: break
                                if (!chg.pressed) ed.endPreview()
                                if (!chg.pressed) break
                                if (!moved && !pastDragSlop(chg.position)) continue
                                if (chg.positionChange() != Offset.Zero) {
                                    if (!moved) showReadout(DragReadout(null, otoMarker, down.position.y))
                                    moved = true
                                    ed.oto.dragTo(otoMarker, timeAt(chg.position.x) + follow, ev.keyboardModifiers.isShiftPressed)
                                    ed.cursor = timeAt(chg.position.x) + follow
                                    ed.previewAt(timeAt(chg.position.x) + follow)
                                    chg.consume()
                                }
                            }
                            // a press without a drag is a click: nothing was moved, so nothing is written (or marked done)
                            ed.oto.endDrag()
                            return@awaitEachGesture
                        }
                        // borders of notes in a notes lane
                        val noteHit = if (region is Region.Tier) hitNote(ed, region.index, down.position.x, grab) else null
                        if (noteHit != null && !first.buttons.isTertiaryPressed) {
                            val (k, i, isStart) = noteHit
                            ed.selectNote(k, i)
                            ed.beginNoteDrag()
                            var moved = false
                            while (true) {
                                val ev = awaitPointerEvent()
                                if (touch && twoFingers(ev)) { ed.endNoteDrag(); pinch(ev); return@awaitEachGesture }
                                val chg = ev.changes.firstOrNull { it.id == down.id } ?: break
                                if (!chg.pressed) break
                                if (chg.positionChange() != Offset.Zero) {
                                    moved = true
                                    ed.noteDragTo(k, i, isStart, timeAt(chg.position.x))
                                    ed.cursor = timeAt(chg.position.x)
                                    chg.consume()
                                }
                            }
                            if (moved) ed.endNoteDrag() else ed.endNoteDrag()
                            return@awaitEachGesture
                        }
                        val bound = if (ed.mode == Mode.Oto) null else hitBound(ed, g, region, down.position.x, grab)
                        val pan = first.buttons.isTertiaryPressed || region == Region.Ruler

                        if (bound != null && !pan) {
                            // drag a boundary
                            val tier = ed.doc?.tiers?.get(bound.tier) as? IntervalTier
                            val offset = (tier?.bounds?.get(bound.bound) ?: downTime) - downTime
                            // a finger would hide the boundary, and past a drag threshold the mouse would make it jump: then it
                            // keeps its distance to the pointer (without a threshold a mouse puts it right under the pointer)
                            val follow = if (touch || dragSlop > 0f) offset else 0.0
                            val selectedBefore = ed.selection
                            ed.beginDrag(bound)
                            var moved = false
                            while (true) {
                                val ev = awaitPointerEvent()
                                if (moved && ev.changes.none { it.id == down.id && it.pressed }) hideReadout()
                                if (twoFingers(ev)) {
                                    // the first finger of a pinch landed on a boundary: it isn't moved or selected
                                    ed.cancelDrag()
                                    ed.selection = selectedBefore
                                    readoutJob[0]?.cancel(); readout.value = null
                                    pinch(ev)
                                    return@awaitEachGesture
                                }
                                val chg = ev.changes.firstOrNull { it.id == down.id } ?: break
                                if (!chg.pressed) break
                                // a hand never holds the mouse quite still: below the threshold the press is a click
                                if (!moved && !pastDragSlop(chg.position)) continue
                                if (chg.positionChange() != Offset.Zero) {
                                    // a part selected by hand goes away as soon as a boundary is moved
                                    if (!moved) showReadout(DragReadout(bound, null, down.position.y))
                                    if (!moved) ed.range = null
                                    moved = true
                                    val m = ev.keyboardModifiers
                                    ed.dragTo(bound, timeAt(chg.position.x) + follow, m.isShiftPressed, m.isAltPressed)
                                    ed.cursor = timeAt(chg.position.x) + follow
                                    ed.previewAt(timeAt(chg.position.x) + follow)
                                    chg.consume()
                                }
                            }
                            if (moved) ed.endDrag(bound) else ed.cancelDrag(bound)
                            return@awaitEachGesture
                        }

                        // a press inside the selected part (on the audio) drags all boundaries in it together
                        val inRange = ed.range?.let { (a, b) -> downTime > a && downTime < b } == true
                        if (!touch && !pan && inRange && ed.mode == Mode.Labels && (region == Region.Wave || region == Region.Spec) &&
                            !mods.isShiftPressed && ed.beginGroupDrag()) {
                            var moved = false
                            while (true) {
                                val ev = awaitPointerEvent()
                                val chg = ev.changes.firstOrNull { it.id == down.id } ?: break
                                if (!chg.pressed) break
                                if (!moved && hypot((chg.position - down.position).x, (chg.position - down.position).y) <= viewConfiguration.touchSlop) continue
                                moved = true
                                ed.groupDragBy(timeAt(chg.position.x) - downTime)
                                ed.cursor = timeAt(chg.position.x)
                                chg.consume()
                            }
                            ed.endGroupDrag()
                            if (moved) return@awaitEachGesture
                            // a click without moving: as any click (clears the part, then does what a click is set to do)
                            ed.range = null
                            val act = mouseFor(ed, region, Gesture.Click)
                            if (act != null && act != MouseActions.SELECT && act != MouseActions.RENAME && act != MouseActions.DELETE) {
                                ed.cursor = downTime.coerceIn(0.0, ed.duration)
                                if (ed.app.settings.edit.audioClickDeselects && ed.selection !is Selection.Note) ed.selection = Selection.None
                                mouseAction(ed, region, downTime, act)
                            } else onTap(ed, region, downTime, false, false, false)
                            return@awaitEachGesture
                        }

                        // touch: tap, one-finger pan, pinch; long press in the audio area selects a range
                        // mouse: click, drag selects a range; middle button or ruler pans
                        var dragged = false
                        var selecting = !touch && !pan && (region == Region.Wave || region == Region.Spec)
                        var panning = pan
                        val slop = viewConfiguration.touchSlop
                        val pressTime = down.uptimeMillis
                        while (true) {
                            val ev = awaitPointerEvent()
                            val pressed = ev.changes.filter { it.pressed }
                            if (pressed.isEmpty()) break
                            if (pressed.size >= 2) {
                                // pinch and pan
                                dragged = true
                                selecting = false
                                val zoom = ev.calculateZoom()
                                val centroid = ev.calculateCentroid(useCurrent = true)
                                val prevCentroid = ev.calculateCentroid(useCurrent = false)
                                if (zoom != 1f) ed.zoom(zoom.toDouble(), ed.viewStart + centroid.x / ed.pixelsPerSecond)
                                ed.scrollBy((prevCentroid.x - centroid.x).toDouble())
                                ev.changes.forEach { it.consume() }
                                continue
                            }
                            val chg = pressed.first()
                            val total = chg.position - down.position
                            if (!dragged && hypot(total.x, total.y) > slop) {
                                dragged = true
                                if (touch && !panning) {
                                    val long = chg.uptimeMillis - pressTime > viewConfiguration.longPressTimeoutMillis
                                    if (long && (region == Region.Wave || region == Region.Spec)) selecting = true else panning = true
                                }
                            }
                            if (dragged) {
                                if (panning) ed.scrollBy(-chg.positionChange().x.toDouble())
                                else if (selecting) {
                                    // a selected part replaces a selected phoneme: Delete and nudging act on the part
                                    if (ed.selection !is Selection.None && ed.mode == Mode.Labels) ed.selection = Selection.None
                                    val a = downTime
                                    val b = timeAt(chg.position.x).coerceIn(0.0, ed.duration)
                                    ed.range = min(a, b) to max(a, b)
                                    ed.cursor = b
                                }
                                chg.consume()
                            }
                        }
                        if (!dragged) {
                            // a tap or click
                            val (t0, p0, n0) = lastTap.value
                            val double = down.uptimeMillis - t0 < viewConfiguration.doubleTapTimeoutMillis &&
                                (down.position - p0).getDistance() < 24 * density
                            lastTap.value = Triple(down.uptimeMillis, down.position, if (double) n0 + 1 else 1)
                            val ctrl = if (Platform.isMac) mods.isMetaPressed else mods.isCtrlPressed
                            val labels = ed.mode == Mode.Labels && (region is Region.Tier || region == Region.Wave || region == Region.Spec)
                            when {
                                !labels -> onTap(ed, region, downTime, double, touch, mods.isShiftPressed)
                                first.buttons.isTertiaryPressed -> mouseAction(ed, region, downTime, mouseFor(ed, region, Gesture.Middle))
                                ctrl -> mouseAction(ed, region, downTime, mouseFor(ed, region, Gesture.Ctrl))
                                mods.isAltPressed -> mouseAction(ed, region, downTime, mouseFor(ed, region, Gesture.Alt))
                                double -> mouseAction(ed, region, downTime, mouseFor(ed, region, Gesture.Double))
                                // a plain click set to do something else than selecting (split, play…)
                                !touch && !mods.isShiftPressed && mouseFor(ed, region, Gesture.Click).let { it != null && it != MouseActions.SELECT } -> {
                                    val action = mouseFor(ed, region, Gesture.Click)!!
                                    // a click clears what was selected before, as a selecting click does (the part always; the
                                    // phoneme too when a click on the audio deselects); renaming and removing act on the phoneme
                                    if (action != MouseActions.RENAME && action != MouseActions.DELETE) {
                                        ed.range = null
                                        if ((region == Region.Wave || region == Region.Spec) && ed.app.settings.edit.audioClickDeselects &&
                                            ed.selection !is Selection.Note) ed.selection = Selection.None
                                        if (region == Region.Wave || region == Region.Spec) ed.cursor = downTime.coerceIn(0.0, ed.duration)
                                    }
                                    mouseAction(ed, region, downTime, action)
                                }
                                else -> onTap(ed, region, downTime, double, touch, mods.isShiftPressed)
                            }
                        }
                    }
                },
        ) {
            if (size != IntSize(this.size.width.toInt(), this.size.height.toInt())) {
                size = IntSize(this.size.width.toInt(), this.size.height.toInt())
            }
            ed.setViewWidth(this.size.width)
            val started = kotlin.time.TimeSource.Monotonic.markNow()
            val g = geom(size, density, layout, tierCount, ed.hiddenTierIndices)
            // the view, the document and the pictures are read here, so changing them redraws without recomposing
            @Suppress("UNUSED_VARIABLE") val tilesReady = specTiles.version.intValue
            val w = size.width
            val specImage = if (spec == null || !layout.showSpectrogram || w <= 0) { specTiles.clear(); null }
            else specTiles.pick(ed.item?.id, spec, ed.spectrogramProgress, ed.viewStart, ed.pixelsPerSecond, w, view.maxFreq, colorLut)
            drawTimeline(ed, g, c, ed.doc, specImage, cache, tierStyle, smallStyle, specAppear.value)
            TimelineStats.frames++
            TimelineStats.drawNanos += started.elapsedNow().inWholeNanoseconds
        }
        // the cursor follows the mouse and the playhead moves while playing: a separate layer, so the picture
        // under them isn't drawn again for every mouse move (that is slow on long recordings seen whole)
        Canvas(Modifier.fillMaxSize().clipToBounds()) {
            val g = geom(size, density, layout, tierCount, ed.hiddenTierIndices)
            drawCursor(ed, g, c) { t -> ((t - ed.viewStart) * ed.pixelsPerSecond).toFloat() }
            drawSpectralMask(ed, g, c)
            readout.value?.let { drawDragReadout(ed, g, c, measurer, it, readoutAlpha.value, readoutStyle) }
        }
        problemMenu.value?.let { (p, at) ->
            Box(Modifier.offset { IntOffset(at.x.toInt(), at.y.toInt()) }.size(1.dp)) {
                MenuPopup(true, onDismiss = { problemMenu.value = null }, focusable = true) { ProblemMenu(ed, p) { problemMenu.value = null } }
            }
        }
        // the lock in the corner of the ruler fixes the sizes of lanes and side panels
        Box(Modifier.align(Alignment.TopEnd).padding(end = 2.dp)) {
            IconBtn(if (layout.locked) Icons.lock else Icons.unlock, Commands.lockLayout.title(), size = 22.dp, tint = if (layout.locked) c.accent else c.muted) {
                Commands.lockLayout.run(ed, ed.app)
            }
        }
        // piano roll controls in the corner of the pitch lane
        val gl = geom(size, LocalDensity.current.density, layout, tierCount, ed.hiddenTierIndices)
        // arranging (View → Panels → Arrange): every lane gets its name and arrows to move it up or down
        if (ed.app.arrangePanels && !layout.overlay) {
            val d = LocalDensity.current
            val order = laneOrder(layout)
            for ((id, tb) in gl.lanes) {
                if (tb.second - tb.first < 24 * d.density) continue
                Row(
                    Modifier.offset { IntOffset((8 * d.density).toInt(), tb.first.toInt() + (4 * d.density).toInt()) }
                        .clip(mlabeler.app.theme.RoundedCornerShape(c.radius)).background(c.accent.copy(alpha = 0.9f)).padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(LaneTitles.name(id), color = c.onAccent, fontSize = 12.sp)
                    fun move(step: Int) {
                        val o = order.toMutableList()
                        val i = o.indexOf(id)
                        val j = (i + step).coerceIn(0, o.size - 1)
                        o.removeAt(i); o.add(j, id)
                        ed.app.update { st -> st.copy(layout = st.layout.copy(laneOrder = o)) }
                    }
                    IconBtn(Icons.up, LaneTitles.up(), size = 24.dp, tint = c.onAccent) { move(-1) }
                    IconBtn(Icons.down, LaneTitles.down(), size = 24.dp, tint = c.onAccent) { move(1) }
                }
            }
        }
        if (layout.waveGain > 1.01f && gl.waveBottom - gl.waveTop > 30 * LocalDensity.current.density) {
            val d = LocalDensity.current
            Text("×" + (kotlin.math.round(layout.waveGain * 10) / 10).toString(), color = c.muted, fontSize = 11.sp,
                modifier = Modifier.offset { IntOffset((8 * d.density).toInt(), gl.waveTop.toInt() + (2 * d.density).toInt()) }
                    .clickable { ed.app.update { st -> st.copy(layout = st.layout.copy(waveGain = 1f)) } })
        }
        if (ed.mode == Mode.Labels && ed.pitch != null && gl.pitchBottom - gl.pitchTop > 40 * LocalDensity.current.density) {
            val d = LocalDensity.current
            Row(
                Modifier.align(Alignment.TopEnd).offset { IntOffset(-(8 * d.density).toInt(), gl.pitchTop.toInt() + (4 * d.density).toInt()) }
                    .clip(mlabeler.app.theme.RoundedCornerShape(c.radius)).background(c.panel.copy(alpha = 0.85f)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconBtn(Icons.edit, PianoTitles.pencil(), Commands.f0Pencil.keyLabel, active = ed.f0Pencil, size = 28.dp) { ed.f0Pencil = !ed.f0Pencil; ed.vuvTool = false }
                Tip(PianoTitles.vuv()) {
                    Text("V/UV", color = if (ed.vuvTool) c.onAccent else c.text, fontSize = 11.sp,
                        modifier = Modifier.clip(mlabeler.app.theme.RoundedCornerShape(c.radius)).background(if (ed.vuvTool) c.accent else Color.Transparent)
                            .clickable { ed.vuvTool = !ed.vuvTool; ed.f0Pencil = false }.padding(horizontal = 6.dp, vertical = 6.dp))
                }
                IconBtn(Icons.undo, PianoTitles.undo(), enabled = ed.canUndoF0, size = 28.dp) { ed.undoF0() }
                IconBtn(Icons.trash, PianoTitles.reset(), enabled = ed.f0Edits != null, size = 28.dp) { ed.resetF0() }
                IconBtn(Icons.fit, PianoTitles.fit(), size = 28.dp) { ed.fitPitchRange() }
                if (Commands.resynthSave.available) IconBtn(Icons.save, Commands.resynthSave.title(), size = 28.dp) { ed.app.showResynth = true }
            }
        }
        if (ed.mode == Mode.Labels && ed.power != null && gl.powerBottom - gl.powerTop > 40 * LocalDensity.current.density) {
            val d = LocalDensity.current
            Row(
                Modifier.align(Alignment.TopEnd).offset { IntOffset(-(8 * d.density).toInt(), gl.powerTop.toInt() + (4 * d.density).toInt()) }
                    .clip(mlabeler.app.theme.RoundedCornerShape(c.radius)).background(c.panel.copy(alpha = 0.85f)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconBtn(Icons.edit, PianoTitles.dynPencil(), active = ed.dynPencil, size = 28.dp) { ed.dynPencil = !ed.dynPencil }
                IconBtn(Icons.undo, PianoTitles.undo(), enabled = ed.canUndoGain, size = 28.dp) { ed.undoGain() }
                IconBtn(Icons.trash, PianoTitles.dynReset(), enabled = ed.gainEdits != null, size = 28.dp) { ed.resetGain() }
                IconBtn(Icons.play, PianoTitles.dynListen(), enabled = ed.gainEdits != null, size = 28.dp) {
                    ed.cleanup.previewDrawnLoudness(ed.range ?: (ed.viewStart to ed.viewStart + ed.visibleDuration))
                }
                IconBtn(Icons.check, PianoTitles.dynApply(), enabled = ed.gainEdits != null && !ed.cleanup.busy, size = 28.dp) { ed.cleanup.applyDrawnLoudness() }
            }
        }

        // inline text editor
        TimelineTextEditor(ed, size, density, layout, tierCount)
    }
}

/** The field for typing a label over its interval; its own scope, so the view it follows doesn't recompose the timeline. */
@Composable
private fun TimelineTextEditor(ed: EditorState, size: IntSize, density: Float, layout: LayoutSettings, tierCount: Int) {
    val editing = ed.editingText ?: return
    val et = ed.doc?.tiers?.getOrNull(editing.tier) as? IntervalTier
    if (et != null && editing.index < et.size) {
        val g = geom(size, density, layout, tierCount, ed.hiddenTierIndices)
        val x0 = ((et.startOf(editing.index) - ed.viewStart) * ed.pixelsPerSecond).toFloat()
        val x1 = ((et.endOf(editing.index) - ed.viewStart) * ed.pixelsPerSecond).toFloat()
        // a small field over the middle of the visible part of the interval
        val v0 = max(x0, 0f)
        val v1 = min(x1, size.width.toFloat())
        val w = (v1 - v0).coerceIn(64 * density, 150 * density).coerceAtMost(size.width.toFloat())
        val x = ((v0 + v1) / 2 - w / 2).coerceIn(0f, max(0f, size.width - w))
        InlineEditor(
            initial = et.texts[editing.index],
            offset = IntOffset(x.toInt(), g.tierTop(editing.tier).toInt()),
            widthPx = w.toInt(),
            heightPx = g.tierH.toInt(),
            onDraft = { ed.editingDraft = editing to it },
            onCommit = { text ->
                // only if it wasn't already committed elsewhere (playing, another file)
                if (ed.editingText == editing) {
                    ed.editingText = null
                    ed.setTypedText(editing, text)
                }
            },
            onCancel = { if (ed.editingText == editing) ed.editingText = null },
            // Enter/Esc give the keys back to the editor: Space plays the renamed phoneme
            onKeyFinish = { ed.requestFocus() },
        )
    }
}


@Composable
internal fun InlineEditor(initial: String, offset: IntOffset, widthPx: Int, heightPx: Int, onDraft: (String) -> Unit, onCommit: (String) -> Unit, onCancel: () -> Unit, onKeyFinish: () -> Unit = {}) {
    val c = T.c
    val density = LocalDensity.current
    var value by remember(initial) { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(initial, androidx.compose.ui.text.TextRange(0, initial.length))) }
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    fun finish(commit: Boolean) {
        if (done) return
        done = true
        if (commit) onCommit(value.text.trim()) else onCancel()
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    LaunchedEffect(Unit) { onDraft(initial) }
    with(density) {
        BasicTextField(
            value = value,
            onValueChange = { value = it; onDraft(it.text) },
            singleLine = true,
            textStyle = TextStyle(color = c.text, fontSize = 14.sp, fontFamily = T.font),
            cursorBrush = SolidColor(c.accent),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { finish(true); onKeyFinish() }),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Done, autoCorrectEnabled = false),
            modifier = Modifier
                .offset { offset }
                .size(widthPx.toDp(), heightPx.toDp())
                .background(c.bg)
                .border(2.dp, c.accent)
                .padding(horizontal = 6.dp, vertical = 4.dp)
                .focusRequester(focus)
                .onFocusChanged {
                    if (focused && !it.isFocused) finish(true)
                    focused = it.isFocused
                }
                .onPreviewKeyEvent {
                    when (it.key) {
                        Key.Escape -> { finish(false); onKeyFinish(); true }
                        Key.Enter, Key.NumPadEnter -> { finish(true); onKeyFinish(); true }
                        else -> false
                    }
                },
        )
    }
}

object PianoTitles {
    val pencil = mlabeler.app.i18n.L("Draw the pitch: left button draws, right button erases the drawing",
        "Рисовать высоту тона: левая кнопка рисует, правая стирает нарисованное")
    val vuv = mlabeler.app.i18n.L("Voiced or not: the left button marks a part unvoiced, the right button voiced again",
        "Звонкое или глухое: левая кнопка делает участок глухим, правая — снова звонким")
    val dynPencil = mlabeler.app.i18n.L("Draw the loudness: the line is the new loudness, the right button erases the drawing",
        "Рисовать громкость: линия — новая громкость, правая кнопка стирает нарисованное")
    val dynReset = mlabeler.app.i18n.L("Forget the drawn loudness", "Убрать нарисованную громкость")
    val dynListen = mlabeler.app.i18n.L("Listen with the drawn loudness (the selection or what is on screen)", "Прослушать с нарисованной громкостью (выделенное или видимое)")
    val dynApply = mlabeler.app.i18n.L("Write the drawn loudness into the recording (Ctrl+Z undoes it)", "Записать нарисованную громкость в звук (отмена — Ctrl+Z)")
    val undo = mlabeler.app.i18n.L("Undo the last stroke", "Отменить последний штрих")
    val reset = mlabeler.app.i18n.L("Back to the pitch of the recording", "Вернуть высоту тона записи")
    val fit = mlabeler.app.i18n.L("Fit to the singing (Alt+wheel moves, Ctrl+Alt+wheel zooms)", "Подогнать под пение (Alt+колесо — сдвиг, Ctrl+Alt+колесо — масштаб)")
}

object LaneTitles {
    private val names = mapOf(
        "wave" to mlabeler.app.i18n.L("Waveform", "Волна"),
        "spec" to mlabeler.app.i18n.L("Spectrogram", "Спектрограмма"),
        "pitch" to mlabeler.app.i18n.L("Pitch", "Высота тона"),
        "power" to mlabeler.app.i18n.L("Loudness", "Громкость"),
        "labels" to mlabeler.app.i18n.L("Labels", "Разметка"),
    )
    fun name(id: String) = names[id]?.invoke() ?: id
    val up = mlabeler.app.i18n.L("Move the lane up", "Полосу выше")
    val down = mlabeler.app.i18n.L("Move the lane down", "Полосу ниже")
}

/** The top of the spectrogram as drawn, in mel (the brush works in the picture's own scale). */
internal fun brushMelTop(ed: EditorState): Double {
    val top = ed.app.settings.view.maxFreq.toDouble()
    return Spectrogram.hzToMel(min(top, ed.spectrogram?.maxFreq ?: top))
}

/** What the brush painted, tinted over the spectrogram, and the brush itself: its hard core full, its soft edge fading. */
internal fun DrawScope.drawSpectralMask(ed: EditorState, g: Geom, c: Tokens) {
    if (!ed.soundMode || g.specBottom <= g.specTop) return
    @Suppress("UNUSED_VARIABLE") val v = ed.maskVersion
    val h = g.specBottom - g.specTop
    val melTop = brushMelTop(ed)
    if (ed.spectralMask.dabs.isNotEmpty() && ed.maskItem == ed.item?.id) {
        val step = 3f * density
        val nx = (size.width / step).toInt() + 1
        val ny = (h / step).toInt() + 1
        val pps = ed.pixelsPerSecond
        val mels = DoubleArray(ny) { k -> ((k + 0.5) * step / h) * melTop }
        val grid = ed.spectralMask.raster(ed.viewStart + step / 2 / pps, step / pps, nx, mels)
        val rgb = c.accent.toArgb() and 0xFFFFFF
        val px = IntArray(nx * ny)
        for (i in 0 until nx) for (k in 0 until ny) {
            val m = grid[i * ny + k]
            if (m > 0.01f) px[(ny - 1 - k) * nx + i] = ((m * 0.5f * 255).toInt() shl 24) or rgb
        }
        val img = imageFromArgb(nx, ny, px)
        drawImage(img, srcOffset = IntOffset.Zero, srcSize = IntSize(nx, ny),
            dstOffset = IntOffset(0, (g.specBottom - ny * step).toInt()), dstSize = IntSize((nx * step).toInt(), (ny * step).toInt()),
            filterQuality = FilterQuality.Low)
    }
    val at = ed.brushAt ?: return
    if (!ed.brush || at.second !in g.specTop..g.specBottom) return
    val r = ed.app.settings.clean.brushSize * density
    val o = Offset(at.first, at.second)
    val soft = ed.app.settings.clean.brushSoftness.coerceIn(0f, 1f)
    val core = r * (1f - soft)
    // the brush as it paints: full inside its hard core, the soft edge fading out like the painted weight
    val stops = (0..8).map { k ->
        val d = k / 8f
        d to c.accent.copy(alpha = 0.55f * mlabeler.core.dsp.SpectralMask.weight(d.toDouble(), soft))
    }.toTypedArray()
    drawCircle(androidx.compose.ui.graphics.Brush.radialGradient(*stops, center = o, radius = r), r, o)
    drawCircle(c.text.copy(alpha = 0.85f), r, o, style = Stroke(1.2f * density))
    if (core > 2 * density && core < r - density) drawCircle(c.text.copy(alpha = 0.75f), core, o,
        style = Stroke(1f * density, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4 * density, 2 * density))))
}

/** How long the numbers of a dragged boundary stay after the release, fading at the end, ms. */
internal const val READOUT_MS = 600

/** What is being dragged, for its numbers: a boundary or an oto marker, and the height the press was at. */
internal class DragReadout(val bound: BoundRef?, val marker: mlabeler.core.format.OtoMarker?, val y: Float)

private fun fixed(v: Double, decimals: Int): String {
    var f = 1L
    repeat(decimals) { f *= 10 }
    val n = kotlin.math.round(abs(v) * f).toLong()
    val sign = if (v < 0 && n != 0L) "-" else ""
    return if (decimals == 0) "$sign$n" else sign + (n / f) + "." + (n % f).toString().padStart(decimals, '0')
}

private val otoNames = mapOf(
    mlabeler.core.format.OtoMarker.Left to "Offset", mlabeler.core.format.OtoMarker.Overlap to "Overlap",
    mlabeler.core.format.OtoMarker.Preutterance to "Preutterance", mlabeler.core.format.OtoMarker.Consonant to "Consonant",
    mlabeler.core.format.OtoMarker.Right to "Cutoff",
)

/**
 * The time of what is dragged and its two lines: for a boundary its time (s.mmm) and the lengths of the parts on
 * either side (ms); for an oto marker its value as oto.ini has it and its time.
 */
internal fun readoutText(ed: EditorState, r: DragReadout): Triple<Double, String, String>? {
    r.bound?.let { b ->
        val t = ed.doc?.tiers?.getOrNull(b.tier) as? IntervalTier ?: return null
        if (b.bound !in t.bounds.indices) return null
        val at = t.bounds[b.bound]
        val left = if (b.bound > 0) fixed((at - t.bounds[b.bound - 1]) * 1000, 0) + " ms" else "–"
        val right = if (b.bound < t.bounds.lastIndex) fixed((t.bounds[b.bound + 1] - at) * 1000, 0) + " ms" else "–"
        return Triple(at, fixed(at, 3) + " s", "← $left · $right →")
    }
    val m = r.marker ?: return null
    val e = ed.oto.current() ?: return null
    val len = ed.audio?.durationMs ?: return null
    val a = ed.oto.dragPreview ?: ed.oto.absolute(e)
    val v = mlabeler.core.format.OtoEdits.set(e, a, len)
    val value = when (m) {
        mlabeler.core.format.OtoMarker.Left -> v.offset
        mlabeler.core.format.OtoMarker.Overlap -> v.overlap
        mlabeler.core.format.OtoMarker.Preutterance -> v.preutterance
        mlabeler.core.format.OtoMarker.Consonant -> v.consonant
        mlabeler.core.format.OtoMarker.Right -> v.cutoff
    }
    val at = a.get(m) / 1000
    return Triple(at, "${otoNames[m]} ${fixed(value, 1)}", fixed(at, 3) + " s")
}

/**
 * A small card beside the dragged boundary with its numbers (UX spec B6), in the panel colours with the accent as a
 * thin edge. Drawn on the overlay only, from state read here, so the drag recomposes nothing.
 */
internal fun DrawScope.drawDragReadout(
    ed: EditorState, g: Geom, c: Tokens, measurer: androidx.compose.ui.text.TextMeasurer, r: DragReadout, alpha: Float, style: TextStyle,
) {
    if (alpha <= 0.01f) return
    val (time, l1, l2) = readoutText(ed, r) ?: return
    TimelineStats.readouts++
    TimelineStats.lastReadout = "$l1 | $l2"
    val px = density
    val x = ((time - ed.viewStart) * ed.pixelsPerSecond).toFloat()
    val a = measurer.measure(l1, style)
    val b = measurer.measure(l2, style.copy(color = c.muted))
    val padX = 7 * px
    val padY = 4 * px
    val edge = 3 * px
    val w = max(a.size.width, b.size.width) + 2 * padX + edge
    val h = (a.size.height + b.size.height).toFloat() + 2 * padY
    val gap = 10 * px
    var left = x + gap
    if (left + w > size.width - 2 * px) left = x - gap - w
    left = left.coerceIn(2 * px, max(2 * px, size.width - w - 2 * px))
    val top = (r.y - h - 14 * px).coerceIn(g.ruler + 2 * px, max(g.ruler + 2 * px, size.height - h - 2 * px))
    val rad = androidx.compose.ui.geometry.CornerRadius(c.radius.toPx().coerceAtMost(h / 2))
    val o = Offset(left, top)
    val s = Size(w, h)
    drawRoundRect(c.panel.copy(alpha = 0.94f * alpha), o, s, rad)
    drawRoundRect(c.border.copy(alpha = c.border.alpha * alpha), o, s, rad, style = Stroke(px))
    // the accent marks the card as the program's own, a thin bar inside its left edge
    drawRoundRect(c.accent.copy(alpha = alpha), Offset(left + 3 * px, top + 4 * px), Size(edge - px, h - 8 * px),
        androidx.compose.ui.geometry.CornerRadius(edge / 2))
    drawText(a, topLeft = Offset(left + edge + padX, top + padY), alpha = alpha)
    drawText(b, topLeft = Offset(left + edge + padX, top + padY + a.size.height), alpha = alpha)
}
