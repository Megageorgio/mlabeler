package mlabeler.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import mlabeler.app.theme.RoundedCornerShape
import mlabeler.app.theme.T
/**
 * The labelled style: every button the same width, the icon with its name under it on one line, the same states
 * as [BarIcon] (hover and press fades, faint when disabled, a toggle on with an accent tint and bar). Play keeps
 * its filled accent circle above its name.
 */
@Composable
internal fun BarLabelled(a: BarAction, big: Boolean) {
    val c = T.c
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    val pressed by source.collectIsPressedAsState()
    val shape = RoundedCornerShape(c.radius)
    val on = a.toggle && a.on
    val solid = on && c.square
    val bg by animatedColor(
        when {
            solid -> c.accent
            on && pressed && a.enabled -> c.accent.copy(alpha = 0.28f)
            on && hovered && a.enabled -> c.accent.copy(alpha = 0.22f)
            on -> c.accent.copy(alpha = 0.16f)
            pressed && a.enabled -> c.text.copy(alpha = 0.14f)
            hovered && a.enabled -> c.text.copy(alpha = 0.08f)
            else -> Color.Transparent
        },
        ms = 100,
    )
    val fg = when {
        !a.enabled -> c.text.copy(alpha = 0.35f)
        solid -> c.onAccent
        on -> c.accent
        else -> c.text
    }
    Tip(BarStates.tip(a)) {
        androidx.compose.foundation.layout.Column(
            Modifier.width(labelledWidth(big)).height(labelledHeight(big)).clip(shape).background(bg).hoverable(source)
                .clickable(enabled = a.enabled, interactionSource = source, indication = null, onClick = a.onClick)
                .padding(horizontal = 2.dp, vertical = 3.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
        ) {
            if (a.primary) Box(
                Modifier.size(if (big) 24.dp else 20.dp).clip(if (c.square) androidx.compose.ui.graphics.RectangleShape else androidx.compose.foundation.shape.CircleShape)
                    .background(if (pressed) androidx.compose.ui.graphics.lerp(c.accent, c.text, 0.18f) else if (hovered) androidx.compose.ui.graphics.lerp(c.accent, c.text, 0.1f) else c.accent),
                contentAlignment = Alignment.Center,
            ) { Icon(a.icon, contentDescription = a.title, modifier = Modifier.size(if (big) 14.dp else 12.dp), tint = c.onAccent) }
            else Icon(a.icon, contentDescription = a.title, modifier = Modifier.size(if (big) 20.dp else 16.dp), tint = fg)
            androidx.compose.material3.Text(
                a.label(), color = fg, fontSize = if (big) 11.sp else 10.sp, maxLines = 1, softWrap = false,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp),
            )
            if (on) Box(Modifier.padding(top = 1.dp).width(12.dp).height(2.dp).clip(RoundedCornerShape(1.dp)).background(if (solid) c.onAccent else c.accent))
        }
    }
}

// as wide as the longest usual name ("Разрезать", "Autolabel") at the label's size
internal fun labelledWidth(big: Boolean) = if (big) 62.dp else 56.dp
internal fun labelledHeight(big: Boolean) = if (big) 50.dp else 40.dp

/**
 * A small dropdown on the bar (the language of quick labelling, the speed): its value in a hairline frame with ▾,
 * and in the labelled style its name under it, in a slot as wide as a button.
 */
@Composable
internal fun BarDropdown(value: String, label: String, hint: String, labels: Boolean, big: Boolean, accent: Boolean = false, onClick: () -> Unit) {
    val c = T.c
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    val shape = RoundedCornerShape(c.radius)
    val frame by animatedColor(if (hovered) c.text.copy(alpha = 0.45f) else c.border, ms = 100)
    Tip(hint) {
        val chip = @Composable {
            androidx.compose.foundation.layout.Row(
                Modifier.height(22.dp).clip(shape).border(c.borderWidth, frame, shape).background(if (hovered) c.text.copy(alpha = 0.06f) else Color.Transparent)
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                androidx.compose.material3.Text(value, color = if (accent) c.accent else c.text, fontSize = 12.sp, maxLines = 1, softWrap = false)
                androidx.compose.material3.Text(" ▾", color = c.muted, fontSize = 10.sp)
            }
        }
        val m = Modifier.hoverable(source).clickable(interactionSource = source, indication = null, onClick = onClick)
        if (labels) androidx.compose.foundation.layout.Column(
            m.width(labelledWidth(big)).height(labelledHeight(big)).padding(vertical = 3.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
        ) {
            chip()
            androidx.compose.material3.Text(label, color = c.text, fontSize = if (big) 11.sp else 10.sp, maxLines = 1, softWrap = false,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
        } else Box(m.height(if (big) 40.dp else 32.dp).padding(horizontal = 2.dp), contentAlignment = Alignment.Center) { chip() }
    }
}
