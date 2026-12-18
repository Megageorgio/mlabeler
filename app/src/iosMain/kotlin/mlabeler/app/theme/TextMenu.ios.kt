package mlabeler.app.theme

import androidx.compose.runtime.Composable

@Composable
actual fun ThemedTextMenu(tokens: Tokens, content: @Composable () -> Unit) = content()
