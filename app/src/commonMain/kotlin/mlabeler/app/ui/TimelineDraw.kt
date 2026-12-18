package mlabeler.app.ui

// Drawing of the timeline: lanes, tiers, references, curves, oto markers.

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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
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
import mlabeler.app.theme.selectionFrame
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
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * What the timeline keeps between frames, so moving the view costs drawing only (UX spec A5): label texts laid out
 * once per text and style, the waveform path, dash effects, the comparison with reference tiers, problems by tier.
 */
internal class TimelineCache(val measurer: androidx.compose.ui.text.TextMeasurer) {
    private val texts = HashMap<Any, androidx.compose.ui.text.TextLayoutResult>()

    /**
     * [text] laid out in [style] on one line without a width limit (a label wider than its place is cut by a clip
     * when drawn: a limit would change with every zoom step and lay the text out again). [single] = false keeps the
     * measurer's defaults (several lines if the text has line breaks).
     */
    fun text(text: String, style: TextStyle, single: Boolean = true): androidx.compose.ui.text.TextLayoutResult {
        val key = if (single) text to style else Triple(text, style, false)
        // a font that has loaded since makes the old layout stale
        texts[key]?.let { if (!it.multiParagraph.intrinsics.hasStaleResolvedFonts) return it }
        // a long session sees many ruler times: forgetting all now and then is simpler than keeping an order
        if (texts.size >= 4096) texts.clear()
        val r = TimelineStats.counted(
            if (single) measurer.measure(text, style, maxLines = 1, softWrap = false) else measurer.measure(text, style),
        )
        texts[key] = r
        return r
    }

    private val dashes = HashMap<Pair<Float, Float>, PathEffect>()
    fun dash(on: Float, off: Float): PathEffect = dashes.getOrPut(on to off) { PathEffect.dashPathEffect(floatArrayOf(on, off)) }

    private var problemsOf: List<Problem>? = null
    private var problemsByTier: Map<Int, Map<Int, Problem>> = emptyMap()
    /** Problems by tier and interval (the last one of an interval wins, as before). */
    fun problems(list: List<Problem>): Map<Int, Map<Int, Problem>> {
        if (list !== problemsOf) {
            problemsOf = list
            problemsByTier = list.groupBy { it.ref.tier }.mapValues { (_, l) -> l.associateBy { it.ref.index } }
        }
        return problemsByTier
    }

    /** A reference tier compared with its counterpart in [doc]: how far each boundary is, which texts differ. */
    class RefCompare(val doc: LabelDoc, val ref: IntervalTier, val deltas: DoubleArray?, val mismatch: BooleanArray?)
    private val compares = ArrayList<RefCompare>()
    fun compare(doc: LabelDoc, ref: IntervalTier): RefCompare {
        compares.firstOrNull { it.doc === doc && it.ref === ref }?.let { return it }
        compares.removeAll { it.ref === ref || it.doc !== doc }
        val main = mlabeler.core.check.Compare.counterpart(doc, ref)
        return RefCompare(doc, ref, main?.let { mlabeler.core.check.Compare.boundDeltas(it, ref) },
            main?.let { mlabeler.core.check.Compare.textMismatch(it, ref) }).also { compares += it }
    }

    val wave = WaveCache()
}

/**
 * The waveform path for a stretch around the view, made at one scale and height and moved while the view scrolls.
 * It is made again when the view leaves it or the scale, the height or the sound changes.
 */
internal class WaveCache {
    private var audio: mlabeler.core.audio.Audio? = null
    private var peaks: mlabeler.core.dsp.Peaks? = null
    private var pps = 0.0
    private var mid = 0f
    private var half = 0f
    private var amp = 0f
    private var samplesMode = false
    private var path: Path? = null
    // peaks: pixel columns [from, to] of the whole recording at this scale, the path starting at column [from]
    private var from = 0L
    private var to = -1L
    // samples: the time the path's x = 0 stands for, and the times it covers
    private var origin = 0.0
    private var tFrom = 0.0
    private var tTo = -1.0
    private val lo = FloatArray(1)
    private val hi = FloatArray(1)

    private fun same(a: mlabeler.core.audio.Audio, p: mlabeler.core.dsp.Peaks?, pps: Double, mid: Float, half: Float, amp: Float, sm: Boolean) =
        a === audio && p === peaks && pps == this.pps && mid == this.mid && half == this.half && amp == this.amp && sm == samplesMode

    private fun keep(a: mlabeler.core.audio.Audio, p: mlabeler.core.dsp.Peaks?, pps: Double, mid: Float, half: Float, amp: Float, sm: Boolean) {
        audio = a; peaks = p; this.pps = pps; this.mid = mid; this.half = half; this.amp = amp; samplesMode = sm
    }

    /**
     * Pixel columns for [v0]..+[w] px at [pps] (min to max of the samples under each column), and the x offset to draw
     * the path at. Columns keep whole pixels, so the lines stay sharp; the view is placed to the nearest pixel.
     */
    fun peaks(a: mlabeler.core.audio.Audio, p: mlabeler.core.dsp.Peaks, v0: Double, pps: Double, w: Float, mid: Float, half: Float, amp: Float): Pair<Path, Float> {
        val k0 = kotlin.math.round(v0 * pps).toLong()
        val k1 = k0 + w.toLong()
        if (!same(a, p, pps, mid, half, amp, false) || path == null || k0 < from || k1 > to) {
            // while zooming every frame has its own scale: no columns beyond the view are made for nothing
            val margin = if (pps != this.pps) 0L else (w / 2).toLong()
            keep(a, p, pps, mid, half, amp, false)
            from = k0 - margin
            to = k1 + margin
            val sr = a.sampleRate
            val n = a.samples.size
            val path = Path()
            for (k in from..to) {
                val s0 = (k / pps * sr).toInt()
                val s1 = ((k + 1) / pps * sr).toInt()
                if (s1 <= 0 || s0 >= n) continue
                p.rangeInto(a.samples, s0, max(s1, s0 + 1), lo, hi, 0)
                val xx = (k - from) + 0.5f
                path.moveTo(xx, (mid - hi[0] * amp).coerceIn(mid - half, mid + half))
                path.lineTo(xx, (mid - lo[0] * amp + 0.5f).coerceIn(mid - half, mid + half + 0.5f))
            }
            this.path = path
        }
        return path!! to (from - k0).toFloat()
    }

