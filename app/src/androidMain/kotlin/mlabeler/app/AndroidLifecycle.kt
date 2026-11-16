package mlabeler.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import mlabeler.app.state.AppState

/**
 * When the app goes to the background its labels, takes and lyrics are saved, as on iPhone: Android may end a
 * background app at any time to free memory (on an older phone that is often within minutes), and changes that
 * were only in memory would be lost. It also tells [AppVisibility] whether the app is on screen.
 */
@Composable
internal fun AndroidLifecycle(app: AppState) {
    val owner = LocalLifecycleOwner.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    DisposableEffect(owner, app) {
        var saving: Job? = null
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> AppVisibility.foreground = true
                Lifecycle.Event.ON_STOP -> {
                    AppVisibility.foreground = false
                    // the system file picker also sends the app to the background: nothing is stopped then
                    if (!DocumentPicker.picking && saving?.isActive != true) {
                        saving = scope.launch { runCatching { app.preserveSession() } }
                    }
                }
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
}
