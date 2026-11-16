@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package mlabeler.app

import kotlinx.cinterop.*
import platform.AVFAudio.*
import platform.Foundation.*
import platform.darwin.NSObjectProtocol

internal fun checkAppleAudio(operation: String, action: (CPointer<ObjCObjectVar<NSError?>>) -> Boolean) = memScoped {
    val error = alloc<ObjCObjectVar<NSError?>>()
    error.value = null
    check(action(error.ptr)) { "$operation: ${error.value?.localizedDescription ?: "audio device is unavailable"}" }
}

/** One process-wide session: playing a guide must not disable an already active microphone. Accessed on main. */
internal object AppleAudioSession {
    private data class Owner(val recording: Boolean, val stop: () -> Unit)
    private val owners = mutableMapOf<Any, Owner>()
    private val observers = mutableListOf<NSObjectProtocol>()
    private var active = false
    private var activeCategory: String? = null
    /** Bumped to call off a deactivation that is waiting. */
    private var idleTicket = 0L

    fun acquire(owner: Any, recording: Boolean, stop: () -> Unit) {
        observeInterruptions()
        owners[owner] = Owner(recording, stop)
        try { configure() } catch (e: Exception) { owners.remove(owner); runCatching { configure() }; throw e }
    }

    fun release(owner: Any) {
        if (owners.remove(owner) != null) runCatching { configure() }
    }

    private fun configure() {
        val session = AVAudioSession.sharedInstance()
        val ticket = ++idleTicket
        if (owners.isEmpty()) {
            // let go of the audio a moment later: short previews one after another (dragging the playhead) would
            // otherwise switch the session off and on each time, which is slow and can fail as "busy"
            if (!active) return
            platform.darwin.dispatch_after(
                platform.darwin.dispatch_time(platform.darwin.DISPATCH_TIME_NOW, 1_500_000_000L),
                platform.darwin.dispatch_get_main_queue(),
            ) {
                if (ticket == idleTicket && owners.isEmpty() && active) {
                    active = false
                    // other apps' audio (music) may go on again
                    runCatching { checkAppleAudio("Deactivate audio") { session.setActive(false, withOptions = AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation, error = it) } }
                }
            }
            return
        }
        val recording = owners.values.any { it.recording }
        val category = if (recording) AVAudioSessionCategoryPlayAndRecord else AVAudioSessionCategoryPlayback
        if (session.category != category) checkAppleAudio("Configure audio") {
            session.setCategory(category, withOptions = if (recording)
                AVAudioSessionCategoryOptionDefaultToSpeaker or AVAudioSessionCategoryOptionAllowBluetooth else 0uL, error = it)
        }
        if (!active || activeCategory != category) {
            checkAppleAudio("Activate audio") { session.setActive(true, it) }
            active = true
            activeCategory = category
        }
    }

    private fun observeInterruptions() {
        if (observers.isNotEmpty()) return
        val center = NSNotificationCenter.defaultCenter
        observers += center.addObserverForName(AVAudioSessionInterruptionNotification, null, NSOperationQueue.mainQueue) { n ->
            // InterruptionType.began = 1. Do not resume recording without the user's action.
            // the system deactivated the session: it is activated again by the next play or take
            if ((n?.userInfo?.get(AVAudioSessionInterruptionTypeKey) as? NSNumber)?.longLongValue == 1L) { active = false; stopAll() }
        }
        observers += center.addObserverForName(AVAudioSessionMediaServicesWereResetNotification, null, NSOperationQueue.mainQueue) { active = false; stopAll() }
    }

    private fun stopAll() {
        val callbacks = owners.values.map { it.stop }
        NSOperationQueue.mainQueue.addOperationWithBlock { callbacks.forEach { it() } }
    }

    fun watch(engine: AVAudioEngine, stop: () -> Unit): NSObjectProtocol =
        NSNotificationCenter.defaultCenter.addObserverForName(AVAudioEngineConfigurationChangeNotification, engine, NSOperationQueue.mainQueue) {
            // Teardown inside the engine's notification handler can deadlock. Defer another queue turn.
            NSOperationQueue.mainQueue.addOperationWithBlock { stop() }
        }

    fun unwatch(observer: NSObjectProtocol?) { observer?.let { NSNotificationCenter.defaultCenter.removeObserver(it) } }
}