    /** Zoomed in: the samples joined by lines, for [v0]..+[w] px at [pps]; and the x offset to draw the path at. */
    fun samples(a: mlabeler.core.audio.Audio, v0: Double, pps: Double, w: Float, mid: Float, half: Float, amp: Float): Pair<Path, Float> {
        val v1 = v0 + w / pps
        if (!same(a, null, pps, mid, half, amp, true) || path == null || v0 < tFrom || v1 > tTo) {
            val margin = if (pps != this.pps) 0.0 else w / 2 / pps
            keep(a, null, pps, mid, half, amp, true)
            val sr = a.sampleRate
            tFrom = v0 - margin
            tTo = v1 + margin
            origin = tFrom
            val s0 = max(0, floor(tFrom * sr).toInt())
            val s1 = min(a.samples.size - 1, ceil(tTo * sr).toInt() + 1)
            val path = Path()
            var first = true
            for (s in s0..s1) {
                val xx = ((s.toDouble() / sr - origin) * pps).toFloat()
                val yy = (mid - a.samples[s] * amp).coerceIn(mid - half, mid + half)
                if (first) { path.moveTo(xx, yy); first = false } else path.lineTo(xx, yy)
            }
            this.path = path
        }
        return path!! to ((origin - v0) * pps).toFloat()
    }
}
internal fun DrawScope.drawTimeline(
    ed: EditorState,
    g: Geom,
    c: Tokens,
    doc: LabelDoc?,
    specImage: SpecTile?,
    tc: TimelineCache,
    tierStyle: TextStyle,
    smallStyle: TextStyle,
    specAlpha: Float = 1f,
) {
    val pps = ed.pixelsPerSecond
    val v0 = ed.viewStart
    fun x(t: Double) = ((t - v0) * pps).toFloat()
    val w = g.width
    val dur = ed.duration
    val px = density

    // outside the file
    val endX = x(dur)
    // ruler
    drawRect(c.panel, Offset(0f, 0f), Size(w, g.ruler))
    val minLabel = 70 * px / pps
    val step = niceStep(minLabel)
    val minor = step / 5
    var t = floor(v0 / minor) * minor
    val tEnd = v0 + w / pps
    while (t <= tEnd) {
        val xx = x(t)
        val major = abs(t / step - kotlin.math.round(t / step)) < 1e-6
        drawLine(c.muted.copy(alpha = if (major) 0.8f else 0.35f), Offset(xx, g.ruler - (if (major) 8 else 4) * px), Offset(xx, g.ruler), px)
        if (major && t >= 0) {
            val label = if (step < 1) formatTime(t) else formatTime(t, precise = false)
            safeText(tc, label, Offset(xx + 3 * px, 2 * px), smallStyle)
        }
        t += minor
    }
    // overview of the whole file at the bottom of the ruler; the minimap shows the same, so only one of them (C5)
    if (dur > 0 && !ed.app.settings.layout.minimap) {
        val ox0 = (v0 / dur * w).toFloat().coerceIn(0f, w)
        val ox1 = ((v0 + w / pps) / dur * w).toFloat().coerceIn(0f, w)
        drawRect(c.accent.copy(alpha = 0.55f), Offset(ox0, g.ruler - 2 * px), Size(max(2 * px, ox1 - ox0), 2 * px))
    }
    drawLine(c.border, Offset(0f, g.ruler), Offset(w, g.ruler), px)

    // spectrogram
    if (g.specBottom > g.specTop) {
        if (specImage != null) {
            val img = specImage.image
            val alpha = c.laneAlpha.coerceIn(0.1f, 1f) * specAlpha.coerceIn(0f, 1f)
            val top = g.specTop.toInt()
            val height = (g.specBottom - g.specTop).toInt()
            val vEnd = v0 + w / pps
            if (specImage.pps == pps && specImage.start <= v0 && specImage.end >= vEnd) {
                // the part of the (wider) picture that is in view
                val sx = kotlin.math.round((v0 - specImage.start) * pps).toInt().coerceIn(0, img.width - 1)
                val sw = minOf(w.toInt(), img.width - sx).coerceAtLeast(1)
                drawImage(
                    img, srcOffset = IntOffset(sx, 0), srcSize = IntSize(sw, img.height),
                    dstOffset = IntOffset(0, top), dstSize = IntSize(sw, height),
                    alpha = alpha, filterQuality = FilterQuality.Low,
                )
            } else {
                // a picture at another scale or place (the right one is being made): stretched and moved to fit the view
                val tp = specImage.pps
                val sx0 = floor((max(v0, specImage.start) - specImage.start) * tp).toInt().coerceIn(0, img.width - 1)
                val sx1 = ceil((min(vEnd, specImage.end) - specImage.start) * tp).toInt().coerceIn(sx0 + 1, img.width)
                val dx0 = kotlin.math.round(x(specImage.start + sx0 / tp)).toInt()
                val dx1 = kotlin.math.round(x(specImage.start + sx1 / tp)).toInt()
                if (dx1 > dx0) drawImage(
                    img, srcOffset = IntOffset(sx0, 0), srcSize = IntSize(sx1 - sx0, img.height),
                    dstOffset = IntOffset(dx0, top), dstSize = IntSize(dx1 - dx0, height),
                    alpha = alpha, filterQuality = FilterQuality.Low,
                )
            }
        }
        if (g.overlay) {
            val dim = g.dim
            if (dim > 0f) drawRect(c.bg.copy(alpha = dim), Offset(0f, g.specTop), Size(w, g.specBottom - g.specTop))
        }
    }

    // waveform
    val audio = ed.audio
    val peaks = ed.peaks
    if (g.waveBottom > g.waveTop) {
        val mid = (g.waveTop + g.waveBottom) / 2
        val half = (g.waveBottom - g.waveTop) / 2 * 0.92f
        // vertical zoom (Alt+wheel over the waveform); what doesn't fit is cut at the lane edges
        val amp = half * ed.app.settings.layout.waveGain.coerceIn(0.25f, 64f)
        drawLine(c.waveCenter, Offset(0f, mid), Offset(min(w, endX), mid), px)
        if (audio != null) {
            val sr = audio.sampleRate
            val samplesPerPx = sr / pps
            // the same waveform in both views; over the spectrogram only its opacity differs
            val color = if (g.overlay) c.wave.copy(alpha = c.wave.alpha * g.waveFill) else c.wave
            if (samplesPerPx < 1.5) {
                // zoomed in: connect samples
                val (path, dx) = tc.wave.samples(audio, v0, pps, w, mid, half, amp)
                translate(left = dx) { drawPath(path, color, style = Stroke(1.2f * px)) }
            } else if (peaks != null) {
                val (path, dx) = tc.wave.peaks(audio, peaks, v0, pps, w, mid, half, amp)
                translate(left = dx) { drawPath(path, color, style = Stroke(px)) }
            }
        }
    }
    // the lines between lanes can be dragged: a visible grip says so
    for ((ly, _, _) in g.splits) {
        if (!g.overlay) drawRect(c.border, Offset(0f, ly - px), Size(w, 2 * px))
        if (!g.locked) drawRoundRect(c.muted.copy(alpha = 0.8f), Offset(w / 2 - 18 * px, ly - 2 * px), Size(36 * px, 4 * px), androidx.compose.ui.geometry.CornerRadius(2 * px))
    }

    drawCurves(ed, g, c, tc, smallStyle, ::x)

    // shade outside the file
    if (endX < w) drawRect(c.bg.copy(alpha = 0.6f), Offset(max(0f, endX), g.ruler), Size(w - max(0f, endX), g.height - g.ruler))
    val startX = x(0.0)
    if (startX > 0) drawRect(c.bg.copy(alpha = 0.6f), Offset(0f, g.ruler), Size(startX, g.height - g.ruler))

    // clicks found by the clean-up, marked across the audio
    val clicks = ed.cleanup.found
    if (clicks.isNotEmpty()) ed.audio?.let { au ->
        for (r in clicks) {
            val a = x(r.first.toDouble() / au.sampleRate)
            val b = x((r.last + 1).toDouble() / au.sampleRate)
            if (b < 0 || a > w) continue
            drawRect(c.danger.copy(alpha = 0.35f), Offset(a - 2 * px, g.audioTop), Size(max(b - a, 0f) + 4 * px, g.audioBottom - g.audioTop))
            drawRect(c.danger, Offset(a - 3 * px, g.audioTop), Size(max(b - a, 0f) + 6 * px, 4 * px))
        }
    }

    // range selection
    ed.range?.let { (a, b) ->
        drawRect(c.selectionRange, Offset(x(a), g.audioTop), Size(x(b) - x(a), g.audioBottom - g.audioTop))
    }

    if (ed.mode == Mode.Oto) {
        drawOto(ed, g, c, tc, smallStyle, tierStyle, ::x)
    } else if (doc == null) return
    if (ed.mode == Mode.Oto || doc == null) return
    val sel = ed.selection
    val problemsByTier = tc.problems(ed.problems)

    // guide lines of the active tier across the audio area
    val guide = doc.tiers.getOrNull(ed.guideTier) as? IntervalTier
    val lay = ed.app.settings.layout
    val soundMode = ed.soundMode
    // sound editing: the parts between pauses as bars along the top of the sound
    if (soundMode && lay.soundPhrases && guide != null && g.audioBottom > g.audioTop) {
        val pauses = ed.app.settings.checks.pauses
        var i = 0
        var n = 0
        while (i < guide.size) {
            if (guide.texts[i].isEmpty() || guide.texts[i] in pauses) { i++; continue }
            var j = i
            while (j + 1 < guide.size && guide.texts[j + 1].isNotEmpty() && guide.texts[j + 1] !in pauses) j++
            n++
            val a = x(guide.startOf(i)); val b = x(guide.endOf(j))
            if (b > 0 && a < size.width) {
                drawRect(c.accent.copy(alpha = 0.10f), Offset(a, g.audioTop), Size(b - a, g.audioBottom - g.audioTop))
                drawRect(c.accent.copy(alpha = 0.75f), Offset(a, g.audioTop), Size(b - a, 3 * px))
                safeText(tc, n.toString(), Offset(a + 3 * px, g.audioTop + 4 * px), smallStyle.copy(color = c.accent))
            }
            i = j + 1
        }
    }
    if (guide != null && g.audioBottom > g.audioTop && !(soundMode && !lay.soundShowLabels)) {
        val i0 = max(0, guide.indexAt(v0).let { if (it < 0) 0 else it })
        // zoomed far out boundaries would fill the picture: draw only those with some room around them
        var lastX = Float.NEGATIVE_INFINITY
        for (b in i0..guide.size) {
            val bt = guide.bounds[b]
            if (bt > tEnd) break
            val xx = x(bt)
            val selected = sel is Selection.Bound && sel.ref.tier == ed.guideTier && sel.ref.bound == b
            if (!selected && xx - lastX < 8 * px) continue
            lastX = xx
            if (g.overlay) {
                drawLine(Color.Black.copy(alpha = 0.3f), Offset(xx, g.audioTop), Offset(xx, g.audioBottom), (if (selected) 4f else 2.5f) * px)
                drawLine(if (selected) c.boundSelected else c.bound.copy(alpha = 0.85f), Offset(xx, g.audioTop), Offset(xx, g.audioBottom), if (selected) 2f * px else px)
            } else {
                // the theme decides how boundaries look over the audio
                val lw = c.boundWidth.coerceIn(0.5f, 6f) * px
                drawLine(
                    if (selected) c.boundSelected else if (c.boundLine != Color.Unspecified) c.boundLine else c.bound.copy(alpha = 0.55f),
                    Offset(xx, g.audioTop), Offset(xx, g.audioBottom),
                    if (selected) lw + px else lw,
                    pathEffect = (if (soundMode) lay.soundLabelStyle else c.boundStyle).let { style -> when {
                        selected || style == "solid" -> null
                        style == "dot" -> tc.dash(lw, 2 * lw + px)
                        else -> tc.dash(4 * px + lw, 3 * px)
                    } },
                )
            }
            // a selected boundary has a tab at its top: told from the playhead by its form, not by colour alone
            if (selected && c.boundTab) drawRect(c.boundSelected, Offset(xx - 4 * px, g.audioTop), Size(8 * px, 5 * px))
        }
        if (sel is Selection.Interval && sel.ref.tier == ed.guideTier && sel.ref.index < guide.size) {
            val a = x(guide.startOf(sel.ref.index))
            val b = x(guide.endOf(sel.ref.index))
            // light enough over the audio that the waveform stays readable under it (about 18% for a 25% selection)
            drawRect(c.intervalSelected.copy(alpha = c.intervalSelected.alpha * 0.72f), Offset(a, g.audioTop), Size(b - a, g.audioBottom - g.audioTop))
        }
    }

    // phoneme names over the audio, where the settings put them
    if (guide != null && g.namesOnAudio && g.audioBottom > g.audioTop) {
        val areas = if (g.overlay) listOf(min(g.waveTop, g.specTop) to max(g.waveBottom, g.specBottom))
        else listOfNotNull((g.waveTop to g.waveBottom).takeIf { it.second > it.first }, (g.specTop to g.specBottom).takeIf { it.second > it.first })
        val style = tierStyle.copy(fontSize = tierStyle.fontSize * 0.85f)
        val i0 = max(0, guide.indexAt(v0))
        for (i in i0 until guide.size) {
            val st = guide.startOf(i)
            if (st > tEnd) break
            val text = guide.texts[i]
            if (text.isEmpty()) continue
            val a = max(x(st), 0f)
            val b = min(x(guide.endOf(i)), w)
            if (b - a < 10 * px) continue
            val lay = tc.text(text, style)
            val bw = lay.size.width + 8 * px
            val bh = lay.size.height + 2 * px
            if (bw > b - a) continue
            val bx = (a + (b - a) * g.namesX - bw / 2).coerceIn(a, b - bw)
            val selected = sel is Selection.Interval && sel.ref.tier == ed.guideTier && sel.ref.index == i
            for ((top, bottom) in areas) {
                if (bottom - top < bh + 4 * px) continue
                val by = (top + (bottom - top) * g.namesY - bh / 2).coerceIn(top + 2 * px, bottom - bh - 2 * px)
                drawRoundRect(if (selected) c.selectionFrame else c.panel.copy(alpha = 0.82f), Offset(bx, by), Size(bw, bh), androidx.compose.ui.geometry.CornerRadius(4 * px))
                drawText(lay, color = if (selected) selectedNameText(c) else c.text, topLeft = Offset(bx + 4 * px, by + px))
            }
        }
    }

    // tiers
    val nameStyle = tierStyle.copy(fontSize = 10.sp, color = c.muted)
    val labelH = tc.text("Ag", tierStyle).size.height
    for ((k, tier) in doc.tiers.withIndex()) {
        if (g.isHidden(k)) continue
        val top = g.tierTop(k)
        val bottom = top + g.tierH
        if (top >= g.height) break
        val active = k == ed.activeTier
        drawRect((if (active) c.panelAlt else c.panel).copy(alpha = if (g.overlay) 0.94f else 1f), Offset(0f, top), Size(w, g.tierH))
        drawLine(if (g.overlay) c.accent.copy(alpha = 0.6f) else c.border, Offset(0f, top), Offset(w, top), px)
        val tierColor = c.tierColors[k % c.tierColors.size]
        drawRect(tierColor, Offset(0f, top), Size(3 * px, g.tierH))
        // the tier's name sits in the top left corner; when the tier is tall enough the labels are centred below it,
        // so the name never covers the first label (UX spec C2); a lower tier shows the name only where no label is
        val layoutName = tc.text(tier.name, nameStyle, single = false)
        val band = layoutName.size.height + 2 * px
        val roomy = g.tierH >= band + labelH + 2 * px
        val labelTop = if (roomy) top + band else top
        clipRect(0f, top, w, bottom) {
            var firstText = Float.POSITIVE_INFINITY
            when (tier) {
                is IntervalTier -> {
                    firstText = drawIntervalTier(ed, k, tier, top, bottom, c, tc, tierStyle, problemsByTier[k].orEmpty(), ::x, tEnd, labelTop)
                    // what autolabel, a plugin or undo has just changed, fading out
                    val glow = ed.changeGlow
                    if (glow > 0f) ed.changedSpans[k]?.forEach { (a, b) ->
                        if (b >= v0 && a <= tEnd) {
                            val xa = x(a)
                            drawRect(c.accent.copy(alpha = 0.32f * glow), Offset(xa, top), Size(max(x(b) - xa, 2 * px), g.tierH))
                        }
                    }
                    ed.hoverBound?.takeIf { it.tier == k && it.bound < tier.bounds.size }?.let { hb ->
                        val xx = x(tier.bounds[hb.bound])
                        drawLine(c.accent, Offset(xx, top), Offset(xx, bottom), 3 * px)
                    }
                }
                is PointTier -> for (p in tier.points) {
                    if (p.time < v0 || p.time > tEnd) continue
                    val xx = x(p.time)
                    drawLine(c.bound, Offset(xx, top), Offset(xx, bottom), px)
                    if (p.text.isNotEmpty()) firstText = min(firstText, xx + 3 * px)
                    safeText(tc, p.text, Offset(xx + 3 * px, if (roomy) labelTop + px else top + 4 * px), tierStyle)
                }
                is NoteTier -> for ((ni, n) in tier.notes.withIndex()) {
                    if (n.end < v0 || n.start > tEnd) continue
                    val a = x(n.start)
                    val b = x(n.end)
                    val selNote = (sel as? Selection.Note)?.let { it.tier == k && it.index == ni } == true
                    if (selNote) drawRect(c.intervalSelected, Offset(a, top), Size(b - a, g.tierH))
                    drawRect(tierColor.copy(alpha = if (n.pitch == null) 0.08f else 0.25f), Offset(a, top + 3 * px), Size(b - a, g.tierH - 6 * px))
                    drawLine(c.bound.copy(alpha = 0.5f), Offset(a, top), Offset(a, bottom), px)
                    val label = mlabeler.core.format.NoteNames.format(n.pitch) + if (n.slur) " ~" else ""
                    if (b - a > 24 * px) {
                        firstText = min(firstText, a + 4 * px)
                        safeText(tc, label, Offset(a + 4 * px, if (roomy) labelTop + px else top + 4 * px), tierStyle.copy(fontSize = 11.sp))
                    }
                }
            }
            val nameW = layoutName.size.width + 6f * px
            if (roomy || firstText > 4 * px + nameW + 2 * px) {
                drawRect(c.panel.copy(alpha = 0.85f), Offset(4 * px, top + px), Size(nameW, layoutName.size.height.toFloat() + px))
                drawText(layoutName, topLeft = Offset(7 * px, top + px))
            }
        }
    }
    if (doc.tiers.isNotEmpty()) drawLine(c.border, Offset(0f, g.tierTop(doc.tiers.size)), Offset(w, g.tierTop(doc.tiers.size)), px)
    drawReferences(ed, g, c, doc, tc, tierStyle, ::x, tEnd)

    // the cursor and the playhead are drawn on their own layer (see TimelineCursor)
}

