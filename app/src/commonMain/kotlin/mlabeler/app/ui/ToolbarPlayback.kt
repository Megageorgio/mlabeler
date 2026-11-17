package mlabeler.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import mlabeler.app.state.EditorState
import mlabeler.app.state.Selection
import mlabeler.app.theme.T
import mlabeler.core.model.IntervalTier

/** Play: the one filled button of the bar, a circle in the accent colour (Stop while playing). */
@Composable
internal fun PlayButton(a: BarAction, big: Boolean) {
    val c = T.c
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    val pressed by source.collectIsPressedAsState()
    val bg by animatedColor(
        when {
            pressed -> lerp(c.accent, c.text, 0.18f)
            hovered -> lerp(c.accent, c.text, 0.10f)
            else -> c.accent
        },
        ms = 100,
    )
    Tip(BarStates.tip(a)) {
        Box(
            Modifier.size(if (big) 40.dp else 32.dp).clip(if (c.square) androidx.compose.ui.graphics.RectangleShape else CircleShape)
                .background(bg).hoverable(source)
                .clickable(interactionSource = source, indication = null, onClick = a.onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(a.icon, contentDescription = a.title, modifier = Modifier.size(16.dp), tint = c.onAccent)
        }
    }
}

/** The room the time readout asks for: a whole selection, "start – end · length". */
internal val TimeReadoutWidth = 196.dp

/** What the readout keeps on a narrow bar, where the editing tools need its room: one time ("0:01.234"). */
internal val TimeReadoutMin = 60.dp

/**
 * Where the cursor is (the playhead while playing), or for a selection "start – end · length". The times change on
 * every mouse move and frame: they are read only while drawing, so neither the bar nor this box is composed again
 * for them (UX spec A3). The box is as wide as the bar gives it (up to [TimeReadoutWidth]); a selection that does
 * not fit there drops its length, then shows the length alone, and is never drawn over the next control.
 */
@Composable
internal fun TimeReadout(ed: EditorState) {
    Recompositions.hit("Toolbar.readout")
    val c = T.c
    val measurer = rememberTextMeasurer()
    val style = TextStyle(color = c.text, fontSize = 12.sp, fontFeatureSettings = "tnum")
    val muted = style.copy(color = c.muted)
    Box(Modifier.width(TimeReadoutWidth).height(20.dp).clipToBounds().drawBehind {
        val (main, extra) = readout(ed)
        val a = measurer.measure(main, style, maxLines = 1, softWrap = false)
        val y = (size.height - a.size.height) / 2f
        val b = if (extra.isEmpty()) null else measurer.measure(extra, muted, maxLines = 1, softWrap = false)
        when {
            b == null || a.size.width + b.size.width <= size.width -> {
                drawText(a, topLeft = androidx.compose.ui.geometry.Offset(0f, y))
                if (b != null) drawText(b, topLeft = androidx.compose.ui.geometry.Offset(a.size.width.toFloat(), y))
            }
            a.size.width <= size.width -> drawText(a, topLeft = androidx.compose.ui.geometry.Offset(0f, y))
            else -> drawText(measurer.measure(extra.trimStart(' ', '·'), style, maxLines = 1, softWrap = false), topLeft = androidx.compose.ui.geometry.Offset(0f, y))
        }
    })
}

/** The text of [TimeReadout]: the time or the span, and (muted) the length. */
internal fun readout(ed: EditorState): Pair<String, String> {
    if (ed.playing) ed.playhead?.let { return formatTime(it) to "" }
    val span = ed.range ?: (ed.selection as? Selection.Interval)?.ref?.let { r ->
        (ed.doc?.tiers?.getOrNull(r.tier) as? IntervalTier)?.takeIf { r.index < it.size }?.let { it.startOf(r.index) to it.endOf(r.index) }
    }
    if (span != null) return "${formatTime(span.first)} – ${formatTime(span.second)}" to "  ·  ${formatMs(span.second - span.first)}"
    return (ed.cursor?.let { formatTime(it) } ?: "–") to ""
}
