package mlabeler.app.state


import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import mlabeler.app.Platform
import mlabeler.app.i18n.Lang
import mlabeler.core.io.PlatformFs
import mlabeler.core.io.Workspace

private val crashedT = mlabeler.app.i18n.L(
    "Last time the program closed because of an error. The report is under “Details”; sending it to the author helps to fix it.",
    "В прошлый раз программа закрылась из-за ошибки. Отчёт — в «Подробнее»; если отправить его автору, это поможет её исправить.")

/** [accent]: drawn in the theme's accent colour (something was done for the user, not an error). */
data class Message(val text: String, val error: Boolean, val id: Long, val action: String? = null, val onAction: (() -> Unit)? = null, val accent: Boolean = false) {
    /** The first meaningful line, for the short message. */
    val headline: String get() = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.endsWith(":") }
        ?: text.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: text
    // (a message ending with ":" lost what came after it)
    val hasDetails: Boolean get() = text.trim().contains('\n') || text.length > 160 || text.trimEnd().endsWith(":")
}

private val playbackFailedT = mlabeler.app.i18n.L(
    "The sound couldn't be played: {0}. Check the output device and try again.",
    "Не удалось воспроизвести звук: {0}. Проверьте устройство вывода и попробуйте ещё раз.",
)
private const val SETTINGS_DELAY = 500L
private val dropOnlyAudio = mlabeler.app.i18n.L("Drop a recording or a folder", "Перетащите запись или папку")
private val dropOtherAudio = mlabeler.app.i18n.L("Turn on other audio formats in Settings → General to open these", "Чтобы открывать такие файлы, включите другие форматы в Настройках → Общие")

class AppState(private val scope: CoroutineScope) {
    var settings by mutableStateOf(AppSettings.load())
        private set
    var editor by mutableStateOf<EditorState?>(null)
        private set
    var message by mutableStateOf<Message?>(null)
        private set
    var showSettings by mutableStateOf(false)
    /** Settings page to open with ("keys", "about", …); empty = the first. */
    var settingsPage by mutableStateOf("")
    var showCommands by mutableStateOf(false)
    var showBatchRename by mutableStateOf(false)
    /** The recording whose rename or removal is being asked about (index in the file list). */
    var renamingFile by mutableStateOf<Int?>(null)
    var trashingFile by mutableStateOf<Int?>(null)
    var mergingFiles by mutableStateOf(false)
    var trashingPicked by mutableStateOf(false)
    /** A name to rename everywhere, filled into the bulk renaming when it opens from an entry's menu. */
    var batchRenameFrom: String? = null
    var showSegments by mutableStateOf(false)
    var showWorkspace by mutableStateOf(false)
    var showAutolabel by mutableStateOf(false)
    var showCleanup by mutableStateOf(false)
    /** Panels show move/hide buttons (View → Arrange panels). */
    var arrangePanels by mutableStateOf(false)
    var showHelp by mutableStateOf(false)
    /** The tip of the day: at start (once the first-start choice is made, unless turned off) or from Help. */
    var showTips by mutableStateOf(settings.setupDone && settings.tipsAtStart)
    var showAutoOto by mutableStateOf(false)
    var showOtoReadiness by mutableStateOf(false)
    var showPlugins by mutableStateOf(false)
    var showImport by mutableStateOf(false)
    var showDsExport by mutableStateOf(false)
    var showSummary by mutableStateOf(false)
    var showPhonemeCuts by mutableStateOf(false)
    var showRefine by mutableStateOf(false)
    var showModelCompare by mutableStateOf(false)
    var showConvert by mutableStateOf(false)
    var showResynth by mutableStateOf(false)
    var showUst by mutableStateOf(false)
    var showNfc by mutableStateOf(false)
    var showNiao by mutableStateOf(false)
    /** The words of an aligner model being looked at (unknown ones and its own words). */
    var wordsCheck by mutableStateOf<mlabeler.app.ui.WordsCheck?>(null)
    var showUnitsOverview by mutableStateOf(false)
    var showSoundCheck by mutableStateOf(false)
    val toolkit = mlabeler.app.toolkit.ToolkitManager(this, scope)
    val updater = Updater(this, scope)
    /** The time spent labelling, per folder and recording. */
    val workTimer = WorkTimer(this, scope)
    var plugins by mutableStateOf<List<mlabeler.app.plugins.Plugin>>(emptyList())
        private set