internal fun DrawScope.drawIntervalTier(
    ed: EditorState,
    k: Int,
    tier: IntervalTier,
    top: Float,
    bottom: Float,
    c: Tokens,
    tc: TimelineCache,
    style: TextStyle,
    problemIdx: Map<Int, Problem>,
    x: (Double) -> Float,
    tEnd: Double,
    labelTop: Float = top,
): Float {
    val px = density
    val sel = ed.selection
    val first = tier.indexAt(ed.viewStart).let { if (it < 0) 0 else it }
    val h = bottom - top
    // the labels are centred between [labelTop] and the bottom (the tier's name may be above them)
    val lh = bottom - labelTop
    // where the leftmost label starts, so the tier's name can keep clear of it
    var firstText = Float.POSITIVE_INFINITY
    // every labelled interval a light region of the tier's colour, neighbours a little apart (UX spec C2)
    val tierColor = c.tierColors[k % c.tierColors.size]
    val fill = tierColor.copy(alpha = 0.07f)
    val fillAlt = tierColor.copy(alpha = 0.10f)
    val pauses = ed.app.settings.checks.pauses
    // a light tint by the kind of phoneme, in the theme's own lane colours
    val tint = ed.app.settings.layout.phonemeColors && (k == ed.doc?.phonemeTierIndex() || tier.name == mlabeler.core.format.SegUnits.TIER)
    val tintAlpha = if (c.dark) 0.11f else 0.09f
    val vowelTint = c.tierColors.getOrElse(0) { c.accent }.copy(alpha = tintAlpha)
    val consonantTint = c.tierColors.getOrElse(1) { c.accent }.copy(alpha = tintAlpha * 0.8f)
    val pauseTint = c.muted.copy(alpha = tintAlpha * 0.5f)
    // zoomed far out short phonemes are everywhere: marks are thinned out like the boundaries
    var lastMark = Float.NEGATIVE_INFINITY
    for (i in first until tier.size) {
        val s = tier.startOf(i)
        if (s > tEnd) break
        val a = x(s)
        val b = x(tier.endOf(i))
        val selected = sel is Selection.Interval && sel.ref.tier == k && sel.ref.index == i
        if (selected) {
            drawRect(c.intervalSelected, Offset(a, top), Size(b - a, h))
            // a clear frame, so the selected phoneme is easy to see
            drawRect(c.selectionFrame, Offset(a + px, top + px), Size(max(0f, b - a - 2 * px), h - 2 * px), style = Stroke(2 * px))
        }
        val text = tier.texts[i]
        if (text.isEmpty()) {
            drawRect(c.text.copy(alpha = 0.03f), Offset(a, top), Size(b - a, h))
        } else if (tint && !selected) {
            val col = when (mlabeler.core.model.PhonemeKinds.of(text)) {
                mlabeler.core.model.PhonemeKinds.Kind.Vowel -> vowelTint
                mlabeler.core.model.PhonemeKinds.Kind.Consonant -> consonantTint
                mlabeler.core.model.PhonemeKinds.Kind.Pause -> pauseTint
            }
            drawRect(col, Offset(a, top), Size(b - a, h))
        } else if (!selected && text !in pauses && b - a >= 1.5f * px) {
            // an interval is a region of the tier's colour; pauses stay bare (thinner than a pixel or two, far out,
            // the fills would only add up to noise)
            drawRect(if (i % 2 == 0) fill else fillAlt, Offset(a, top), Size(b - a, h))
        }
        // a phoneme squeezed between two boundaries that look like one line: a small mark shows it's there
        if (b - a < 5 * px && tier.durationOf(i) < 0.03 && (a + b) / 2 - lastMark > 12 * px) {
            val cx = (a + b) / 2
            lastMark = cx
            val tri = Path().apply { moveTo(cx - 4 * px, top); lineTo(cx + 4 * px, top); lineTo(cx, top + 6 * px); close() }
            drawPath(tri, c.warn)
            val tri2 = Path().apply { moveTo(cx - 4 * px, bottom); lineTo(cx + 4 * px, bottom); lineTo(cx, bottom - 6 * px); close() }
            drawPath(tri2, c.warn)
        }
        val p = problemIdx[i]
        if (p != null) {
            val col = if (p.severity == Severity.Error) c.danger else c.warn
            drawRect(col, Offset(a + px, bottom - 3 * px), Size(max(0f, b - a - 2 * px), 2 * px))
        }
        val conf = tier.confidenceOf(i)
        if (conf != null && p?.kind != Problem.Kind.LowConfidence) {
            drawRect(c.ok.copy(alpha = 0.5f), Offset(a + px, bottom - 2 * px), Size(max(0f, (b - a - 2 * px) * conf), px))
        }
        // when zoomed in an interval can be far wider than the screen: centre the text in its visible part
        val va = max(a, 0f)
        val vb = min(b, size.width)
        val width = vb - va - 6 * px
        if (text.isNotEmpty() && width > 6 * px) {
            val layout = tc.text(text, style)
            val shown = min(layout.size.width, width.toInt().coerceIn(1, 100_000))
            val tx = va + (vb - va - shown) / 2
            val lx = max(va + 3 * px, tx)
            if (lx < firstText) firstText = lx
            drawTextCut(layout, lx, labelTop + (lh - layout.size.height) / 2 - 2 * px, shown)
        }
    }
    // boundaries (dense ones thinned out when zoomed far out)
    var lastX = Float.NEGATIVE_INFINITY
    val last = tier.bounds.size - 1
    for (bIdx in first..last) {
        val t = tier.bounds[bIdx]
        if (t > tEnd) break
        val xx = x(t)
        val selected = sel is Selection.Bound && sel.ref.tier == k && sel.ref.bound == bIdx
        if (!selected && xx - lastX < 3 * px) continue
        lastX = xx
        drawLine(if (selected) c.boundSelected else c.bound, Offset(xx, top), Offset(xx, bottom), if (selected) 3 * px else px)
        // the same tab as over the audio: the selected boundary has a form of its own, not only a colour
        if (selected && c.boundTab) drawRect(c.boundSelected, Offset(xx - 4 * px, top), Size(8 * px, 5 * px))
    }
    return firstText
}

