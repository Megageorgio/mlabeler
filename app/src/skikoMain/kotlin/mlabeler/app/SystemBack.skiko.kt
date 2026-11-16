package mlabeler.app

import androidx.compose.runtime.Composable

/** Computers, iPhones and the web have no system Back button: Esc and the on-screen buttons are used. */
@Composable
actual fun SystemBack(enabled: Boolean, onBack: () -> Unit) = Unit