    fun pluginDirs(): List<String> = listOfNotNull(
        mlabeler.core.io.Paths.join(Platform.dataDir(), "plugins"),
        editor?.workspace?.metaDir?.let { mlabeler.core.io.Paths.join(it, "plugins") },
    )

    fun reloadPlugins() {
        plugins = mlabeler.app.plugins.Plugins.load(pluginDirs())
    }

    fun pluginParams(p: mlabeler.app.plugins.Plugin): Map<String, kotlinx.serialization.json.JsonElement> {
        val saved = settings.pluginParams[p.info.name]?.let { runCatching { kotlinx.serialization.json.Json.parseToJsonElement(it) as kotlinx.serialization.json.JsonObject }.getOrNull() }
        return p.info.parameters.associate { it.name to (saved?.get(it.name) ?: it.default) }
    }

    /** Runs a plugin on the open file or oto.ini and applies the result as one undo step. */
    fun runPlugin(p: mlabeler.app.plugins.Plugin, params: Map<String, kotlinx.serialization.json.JsonElement>) {
        val ed = editor ?: return
        update { it.copy(pluginParams = it.pluginParams + (p.info.name to kotlinx.serialization.json.JsonObject(params).toString())) }
        scope.launch {
            try {
                val oto = p.info.target == "oto"
                val ctx = pluginContext(ed, oto)
                val r = mlabeler.app.plugins.Plugins.run(p, params, if (oto) null else ed.doc, if (oto) ed.oto.entries else null, ed.item?.name ?: "", ed.duration, ctx)
                r.doc?.let { d -> ed.updateDocShowingChanges { mlabeler.core.edit.Edits.fitToDuration(d, ed.duration) } }
                r.entries?.let { ed.oto.replaceAll(it) }
                // marks the script changed
                val it0 = ed.item
                if (!oto && it0 != null && r.marks != null && r.marks != ctx.marks) ed.setMarks(it0) { r.marks }
                if (oto && r.entries != null && r.entryMarks != null) {
                    for ((e, m) in r.entries.zip(r.entryMarks)) if (ed.oto.marks(e) != m) ed.oto.setMarks(e) { m }
                }
                if (r.written.isNotEmpty()) { ed.labelsChangedOnDisk(); ed.rescan() }
                r.play?.let { (a, b) -> if (b > a) ed.play(a.coerceAtLeast(0.0), b.coerceAtMost(ed.duration)) }
                val text = listOfNotNull(r.report, r.logs.takeIf { it.isNotEmpty() }?.joinToString("\n")).joinToString("\n")
                message(text.ifEmpty { mlabeler.app.i18n.S.pluginDone() })
            } catch (e: Exception) {
                message(e.message ?: e.toString(), error = true)
            }
        }
    }
    private var donePlayer: mlabeler.app.AudioOut? = null

    /** Long work that began at [since] (ms) ended: the sound of [DoneSoundSettings] when it took long enough. */
    fun workFinished(since: Long) {
        val s = settings.doneSound
        if (!s.enabled || s.path.isBlank()) return
        if (kotlin.time.Clock.System.now().toEpochMilliseconds() - since < s.minSeconds * 1000L) return
        playDoneSound()
    }