@Suppress("unused")
internal fun dbLabel(v: Double) = "${(20 * log10(v)).toInt()} dB"

/**
 * Draws one line of text at [topLeft]. Measures without width limits first: drawText(measurer, String, …)
 * derives constraints from the space left in the canvas and throws when the text starts past its right edge.
 */
internal fun DrawScope.safeText(tc: TimelineCache, text: String, topLeft: Offset, style: TextStyle) {
    if (text.isEmpty() || topLeft.x >= size.width || topLeft.y >= size.height) return
    drawText(tc.text(text, style), topLeft = topLeft)
}

/**
 * Draws [layout] at [x], [y] cut to [shown] px wide: what a layout measured with that width limit draws, while the
 * layout itself stays the same at every zoom (and so is laid out once).
 */
internal fun DrawScope.drawTextCut(layout: androidx.compose.ui.text.TextLayoutResult, x: Float, y: Float, shown: Int) {
    if (layout.size.width <= shown) drawText(layout, topLeft = Offset(x, y))
    else clipRect(x, y, x + shown, y + layout.size.height) { drawText(layout, topLeft = Offset(x, y)) }
}

internal fun EditorState.laneTiers() = if (mode == Mode.Oto) 0 else (doc?.tiers?.size ?: 0) - hiddenTierIndices.size + referenceTiers.size

