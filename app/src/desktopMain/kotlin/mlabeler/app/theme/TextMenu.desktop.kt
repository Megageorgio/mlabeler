package mlabeler.app.theme

import androidx.compose.foundation.DefaultContextMenuRepresentation
import androidx.compose.foundation.LocalContextMenuRepresentation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember

@Composable
actual fun ThemedTextMenu(tokens: Tokens, content: @Composable () -> Unit) {
    val menu = remember(tokens.popup, tokens.text, tokens.popupAlt) {
        DefaultContextMenuRepresentation(backgroundColor = tokens.popup, textColor = tokens.text, itemHoverColor = tokens.popupAlt)
    }
    CompositionLocalProvider(LocalContextMenuRepresentation provides menu, content = content)
}