    /** Plays the sound of [DoneSoundSettings] (also to try it in the settings). */
    fun playDoneSound() {
        val path = settings.doneSound.path
        if (path.isBlank()) return
        scope.launch {
            runCatching {
                val a = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    AudioFiles.readOrNull(mlabeler.core.io.PlatformFs, path)
                } ?: return@launch
                val p = donePlayer ?: mlabeler.app.AudioOut().also { donePlayer = it }
                p.stop()
                p.play(a, 0, a.samples.size, false)
            }.onFailure { message(it.message ?: it.toString(), error = true) }
        }
    }

    /** What a plugin sees of the open folder: its files with their marks, the open file's marks and pitch. */
    fun pluginContext(ed: EditorState, oto: Boolean): mlabeler.app.plugins.PluginContext {
        val files = ed.items.map { f ->
            val m = ed.marks(f)
            kotlinx.serialization.json.buildJsonObject {
                put("name", kotlinx.serialization.json.JsonPrimitive(f.name)); put("path", kotlinx.serialization.json.JsonPrimitive(ed.workspace.relative(f.audioPath)))
                put("labelled", kotlinx.serialization.json.JsonPrimitive(f.labelPath != null))
                put("done", kotlinx.serialization.json.JsonPrimitive(m.done)); put("star", kotlinx.serialization.json.JsonPrimitive(m.star))
                put("tag", kotlinx.serialization.json.JsonPrimitive(m.tag))
            }
        }
        return mlabeler.app.plugins.PluginContext(
            folder = ed.workspace.root,
            files = files,
            marks = if (oto) null else ed.item?.let { ed.marks(it) },
            entryMarks = if (oto) ed.oto.entries.map { ed.oto.marks(it) } else null,
            pitch = ed.pitchCurve,
            language = mlabeler.app.i18n.Lang.current,
            platform = Platform.name,
            backup = { path -> ed.workspace.backupCopy(path) },
        )
    }

    /** A labels plugin tried on many files, waiting to be applied (shown in the plugins dialog). */
    var pluginBatch by mutableStateOf<PluginBatch?>(null)

    /** Tries a labels plugin on [files] and shows what it would change; nothing is written yet. */
    fun checkPluginOnFiles(p: mlabeler.app.plugins.Plugin, params: Map<String, kotlinx.serialization.json.JsonElement>, files: List<mlabeler.core.io.Item>) {
        val ed = editor ?: return
        update { it.copy(pluginParams = it.pluginParams + (p.info.name to kotlinx.serialization.json.JsonObject(params).toString())) }
        pluginBatch?.cancel()
        pluginBatch = PluginBatch(p, params, files).also { it.check(ed, scope) }
    }

    fun closePluginBatch() {
        pluginBatch?.cancel()
        pluginBatch = null
    }

    var recorder by mutableStateOf<mlabeler.app.recorder.RecorderState?>(null)
        private set

    private fun launchFileAction(action: suspend () -> Unit) = scope.launch {
        try { action() } catch (e: Exception) {
            if (e is CancellationException) throw e
            message(e.message ?: e.toString(), error = true)
        }
    }

    /** Opens the recorder for [folder] (saving the editor's changes first). */
    fun openRecorder(folder: String) {
        if (!PlatformFs.isDirectory(folder)) return
        launchFileAction {
            if (!preserveSession()) return@launchFileAction
            recorder?.close()
            if (karaoke?.close() == false) return@launchFileAction
            karaoke = null
            recorder = mlabeler.app.recorder.RecorderState(folder, this@AppState, scope)
        }
    }

    var karaoke by mutableStateOf<mlabeler.app.recorder.KaraokeState?>(null)
        private set

    /** Opens singing along the songs of [folder]. */
    fun openKaraoke(folder: String) {
        if (!PlatformFs.isDirectory(folder)) return
        launchFileAction {
            if (!preserveSession()) return@launchFileAction
            recorder?.close()
            if (karaoke?.close() == false) return@launchFileAction
            recorder = null
            karaoke = mlabeler.app.recorder.KaraokeState(folder, this@AppState, scope)
        }
    }

    fun closeKaraoke() {
        val current = karaoke ?: return
        if (!current.close()) return
        scope.launch { if (current.awaitSaves() && karaoke === current) karaoke = null }
    }

    fun closeRecorder() {
        val current = recorder ?: return
        current.close()
        scope.launch {
            if (current.awaitSaves() && recorder === current) {
                recorder = null
                editor?.rescan()
            }
        }
    }
    /** Set while the in-app folder browser is open for a pick. */
    var folderPick by mutableStateOf<((String) -> Unit)?>(null)

    /** Asks for a folder: the system dialog where there is one, else the built-in browser. */
    fun pickFolder(title: String, onPick: (String) -> Unit) {
        if (mlabeler.app.Platform.hasNativeFolderPicker) {
            val start = editor?.workspace?.root?.let { mlabeler.core.io.Paths.parent(it) }
                ?: settings.recent.firstOrNull()?.let { mlabeler.core.io.Paths.parent(it) }
            scope.launch {
                try {
                    val picked = withContext(Dispatchers.Default) { Platform.pickFolderNative(title, start) }
                    picked?.let(onPick)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    message(e.message ?: e.toString(), error = true)
                }
            }
        } else {
            folderPick = onPick
        }
    }
    private var messageJob: Job? = null
    private var counter = 0L

    init {
        // phones start smaller: the same sizes as on a desktop look oversized there
        if (Platform.isMobile && !settings.scaleChosen) settings = settings.copy(scale = 0.8f)
        runCatching { mlabeler.app.theme.ThemeFiles.load(Platform.dataDir()) }
        mlabeler.app.ui.Keymap.load(settings.keymap)
        applyAudioFormats(settings)
        PlaybackFades.enabled = settings.edit.playbackFades
        Lang.current = settings.language.ifEmpty { Platform.systemLanguage }.let { l -> if (Lang.available.any { it.first == l }) l else "en" }
        if (settings.setupDone) updater.checkAtStart()
        followPresence(scope)
        // a failure on the audio thread is told here (it used to go only to the system log)
        mlabeler.app.PlaybackProblems.report = { e ->
            scope.launch { message(playbackFailedT.format(e.message ?: e.toString()), error = true) }
        }
    }

    /** Shows the report of a crash of the previous run (once). */
    fun showCrashReport() {
        mlabeler.app.CrashLog.take()?.let { message(crashedT() + "\n\n" + it, error = true) }
    }

    fun update(transform: (AppSettings) -> AppSettings) {
        var s = transform(settings)
        if (s.scale != settings.scale) s = s.copy(scaleChosen = true)
        if (s == settings) return
        val formatsChanged = s.otherAudio != settings.otherAudio
        settings = s
        PlaybackFades.enabled = s.edit.playbackFades
        if (s.language.isNotEmpty()) Lang.current = s.language
        if (formatsChanged) { applyAudioFormats(s); editor?.rescan() }
        saveSettingsLater()
    }

    // Settings reach the disk SETTINGS_DELAY ms after the last change, off the UI thread (drags change them on every
    // move); [flushSettings] writes at once when the program closes or goes to the background.
    private var settingsVersion = 0
    private var savedSettingsVersion = 0
    private var settingsSave: Job? = null
    private var settingsWriting = false
    private var flushAfterWrite = false

    private fun saveSettingsLater() {
        settingsVersion++
        // a write under way looks again when it ends
        if (settingsWriting) return
        settingsSave?.cancel()
        settingsSave = scope.launch { delay(SETTINGS_DELAY); writeSettings() }
    }

    private suspend fun writeSettings() {
        val v = settingsVersion
        if (v == savedSettingsVersion) return
        val s = settings
        settingsWriting = true
        try {
            // not cancelled halfway: two writes of the file at once would spoil it
            withContext(NonCancellable + Dispatchers.Default) { AppSettings.save(s) }
            savedSettingsVersion = maxOf(savedSettingsVersion, v)
        } finally {
            settingsWriting = false
            // asked to write while this one ran (the program closing): at once, even when the scope is gone
            if (flushAfterWrite) flushSettingsNow()
        }
        if (savedSettingsVersion != settingsVersion) settingsSave = scope.launch { delay(SETTINGS_DELAY); writeSettings() }
    }

    /** Writes the settings now if a change is still waiting (after a write already under way). */
    suspend fun flushSettings() {
        if (settingsWriting) settingsSave?.join()
        flushSettingsNow()
    }

    /** [flushSettings] without waiting: with a write under way, the rest is written right after it. */
    private fun flushSettingsNow() {
        if (settingsWriting) { flushAfterWrite = true; return }
        flushAfterWrite = false
        settingsSave?.cancel()
        settingsSave = null
        if (settingsVersion == savedSettingsVersion) return
        AppSettings.save(settings)
        savedSettingsVersion = settingsVersion
    }

    private fun applyAudioFormats(s: AppSettings) {
        mlabeler.core.io.AudioFormats.accepted = if (s.otherAudio) mlabeler.core.io.ALL_AUDIO_EXTENSIONS else setOf("wav")
    }

    /** Bumped when the user's environment files change, so lists reload. */
    var environmentsVersion by mutableStateOf(0)
        private set

    private var userEnvironments: List<EnvironmentEntry>? = null
    private var userEnvironmentsVersion = -1

    /**
     * The environments for lists and menus: the user's files are read again only when [environmentsVersion]
     * changes or after [refreshEnvironments], never while composing on every change of the labels.
     */
    fun environments(): List<EnvironmentEntry> {
        val version = environmentsVersion
        val user = userEnvironments?.takeIf { userEnvironmentsVersion == version }
            ?: Environments.user().also { userEnvironments = it; userEnvironmentsVersion = version }
        // built-ins are made here: their titles follow the language
        return Environments.builtIns() + user
    }

    /** The user's environment files may have changed outside the program: read them when next asked (a menu opens). */
    fun refreshEnvironments() {
        userEnvironments = null
    }

    fun applyEnvironment(id: String) {
        val e = Environments.byId(id) ?: return
        update { Environments.apply(it, e) }
    }

    fun saveEnvironment(name: String) {
        val n = name.trim().ifEmpty { return }
        runCatching { Environments.saveCurrent(settings, n) }
            .onSuccess { id -> update { it.copy(environment = id) }; environmentsVersion++; message(mlabeler.app.i18n.S.environmentSaved.format(n)) }
            .onFailure { message(it.message ?: it.toString(), error = true) }
    }

    fun deleteEnvironment(id: String) {
        Environments.delete(id)
        if (settings.environment == id) update { it.copy(environment = "basic") }
        environmentsVersion++
    }

    /** Full text of an error opened from its message, or null. */
    var errorDetails by mutableStateOf<String?>(null)

    /** A short message; with [action] it has a button (e.g. "Bring back") that runs [onAction] and closes it. */
    fun message(text: String, error: Boolean = false, accent: Boolean = false, action: String? = null, onAction: (() -> Unit)? = null) {
        // messages name the undo key as Ctrl+Z: shown as it really is here (⌘Z on a Mac, or the user's own key)
        val undoKey = mlabeler.app.ui.Commands.undo.keyLabel
        val shown = if (undoKey.isNotEmpty() && undoKey != "Ctrl+Z") text.replace("Ctrl+Z", undoKey) else text
        val m = Message(shown, error, ++counter, action.takeIf { onAction != null }, onAction, accent)
        message = m
        messageJob?.cancel()
        // an error with more to read stays until it is closed
        if (error && m.hasDetails) return
        messageJob = scope.launch {
            // a message with a button stays long enough to reach for it
            delay(if (error) 8000 else if (m.onAction != null) 6000 else 2500)
            if (message?.id == m.id) message = null
        }
    }

    /** Runs the button of the message shown and closes it. */
    fun messageAction() {
        val m = message ?: return
        message = null
        m.onAction?.invoke()
    }

    fun dismissMessage() {
        message = null
    }

    private var openingJob: Job? = null
    private var openingSequence = 0
    var openingFolder by mutableStateOf(false)
        private set

    fun openFolder(path: String, recordingPath: String? = null) {
        if (!closeFolder()) return
        val sequence = ++openingSequence
        openingFolder = true
        openingJob = scope.launch {
            try {
                val (ws, mode) = withContext(Dispatchers.Default) {
                    check(PlatformFs.isDirectory(path)) { "Cannot open folder: $path" }
                    val workspace = Workspace(path)
                    workspace.scan()
                    workspace to EditorState.detectMode(workspace)
                }
                val ed = EditorState(ws, this@AppState, CoroutineScope(SupervisorJob() + Dispatchers.Main))
                editor = ed
                ed.acceptScan(mode)
                recordingPath?.let { ed.openPath(it) }
                reloadPlugins()
                if (!settings.seenHelp) {
                    mlabeler.app.ui.HelpGuide.firstOpen = true
                    showHelp = true
                    update { it.copy(seenHelp = true) }
                }
                update { it.copy(recent = (listOf(path) + it.recent.filter { r -> r != path }).take(12)) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                message(e.message ?: e.toString(), error = true)
            } finally {
                if (sequence == openingSequence) openingFolder = false
            }
        }
    }

    /** Something to do after leaving the open folder, waiting for an answer about unsaved changes. */
    var pendingLeave by mutableStateOf<(() -> Unit)?>(null)

    /** Runs [action] (which leaves the folder); with unsaved changes and "save when switching" off, asks first. */
    fun leaveFolderThen(action: () -> Unit) {
        finishUiEditing()
        editor?.finishEditing()
        val ed = editor
        if (ed != null && ed.dirty && !settings.edit.saveOnSwitch) pendingLeave = action else action()
    }

    /**
     * Files dropped on the picture or the start screen: the recording (or folder) opens. A recording of another
     * folder opens that folder with it; one in a "wav"/"wavs" folder opens the folder above (labels may sit beside).
     */
    fun openDropped(paths: List<String>): Boolean {
        val first = paths.firstOrNull() ?: return false
        val ed = editor
        if (PlatformFs.isDirectory(first)) {
            leaveFolderThen { openFolder(first) }
            return true
        }
        val ext = mlabeler.core.io.Paths.ext(first).lowercase()
        if (ext !in mlabeler.core.io.AUDIO_EXTENSIONS) {
            message(if (ext in mlabeler.core.io.ALL_AUDIO_EXTENSIONS) dropOtherAudio() else dropOnlyAudio(), error = true)
            return false
        }
        if (ed != null && ed.contains(first)) return ed.openPath(first)
        var folder = mlabeler.core.io.Paths.parent(first)
        if (mlabeler.core.io.Paths.name(folder).lowercase() in setOf("wav", "wavs", "audio", "raw")) folder = mlabeler.core.io.Paths.parent(folder)
        leaveFolderThen {
            openFolder(folder, recordingPath = first)
        }
        return true
    }

    fun closeFolder(): Boolean {
        openingSequence++
        openingJob?.cancel()
        openingFolder = false
        workTimer.flush()
        if (editor?.saveAllOnClose() == false) return false
        editor = null
        return true
    }

    fun forgetRecent(path: String) = update { it.copy(recent = it.recent - path) }

    /**
     * Deletes everything the program keeps in its own folder (settings, themes, environments, dictionaries,
     * plugins, check scripts, caches) and starts over as on the first launch. Labels and recordings in the user's
     * folders are not touched.
     */
    fun deleteAllProgramData() {
        if (!closeFolder()) return
        val dir = Platform.dataDir()
        fun wipe(p: String) {
            if (PlatformFs.isDirectory(p)) runCatching { PlatformFs.list(p) }.getOrDefault(emptyList()).forEach { wipe(it) }
            runCatching { PlatformFs.delete(p) }
        }
        runCatching { PlatformFs.list(dir) }.getOrDefault(emptyList()).forEach { wipe(it) }
        mlabeler.app.ui.Keymap.load(emptyMap())
        // a waiting write would bring the deleted settings back
        settingsSave?.cancel()
        savedSettingsVersion = settingsVersion
        settings = AppSettings()
        Lang.current = Platform.systemLanguage.let { l -> if (Lang.available.any { it.first == l }) l else "en" }
        runCatching { mlabeler.app.theme.ThemeFiles.load(dir) }
        showSettings = false
    }

    /** Closes the program (set by the window on computers); used to restart into a new version. */
    var quit: (() -> Unit)? = null
    internal var finishUiEditing: () -> Unit = {}

    /** Closes the program, first asking about unsaved labels (when "save when switching files" is off). */
    fun requestQuit() {
        val q = quit ?: return
        leaveFolderThen(q)
    }

    /**
     * Saves and lets go of what the program holds. [stopToolkit] false: the window does that after it is gone
     * (telling the toolkit can take a few seconds when it is busy or gone).
     */
    suspend fun preserveSession(saveEditor: Boolean = true): Boolean {
        finishUiEditing()
        recorder?.stop(interactive = false)
        recorder?.stopPlayback()
        karaoke?.stopRecording()
        karaoke?.stop()
        editor?.stop()
        val recordingSaved = recorder?.awaitSaves() != false
        val karaokeSaved = karaoke?.awaitSaves() != false
        val lyricsSaved = karaoke?.let { !it.dirty || it.save() } != false
        workTimer.flush()
        val othersSaved = recordingSaved && karaokeSaved && lyricsSaved
        val ed = editor.takeIf { saveEditor }
        val editorSaved = ed?.savePendingChanges() != false
        flushSettings()
        return othersSaved && editorSaved
    }

    /** Called when the system asks the app to use less memory (a phone running low). */
    fun trimMemory() {
        editor?.trimMemory()
        QuickLabel.release()
    }

    fun close(stopToolkit: Boolean = true): Boolean {
        workTimer.flush()
        recorder?.close()
        if (karaoke?.close() == false) return false
        if (editor?.saveAllOnClose() == false) return false
        flushSettingsNow()
        if (stopToolkit) toolkit.close()
        updater.onExit()
        return true
    }
}