/** Text on the box of a selected name: the accent's own text colour, or dark/light on a selection colour of its own. */
private fun selectedNameText(c: Tokens): Color =
    if (c.intervalFrame == Color.Unspecified) c.onAccent
    else if (c.intervalFrame.red * 0.2126f + c.intervalFrame.green * 0.7152f + c.intervalFrame.blue * 0.0722f > 0.5f) Color(0xFF1A1405) else Color.White

/**
 * Dash effects of the cursor layer, kept here: that layer is redrawn on every mouse move and gets no cache of its
 * own (it is drawn by [drawCursor], which the Timeline calls without one).
 */
private val cursorDashes = HashMap<Float, PathEffect>()

internal fun DrawScope.drawCursor(ed: EditorState, g: Geom, c: Tokens, x: (Double) -> Float) {
    val px = density
    // the cursor and the playhead differ by form as well as colour: dashed thin against solid thick (UX spec C1)
    ed.cursor?.let { cur ->
        val xx = x(cur)
        if (xx in 0f..size.width) {
            val dash = if (c.cursorStyle == "dash") cursorDashes.getOrPut(px) { PathEffect.dashPathEffect(floatArrayOf(5 * px, 4 * px)) } else null
            drawLine(c.cursor, Offset(xx, g.ruler), Offset(xx, g.height), px, pathEffect = dash)
        }
    }
    ed.playhead?.let { p -> val xx = x(p); if (xx in 0f..size.width) drawLine(c.playhead, Offset(xx, 0f), Offset(xx, g.height), 2 * px) }
    drawHoverInterval(ed, g, c, x)
}

