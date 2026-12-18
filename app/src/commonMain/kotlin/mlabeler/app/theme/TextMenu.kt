package mlabeler.app.theme

import androidx.compose.runtime.Composable

/** The right-click menu of text fields (cut, copy, paste) in the colours of the theme, where the program draws it itself. */
@Composable
expect fun ThemedTextMenu(tokens: Tokens, content: @Composable () -> Unit)
