@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package mlabeler.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import kotlinx.coroutines.*
import mlabeler.app.state.AppState
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationDidReceiveMemoryWarningNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIBackgroundTaskInvalid

/** Finish pending atomic saves within the system's background grace period, without blocking UIKit. */
@Composable
internal fun AppleLifecycle(app: AppState) {
    DisposableEffect(app) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        var saving: Job? = null
        val center = NSNotificationCenter.defaultCenter
        val foreground = center.addObserverForName(UIApplicationWillEnterForegroundNotification, null, NSOperationQueue.mainQueue) {
            AppVisibility.foreground = true
        }
        // iOS ends an app that keeps using too much after this warning: what can be made again is let go
        val memory = center.addObserverForName(UIApplicationDidReceiveMemoryWarningNotification, null, NSOperationQueue.mainQueue) {
            app.trimMemory()
        }
        val observer = center.addObserverForName(UIApplicationDidEnterBackgroundNotification, null, NSOperationQueue.mainQueue) {
            AppVisibility.foreground = false
            if (saving?.isActive != true) {
                val application = UIApplication.sharedApplication
                var task = UIBackgroundTaskInvalid
                task = application.beginBackgroundTaskWithName("Save project") { saving?.cancel() }
                saving = scope.launch {
                    try { app.preserveSession() }
                    finally {
                        if (task != UIBackgroundTaskInvalid) application.endBackgroundTask(task)
                    }
                }
            }
        }
        onDispose {
            center.removeObserver(observer)
            center.removeObserver(foreground)
            center.removeObserver(memory)
            // Keep a save already in flight alive until it releases its UIKit background task.
            val pending = saving
            if (pending?.isActive == true) pending.invokeOnCompletion { scope.cancel() } else scope.cancel()
        }
    }
}