/**
 * The interval under the pointer, lit a little (UX spec C2), drawn on the cursor layer before the lines: that layer
 * follows the mouse anyway, so the picture under it is not drawn again. The pointer's height is not known here, so
 * it is the active tier's interval.
 */
internal fun DrawScope.drawHoverInterval(ed: EditorState, g: Geom, c: Tokens, x: (Double) -> Float) {
    val cur = ed.cursor ?: return
    if (ed.mode != Mode.Labels || c.intervalHover.alpha <= 0f) return
    val k = ed.activeTier
    val tier = ed.doc?.tiers?.getOrNull(k) as? IntervalTier ?: return
    if (g.isHidden(k)) return
    val i = tier.indexAt(cur)
    val sel = ed.selection
    if (i < 0 || tier.texts[i].isEmpty() || sel is Selection.Interval && sel.ref.tier == k && sel.ref.index == i) return
    val top = g.tierTop(k)
    val a = max(x(tier.startOf(i)), 0f)
    val b = min(x(tier.endOf(i)), size.width)
    if (b > a && top < g.height) drawRect(c.intervalHover, Offset(a, top), Size(b - a, min(g.tierH, g.height - top)))
}

/** The oto markers in the order of [Tokens.otoMarkers]. */
private val otoMarkerOrder = listOf(
    mlabeler.core.format.OtoMarker.Left, mlabeler.core.format.OtoMarker.Overlap, mlabeler.core.format.OtoMarker.Preutterance,
    mlabeler.core.format.OtoMarker.Consonant, mlabeler.core.format.OtoMarker.Right,
)

/** A marker's colour from the theme (the usual oto editor colours, darker on light lanes). */
internal fun otoColor(c: Tokens, m: mlabeler.core.format.OtoMarker): Color {
    val i = otoMarkerOrder.indexOf(m)
    return c.otoMarkers.getOrNull(i) ?: Themes.modernDark.otoMarkers[i]
}

internal fun DrawScope.drawOto(
    ed: EditorState, g: Geom, c: Tokens, tc: TimelineCache,
    small: TextStyle, big: TextStyle, x: (Double) -> Float,
) {
    val px = density
    val top = g.ruler
    val bottom = g.specBottom
    val h = bottom - top
    val sel = ed.oto.selected
    // other entries of this file: a faint preutterance line with the alias
    for ((i, e) in ed.oto.entriesOfItem()) {
        if (i == sel) continue
        val a = ed.oto.absolute(e)
        val xx = x(a.preutterance / 1000)
        if (xx < -50 || xx > size.width + 50) continue
        drawLine(c.muted.copy(alpha = 0.5f), Offset(xx, top), Offset(xx, bottom), px, pathEffect = tc.dash(3 * px, 4 * px))
        safeText(tc, e.alias, Offset(xx + 3 * px, bottom - 16 * px), small)
    }
    val e = ed.oto.current() ?: return
    val a = ed.oto.dragPreview ?: ed.oto.absolute(e)
    // the same entry from the compared oto.ini, dashed
    ed.oto.referenceFor(e)?.let { r ->
        val ra = ed.oto.absolute(r)
        for (m in otoMarkerOrder) {
            val xx = x(ra.get(m) / 1000)
            drawLine(otoColor(c, m).copy(alpha = 0.8f), Offset(xx, top), Offset(xx, bottom), 1.5f * px, pathEffect = tc.dash(6 * px, 5 * px))
        }
    }
    val shade = Color.Black.copy(alpha = if (c.dark) 0.5f else 0.25f)
    val l = x(a.left / 1000)
    val r = x(a.right / 1000)
    val k = x(a.consonant / 1000)
    drawRect(shade, Offset(0f, top), Size(max(0f, l), h))
    drawRect(shade, Offset(r, top), Size(max(0f, size.width - r), h))
    drawRect(otoColor(c, mlabeler.core.format.OtoMarker.Consonant).copy(alpha = 0.16f), Offset(l, top), Size(max(0f, k - l), h))
    // each marker named at its own height, so close markers stay readable
    val names = listOf(
        mlabeler.core.format.OtoMarker.Left to "Offset", mlabeler.core.format.OtoMarker.Overlap to "Ovl",
        mlabeler.core.format.OtoMarker.Preutterance to "Preu", mlabeler.core.format.OtoMarker.Consonant to "Fixed",
        mlabeler.core.format.OtoMarker.Right to "Cutoff",
    )
    val labelTop = top + 28 * px
    for ((n, pair) in names.withIndex()) {
        val (m, name) = pair
        val col = otoColor(c, m)
        val xx = x(a.get(m) / 1000)
        val ly = labelTop + (n % 5) * 16 * px
        drawLine(col, Offset(xx, ly + 14 * px), Offset(xx, bottom), if (m == mlabeler.core.format.OtoMarker.Preutterance) 2.5f * px else 1.5f * px)
        val lay = tc.text(name, small.copy(color = col, fontSize = 11.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold), single = false)
        val tx = if (m == mlabeler.core.format.OtoMarker.Right) xx - lay.size.width - 3 * px else xx + 3 * px
        drawRect(c.bg.copy(alpha = 0.7f), Offset(tx - 2 * px, ly), Size(lay.size.width + 4f * px, lay.size.height.toFloat()))
        drawText(lay, topLeft = Offset(tx, ly))
    }
    safeText(tc, e.alias, Offset(l + 6 * px, top + 6 * px), big.copy(color = c.text))
}

