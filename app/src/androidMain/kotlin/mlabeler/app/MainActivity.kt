package mlabeler.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge

class MainActivity : ComponentActivity() {
    private val documentLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
        DocumentPicker.complete(result.data.takeIf { result.resultCode == RESULT_OK })
    }
    private var micCallback: ((Boolean) -> Unit)? = null
    private var appState: mlabeler.app.state.AppState? = null
    private val micLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { ok ->
        micCallback?.invoke(ok)
        micCallback = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AndroidContext.init(applicationContext)
        AndroidContext.activity = this
        DocumentPicker.launch = { documentLauncher.launch(it) }
        // a crash leaves its report for the next start
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        if (previous !is CrashHandler) Thread.setDefaultUncaughtExceptionHandler(CrashHandler(previous))
        // draw under the camera cutout too: the whole screen is used
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            window.attributes.layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        AndroidContext.askMic = { cb -> micCallback = cb; micLauncher.launch(android.Manifest.permission.RECORD_AUDIO) }
        enableEdgeToEdge()
        setContent {
            val app = rememberAppState()
            androidx.compose.runtime.DisposableEffect(app) {
                appState = app
                onDispose { if (appState === app) appState = null }
            }
            AndroidLifecycle(app)
            App(app)
        }
    }

    /** The system is short of memory: what the app can make again is let go instead of being killed. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // (not on merely being hidden: the undo steps of other files stay while the phone has room)
        @Suppress("DEPRECATION")
        if (level >= TRIM_MEMORY_BACKGROUND || level == TRIM_MEMORY_RUNNING_LOW || level == TRIM_MEMORY_RUNNING_CRITICAL) appState?.trimMemory()
    }

    override fun onDestroy() {
        if (AndroidContext.activity === this) {
            AndroidContext.activity = null
            DocumentPicker.launch = null
            DocumentPicker.complete(null)
        }
        super.onDestroy()
    }
}

private class CrashHandler(private val next: Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
    override fun uncaughtException(t: Thread, e: Throwable) {
        CrashLog.write(e.stackTraceToString())
        next?.uncaughtException(t, e)
    }
}
