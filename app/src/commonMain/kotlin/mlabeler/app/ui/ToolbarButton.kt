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
import mlabeler.app.i18n.L
import mlabeler.app.theme.RoundedCornerShape
import mlabeler.app.theme.T

internal object BarStates {
    val on = L("on", "вкл.")
    val off = L("off", "выкл.")

    /** "Ripple — what it does  ·  on  ·  R": the name, for a toggle its state, and the key. */
    fun tip(a: BarAction): String = buildList {
        add(a.title)
        if (a.toggle) add(if (a.on) on() else off())
        if (a.keys.isNotEmpty()) add(a.keys)
    }.joinToString("  ·  ")
}

/**
 * A toolbar icon button, 32 dp (40 with big buttons): hover and press shade it with a short fade (as the motion
 * setting allows); a disabled one stays readable but faint. A toggle that is on gets an accent tint behind the
 * icon, the icon in the accent colour and a short accent bar under it, so it never reads as a hover.
 */
@Composable
internal fun BarIcon(a: BarAction, big: Boolean) {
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
    val tint = when {
        !a.enabled -> c.text.copy(alpha = 0.35f)
        solid -> c.onAccent
        on -> c.accent
        else -> c.text
    }
    Tip(BarStates.tip(a)) {
        Box(
            Modifier.size(if (big) 40.dp else 32.dp).clip(shape).background(bg)
                .then(if (solid) Modifier.border(c.borderWidth, c.border, shape) else Modifier)
                .hoverable(source)
                .clickable(enabled = a.enabled, interactionSource = source, indication = null, onClick = a.onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(a.icon, contentDescription = a.title, modifier = Modifier.size(18.dp), tint = tint)
            if (on) Box(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp).width(12.dp).height(2.dp)
                    .clip(RoundedCornerShape(1.dp)).background(if (solid) c.onAccent else c.accent),
            )
        }
    }
}