/** Pitch (own lane or over the spectrogram) and power curves. */
internal fun DrawScope.drawCurves(ed: EditorState, g: Geom, c: Tokens, tc: TimelineCache, small: TextStyle, x: (Double) -> Float) {
    val layout = ed.app.settings.layout
    val px = density
    val w = size.width
    val v0 = ed.viewStart
    val v1 = v0 + w / ed.pixelsPerSecond
    // formants: F1 F2 F3 as small squares over the spectrogram
    val fm = ed.formants
    if (layout.showFormants && fm != null && g.specBottom > g.specTop) {
        val spec = ed.spectrogram
        val maxF = min(ed.app.settings.view.maxFreq.toDouble(), spec?.maxFreq ?: 8000.0)
        val melTop = Spectrogram.hzToMel(maxF)
        val colors = c.formants
        val d = 2.5f * px
        val i0 = max(0, (v0 / fm.hop).toInt() - 1)
        for ((k, track) in fm.f.withIndex()) {
            val col = colors.getOrNull(k) ?: Themes.modernDark.formants.getOrElse(k) { c.text }
            val i1 = min(track.size - 1, (v1 / fm.hop).toInt() + 1)
            for (i in i0..i1) {
                val f = track[i]
                if (f.isNaN() || f > maxF) continue
                val yy = (g.specBottom - Spectrogram.hzToMel(f.toDouble()) / melTop * (g.specBottom - g.specTop)).toFloat()
                drawRect(col, Offset(x(i * fm.hop) - d / 2, yy - d / 2), Size(d, d))
            }
        }
    }
    val pitch = ed.pitchCurve
    if (layout.showPitch && pitch != null) {
        val over = layout.pitchOverSpectrogram && g.specBottom > g.specTop
        val top = if (over) g.specTop else g.pitchTop
        val bottom = if (over) g.specBottom else g.pitchBottom
        if (bottom > top) {
            val y: (Double) -> Float
            if (over) {
                val spec = ed.spectrogram
                val maxF = min(ed.app.settings.view.maxFreq.toDouble(), spec?.maxFreq ?: 8000.0)
                val melTop = Spectrogram.hzToMel(maxF)
                y = { hz -> (bottom - Spectrogram.hzToMel(hz) / melTop * (bottom - top)).toFloat() }
            } else {
                drawRect(c.laneBg, Offset(0f, top), Size(w, bottom - top))
                // a piano roll: one row per semitone in the sung range, keys on the left
                val lo = ed.pitchLo
                val hi = ed.pitchHi
                val row = ((bottom - top) / (hi - lo)).toFloat()
                y = { hz -> (bottom - (mlabeler.core.dsp.Pitch.hzToMidi(hz) - lo) / (hi - lo) * (bottom - top)).toFloat() }
                val keyW = PIANO_KEYS * px
                drawRect(c.pianoWhite, Offset(0f, top), Size(keyW, bottom - top))
                clipRect(0f, top, w, bottom) {
                for (m in kotlin.math.floor(lo).toInt()..kotlin.math.ceil(hi).toInt()) {
                    val yc = (bottom - (m - lo) / (hi - lo) * (bottom - top)).toFloat()
                    val black = (m % 12) in setOf(1, 3, 6, 8, 10)
                    if (black && row >= 3 * px) drawRect(c.text.copy(alpha = 0.035f), Offset(keyW, yc - row / 2), Size(w - keyW, row))
                    val octave = m % 12 == 0
                    if (octave || row >= 5 * px) drawLine(c.text.copy(alpha = if (octave) 0.16f else 0.04f), Offset(keyW, yc + row / 2), Offset(w, yc + row / 2), px)
                    // the keys: black ones shorter, a thin line between white ones
                    if (black && row >= 2 * px) drawRect(c.pianoBlack, Offset(0f, yc - row / 2), Size(keyW * 0.62f, row))
                    else if (row >= 3 * px && (m % 12 == 4 || m % 12 == 11)) drawLine(c.pianoLine, Offset(0f, yc - row / 2), Offset(keyW, yc - row / 2), px)
                    if (octave && row * 3 >= 11 * px) safeText(tc, "C${m / 12 - 1}", Offset(keyW + 3 * px, yc - 7 * px), small)
                }
                }
                drawLine(c.border, Offset(keyW, top), Offset(keyW, bottom), px)
                drawLine(c.border, Offset(0f, top), Offset(w, top), px)
            }
            val path = Path()
            var pen = false
            val i0 = max(0, (v0 / pitch.hop).toInt() - 1)
            val i1 = min(pitch.values.size - 1, (v1 / pitch.hop).toInt() + 1)
            // marking voicing: the unvoiced parts are shaded
            if (ed.vuvTool) {
                var from = -1
                for (i in i0..i1 + 1) {
                    val unv = i <= i1 && !(pitch.values[i] > 0f)
                    if (unv && from < 0) from = i
                    if (!unv && from >= 0) {
                        drawRect(c.text.copy(alpha = 0.08f), Offset(x(from * pitch.hop), top), Size(x(i * pitch.hop) - x(from * pitch.hop), bottom - top))
                        from = -1
                    }
                }
            }
            for (i in i0..i1) {
                val f = pitch.values[i]
                if (f <= 0f || f.isNaN()) { pen = false; continue }
                val xx = x(i * pitch.hop)
                val yy = y(f.toDouble()).coerceIn(top, bottom)
                if (pen) path.lineTo(xx, yy) else path.moveTo(xx, yy)
                pen = true
            }
            // a halo of the lane's own background keeps the curve readable over the spectrogram
            if (over) drawPath(path, c.laneBg.copy(alpha = 0.6f), style = Stroke(3.5f * px))
            drawPath(path, c.pitch, style = Stroke(1.8f * px))
            // the hand-drawn parts stand out; the analysed curve under them stays visible, faint
            val edits = ed.f0Edits
            val analysed = ed.pitch
            if (edits != null && analysed != null) {
                val under = Path()
                val drawn = Path()
                var penU = false
                var penD = false
                for (i in i0..i1) {
                    val e = edits.getOrNull(i) ?: Float.NaN
                    val xx = x(i * pitch.hop)
                    if (e.isNaN()) { penU = false; penD = false; continue }
                    val f = analysed.values.getOrNull(i) ?: 0f
                    if (f > 0f) { val yy = y(f.toDouble()).coerceIn(top, bottom); if (penU) under.lineTo(xx, yy) else under.moveTo(xx, yy); penU = true } else penU = false
                    if (e > 0f) { val yy = y(e.toDouble()).coerceIn(top, bottom); if (penD) drawn.lineTo(xx, yy) else drawn.moveTo(xx, yy); penD = true } else penD = false
                }
                drawPath(under, c.pitch.copy(alpha = 0.35f), style = Stroke(px, pathEffect = tc.dash(3 * px, 3 * px)))
                drawPath(drawn, c.accent, style = Stroke(2.4f * px))
            }
            // notes as bars at their pitch, so they can be checked against the curve
            val notes = ed.doc?.tiers?.firstOrNull { it is NoteTier } as? NoteTier
            if (notes != null) {
                val selNote = ed.selection as? Selection.Note
                val noteK = ed.doc?.tiers?.indexOf(notes) ?: -1
                for ((ni, n) in notes.notes.withIndex()) {
                    val m = n.pitch ?: continue
                    if (n.end < v0 || n.start > v1) continue
                    val yy = y(440.0 * kotlin.math.exp((m - 69) / 12.0 * kotlin.math.ln(2.0)))
                    if (yy < top || yy > bottom) continue
                    val isSel = selNote != null && selNote.tier == noteK && selNote.index == ni
                    val col = if (isSel) c.boundSelected else c.note
                    // in the piano roll a note is one semitone high
                    val bh = if (over) 6 * px else max(6 * px, ((bottom - top) / (ed.pitchHi - ed.pitchLo)).toFloat() - 2 * px)
                    drawRoundRect(col.copy(alpha = if (isSel) 0.9f else 0.5f), Offset(x(n.start), yy - bh / 2), Size(x(n.end) - x(n.start), bh),
                        androidx.compose.ui.geometry.CornerRadius(2 * px))
                    safeText(tc, mlabeler.core.format.NoteNames.format(m), Offset(x(n.start) + 2 * px, yy - 18 * px), small.copy(color = col))
                }
            }
        }
    }
    val power = ed.power
    if (layout.showPower && power != null && g.powerBottom > g.powerTop) {
        val top = g.powerTop
        val bottom = g.powerBottom
        drawRect(c.laneBg, Offset(0f, top), Size(w, bottom - top))
        drawLine(c.border, Offset(0f, top), Offset(w, top), px)
        val path = Path()
        val i0 = max(0, (v0 / power.hop).toInt() - 1)
        val i1 = min(power.values.size - 1, (v1 / power.hop).toInt() + 1)
        path.moveTo(x(i0 * power.hop), bottom)
        for (i in i0..i1) {
            val db = power.values[i].coerceIn(-60f, 0f)
            path.lineTo(x(i * power.hop), bottom - (db + 60f) / 60f * (bottom - top))
        }
        // the last frame starts a hop or two before the end of the sound: its level goes on to the end
        val lastT = i1 * power.hop
        val endT = if (i1 >= 0 && i1 == power.values.size - 1 && ed.duration - lastT in 0.0..3 * power.hop) ed.duration else lastT
        if (endT > lastT) path.lineTo(x(endT), bottom - (power.values[i1].coerceIn(-60f, 0f) + 60f) / 60f * (bottom - top))
        path.lineTo(x(endT), bottom)
        path.close()
        drawPath(path, c.wave.copy(alpha = 0.45f))
        // the drawn loudness over the analysed one
        val gains = ed.gainEdits
        if (gains != null) {
            val drawn = Path()
            var pen = false
            for (i in i0..i1) {
                val gdb = gains.getOrNull(i) ?: Float.NaN
                if (gdb.isNaN()) { pen = false; continue }
                val db = (power.values[i].coerceAtLeast(-60f) + gdb).coerceIn(-60f, 0f)
                val xx = x(i * power.hop)
                val yy = bottom - (db + 60f) / 60f * (bottom - top)
                if (pen) drawn.lineTo(xx, yy) else drawn.moveTo(xx, yy)
                if (i == i1 && endT > lastT) drawn.lineTo(x(endT), yy)
                pen = true
            }
            drawPath(drawn, c.accent, style = Stroke(2.2f * px))
        }
        safeText(tc, "dB", Offset(4 * px, top + 2 * px), small)
    }
}

/** Reference tiers: read-only, boundaries coloured by how far they are from the edited ones. */
internal fun DrawScope.drawReferences(
    ed: EditorState, g: Geom, c: Tokens, doc: LabelDoc, tc: TimelineCache,
    style: TextStyle, x: (Double) -> Float, tEnd: Double,
) {
    val px = density
    val w = size.width
    val refStyle = style.copy(color = c.muted)
    for ((n, pair) in ed.referenceTiers.withIndex()) {
        val (ri, ref) = pair
        val k = doc.tiers.size + n
        val top = g.tierTop(k)
        val bottom = top + g.tierH
        if (top >= size.height) break
        drawRect(c.bg.copy(alpha = if (g.overlay) 0.94f else 1f), Offset(0f, top), Size(w, g.tierH))
        drawLine(c.border, Offset(0f, top), Offset(w, top), px)
        // counted once for each version of the document, not for every frame
        val cmp = tc.compare(doc, ref)
        val deltas = cmp.deltas
        val mism = cmp.mismatch
        clipRect(0f, top, w, bottom) {
            // the name in the top left corner, the labels below it when there is room (as on the edited tiers)
            val label = ed.references[ri].name + " · " + ref.name
            val lay = tc.text(label, style.copy(fontSize = 10.sp, color = c.muted), single = false)
            val band = lay.size.height + 2 * px
            val roomy = g.tierH >= band + tc.text("Ag", refStyle).size.height + 2 * px
            val labelTop = if (roomy) top + band else top
            var firstText = Float.POSITIVE_INFINITY
            val first = ref.indexAt(ed.viewStart).let { if (it < 0) 0 else it }
            for (i in first until ref.size) {
                if (ref.startOf(i) > tEnd) break
                val a = x(ref.startOf(i))
                val b = x(ref.endOf(i))
                if (mism != null && mism[i]) drawRect(c.danger.copy(alpha = 0.16f), Offset(a, top), Size(b - a, g.tierH))
                val t = ref.texts[i]
                val va = max(a, 0f)
                val vb = min(b, size.width)
                if (t.isNotEmpty() && vb - va > 8 * px) {
                    val layout = tc.text(t, refStyle)
                    val shown = min(layout.size.width, (vb - va - 6 * px).toInt().coerceIn(1, 100_000))
                    val lx = va + (vb - va - shown) / 2
                    if (lx < firstText) firstText = lx
                    drawTextCut(layout, lx, labelTop + (bottom - labelTop - layout.size.height) / 2 - 2 * px, shown)
                }
            }
            var lastX = Float.NEGATIVE_INFINITY
            for (bi in first..ref.size) {
                val t = ref.bounds[bi]
                if (t > tEnd) break
                if (x(t) - lastX < 3 * px) continue
                lastX = x(t)
                val d = deltas?.getOrNull(bi)?.times(1000) ?: 0.0
                val col = when {
                    deltas == null -> c.muted
                    d < 10 -> c.ok
                    d < 30 -> c.warn
                    else -> c.danger
                }
                drawLine(col, Offset(x(t), top), Offset(x(t), bottom), 1.5f * px)
            }
            val nameW = lay.size.width + 6f * px
            if (roomy || firstText > 4 * px + nameW + 2 * px) {
                drawRect(c.bg.copy(alpha = 0.85f), Offset(4 * px, top + px), Size(nameW, lay.size.height + px.toFloat()))
                drawText(lay, topLeft = Offset(7 * px, top + px))
            }
        }
    }
}
