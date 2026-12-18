package mlabeler.app.state

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import mlabeler.core.io.decodeGuess
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mlabeler.app.AudioOut
import mlabeler.app.Platform
import mlabeler.app.i18n.S
import mlabeler.app.i18n.L
import mlabeler.core.audio.Audio
import mlabeler.core.audio.Wav
import mlabeler.core.check.Checks
import mlabeler.core.check.Problem
import mlabeler.core.dsp.Peaks
import mlabeler.core.dsp.Spectrogram
import mlabeler.core.edit.BoundRef
import mlabeler.core.edit.Edits
import mlabeler.core.edit.History
import mlabeler.core.edit.IntervalRef
import mlabeler.core.edit.MoveOptions
import mlabeler.core.io.Item
import mlabeler.core.io.ItemMarks
import mlabeler.core.io.Paths
import mlabeler.core.io.AUDIO_EXTENSIONS
import mlabeler.core.io.ALL_AUDIO_EXTENSIONS
import mlabeler.core.io.Workspace
import mlabeler.core.model.IntervalTier
import mlabeler.core.model.LabelDoc
import mlabeler.core.model.name
import kotlin.math.max
import kotlin.math.min

sealed interface Selection {
    data object None : Selection
    data class Interval(val ref: IntervalRef) : Selection
    data class Bound(val ref: BoundRef) : Selection
    /** A note of a notes tier. */
    data class Note(val tier: Int, val index: Int) : Selection
}

enum class FileFilter { All, NotDone, Starred, NoLabels }

enum class Mode { Labels, Oto }

private val dropAdded = L("Added to the folder {1}: {0}", "Добавлено в папку {1}: {0}")
private val dropNoAudio = L("Only recordings can be added here", "Сюда можно добавить только записи")
private val dropOtherAudio = L("Turn on other audio formats in Settings → General to add these", "Чтобы добавить такие файлы, включите другие форматы в Настройках → Общие")
private val removedInRange = L("Boundaries removed in the selected part: {0}", "Удалено границ в выделенном фрагменте: {0}")
private val queueEmpty = L("Type the phonemes first", "Сначала впишите фонемы")
private val queueNoPlace = L("Select a part or a phoneme to fill", "Выделите фрагмент или фонему для заполнения")
private val tooLongForMemory = L(
    "the recording is too long for the memory of this device; cut it into parts on a computer (“Cut into segments…”)",
    "запись слишком длинная для памяти этого устройства; разрежьте её на части на компьютере («Нарезка на сегменты…»)",
)
private val grouped = L("Phonemes are grouped into notes (the words tier)", "Фонемы сгруппированы по нотам (слой words)")

class EditorState(
    val workspace: Workspace,
    val app: AppState,
    internal val scope: CoroutineScope,
) {
    var items by mutableStateOf<List<Item>>(emptyList())
        internal set
    var index by mutableIntStateOf(-1)
        private set
    val item: Item? get() = items.getOrNull(index)

    var audio by mutableStateOf<Audio?>(null)
        private set
    var peaks by mutableStateOf<Peaks?>(null)
        private set
    var spectrogram by mutableStateOf<Spectrogram?>(null)
        private set
    /** Bumped while the spectrogram is being filled in. */
    var spectrogramProgress by mutableIntStateOf(0)
        private set
    var pitch by mutableStateOf<mlabeler.core.dsp.Curve?>(null)
        private set

    // ---------- f0 drawn by hand (piano roll) ----------

    /** Hand-drawn f0 over the analysed one (Hz, NaN = not changed; 0 = unvoiced), same frames as [pitch]. */
    var f0Edits: FloatArray?
        get() { f0Rev; return f0State }
        private set(v) { f0State = v; f0Owned = null }
    private var f0State by mutableStateOf<FloatArray?>(null)
    /** Bumped when a stroke changes [f0Edits] in place (a stroke doesn't copy the whole array on every move). */
    private var f0Rev by mutableIntStateOf(0)
    /** The array the current stroke made for itself and may change in place. */
    private var f0Owned: FloatArray? = null
    private val f0Undo = ArrayDeque<FloatArray?>()

    private fun f0ForStroke(size: Int): FloatArray {
        val cur = f0State
        if (cur != null && cur === f0Owned) return cur
        return (cur?.copyOf() ?: FloatArray(size) { Float.NaN }).also { f0State = it; f0Owned = it }
    }

    private var pitchCurveCache: Triple<Any, Any?, mlabeler.core.dsp.Curve>? = null
    private var pitchCurveRev = -1
    /** Drawing f0 with the mouse in the pitch lane instead of selecting. */
    var f0Pencil by mutableStateOf(false)
    /** Visible range of the pitch lane, MIDI note numbers. */
    var pitchLo by mutableStateOf(48.0)
    var pitchHi by mutableStateOf(72.0)

    /** The f0 shown and used for notes: the analysed one with the drawn parts over it. */
    val pitchCurve: mlabeler.core.dsp.Curve?
        get() {
            val p = pitch ?: return null
            val e = f0Edits ?: return p
            // kept while nothing changed: the timeline asks for it on every frame
            val rev = f0Rev
            pitchCurveCache?.let { (cp, ce, c) -> if (cp === p && ce === e && pitchCurveRev == rev) return c }
            val c = mlabeler.core.dsp.Curve(p.hop, FloatArray(p.values.size) { i -> e.getOrNull(i)?.takeIf { !it.isNaN() } ?: p.values[i] })
            pitchCurveCache = Triple(p, e, c); pitchCurveRev = rev
            return c
        }

    private fun f0Path(id: String) = Paths.join(Paths.join(workspace.metaDir, "f0"), id.replace('/', '_').replace('\\', '_') + ".f0")

    private fun loadF0Edits() {
        val it = item ?: return
        val p = pitch ?: return
        f0Undo.clear()
        f0Edits = runCatching {
            val text = workspace.fs.read(f0Path(it.id)).decodeToString()
            val lines = text.lines().filter { l -> l.isNotBlank() }
            // "hop <seconds>" then "frame value" lines
            val hop = lines.first().removePrefix("hop").trim().toDouble()
            val out = FloatArray(p.values.size) { Float.NaN }
            for (l in lines.drop(1)) {
                val (t, v) = l.trim().split(Regex("\\s+")).let { it[0].toDouble() to it[1].toFloat() }
                val i = (t / p.hop).toInt()
                if (i in out.indices) out[i] = v
            }
            if (hop > 0) out else null
        }.getOrNull()
    }

    private fun saveF0Edits() {
        val it = item ?: return
        val p = pitch ?: return
        val e = f0Edits
        val path = f0Path(it.id)
        runCatching {
            if (e == null || e.all { v -> v.isNaN() }) { if (workspace.fs.exists(path)) workspace.fs.delete(path); return }
            val sb = StringBuilder("hop ${p.hop}\n")
            for (i in e.indices) if (!e[i].isNaN()) sb.append(((i * p.hop * 10000).toLong() / 10000.0)).append(' ').append(e[i]).append('\n')
            workspace.fs.mkdirs(Paths.parent(path))
            workspace.fs.write(path, sb.toString().encodeToByteArray())
        }
    }

    /** Shows the sung range in the pitch lane (a few semitones around it). */
    fun fitPitchRange() {
        val v = pitchCurve?.values?.filter { it > 0f && !it.isNaN() }?.map { mlabeler.core.dsp.Pitch.hzToMidi(it.toDouble()) }?.sorted()
        if (v.isNullOrEmpty()) { pitchLo = 48.0; pitchHi = 72.0; return }
        val lo = v[(v.size * 0.03).toInt()] - 4
        val hi = v[((v.size - 1) * 0.97).toInt()] + 4
        val mid = (lo + hi) / 2
        val span = maxOf(hi - lo, 14.0)
        pitchLo = (mid - span / 2).coerceIn(12.0, 100.0)
        pitchHi = (mid + span / 2).coerceIn(pitchLo + 6, 120.0)
    }

    /** Moves (Alt+wheel) or zooms (Ctrl+Alt+wheel) the pitch lane vertically. */
    fun scrollPitch(semitones: Double, zoom: Boolean) {
        if (zoom) {
            val mid = (pitchLo + pitchHi) / 2
            val span = ((pitchHi - pitchLo) * (1 + semitones * 0.1)).coerceIn(6.0, 96.0)
            pitchLo = mid - span / 2; pitchHi = mid + span / 2
        } else {
            pitchLo += semitones; pitchHi += semitones
        }
    }

    fun beginF0Stroke() {
        // the array as it is: the stroke draws into a copy of it (made on its first move), never into this one
        f0Undo.addLast(f0State)
        f0Owned = null
        while (f0Undo.size > 50) f0Undo.removeFirst()
    }

    /** Sets the drawn f0 from [t0] to [t1] (s) going from MIDI [m0] to [m1]; null erases the drawing there. */
    fun drawF0(t0: Double, m0: Double?, t1: Double, m1: Double?) {
        val p = pitch ?: return
        if (p.values.isEmpty()) return
        val e = f0ForStroke(p.values.size)
        val a = (minOf(t0, t1) / p.hop).toInt().coerceIn(0, e.size - 1)
        val b = (maxOf(t0, t1) / p.hop).toInt().coerceIn(0, e.size - 1)
        for (i in a..b) {
            if (m0 == null || m1 == null) { e[i] = Float.NaN; continue }
            val f = if (b == a) 0.0 else (i - a).toDouble() / (b - a)
            val m = if (t0 <= t1) m0 + (m1 - m0) * f else m1 + (m0 - m1) * f
            e[i] = (440.0 * kotlin.math.exp((m - 69) / 12.0 * kotlin.math.ln(2.0))).toFloat()
        }
        f0Rev++
    }

    fun endF0Stroke() = saveF0Edits()

    fun undoF0() {
        if (f0Undo.isEmpty()) return
        f0Edits = f0Undo.removeLast()
        saveF0Edits()
    }

    val canUndoF0: Boolean get() = f0Undo.isNotEmpty()

    /** Forgets every drawn part of this file's f0 (can be undone). */
    fun resetF0() {
        if (f0Edits == null) return
        beginF0Stroke()
        f0Edits = null
        saveF0Edits()
    }

    // ---------- voicing and loudness drawn by hand ----------

    /** The pitch lane marks parts unvoiced (left button) or voiced again (right button) instead of drawing. */
    var vuvTool by mutableStateOf(false)

    /**
     * Marks [t0]..[t1] unvoiced, or voiced again: where the recording has a pitch there it comes back, elsewhere a
     * pitch is drawn between the voiced parts on both sides.
     */
    fun setVoicing(t0: Double, t1: Double, voiced: Boolean) {
        val p = pitch ?: return
        val cur = pitchCurve ?: return
        if (p.values.isEmpty()) return
        val e = f0ForStroke(p.values.size)
        val a = (minOf(t0, t1) / p.hop).toInt().coerceIn(0, e.size - 1)
        val b = (maxOf(t0, t1) / p.hop).toInt().coerceIn(0, e.size - 1)
        if (!voiced) {
            for (i in a..b) e[i] = 0f
        } else {
            fun on(i: Int) = cur.values[i] > 0f
            var l = a - 1
            while (l >= 0 && !on(l)) l--
            var r = b + 1
            while (r < e.size && !on(r)) r++
            val lv = if (l >= 0) cur.values[l] else null
            val rv = if (r < e.size) cur.values[r] else null
            for (i in a..b) {
                if (on(i)) continue
                if (p.values[i] > 0f) { e[i] = Float.NaN; continue }
                e[i] = when {
                    lv != null && rv != null -> (lv * kotlin.math.exp(kotlin.math.ln((rv / lv).toDouble()) * (i - l) / (r - l))).toFloat()
                    else -> lv ?: rv ?: 220f
                }
            }
        }
        f0Rev++
    }

    /** Loudness drawn by hand: dB added to each frame of [power] (NaN = unchanged). */
    var gainEdits: FloatArray?
        get() { gainRev; return gainState }
        private set(v) { gainState = v; gainOwned = null }
    private var gainState by mutableStateOf<FloatArray?>(null)
    private var gainRev by mutableIntStateOf(0)
    private var gainOwned: FloatArray? = null

    private fun gainForStroke(size: Int): FloatArray {
        val cur = gainState
        if (cur != null && cur === gainOwned) return cur
        return (cur?.copyOf() ?: FloatArray(size) { Float.NaN }).also { gainState = it; gainOwned = it }
    }

    private var loudnessCache: Triple<Any, Any?, mlabeler.core.dsp.Curve>? = null
    private var loudnessRev = -1
    /** Drawing the loudness in the loudness lane. */
    var dynPencil by mutableStateOf(false)
    private val gainUndo = ArrayDeque<FloatArray?>()

    /** The loudness shown: the analysed one with the drawn changes. */
    val loudnessCurve: mlabeler.core.dsp.Curve?
        get() {
            val p = power ?: return null
            val e = gainEdits ?: return p
            val rev = gainRev
            loudnessCache?.let { (cp, ce, c) -> if (cp === p && ce === e && loudnessRev == rev) return c }
            val c = mlabeler.core.dsp.Curve(p.hop, FloatArray(p.values.size) { i -> p.values[i] + (e.getOrNull(i)?.takeIf { !it.isNaN() } ?: 0f) })
            loudnessCache = Triple(p, e, c); loudnessRev = rev
            return c
        }

    private fun gainPath(id: String) = Paths.join(Paths.join(workspace.metaDir, "gain"), id.replace('/', '_').replace('\\', '_') + ".gain")

    private fun loadGainEdits() {
        val it = item ?: return
        val p = power ?: return
        gainUndo.clear()
        gainEdits = runCatching {
            val lines = workspace.fs.read(gainPath(it.id)).decodeToString().lines().filter { l -> l.isNotBlank() }
            val out = FloatArray(p.values.size) { Float.NaN }
            for (l in lines.drop(1)) {
                val (t, v) = l.trim().split(Regex("\\s+")).let { it[0].toDouble() to it[1].toFloat() }
                val i = (t / p.hop).toInt()
                if (i in out.indices) out[i] = v
            }
            out
        }.getOrNull()
    }

    private fun saveGainEdits() {
        val it = item ?: return
        val p = power ?: return
        val e = gainEdits
        val path = gainPath(it.id)
        runCatching {
            if (e == null || e.all { v -> v.isNaN() }) { if (workspace.fs.exists(path)) workspace.fs.delete(path); return }
            val sb = StringBuilder("hop ${p.hop}\n")
            for (i in e.indices) if (!e[i].isNaN()) sb.append(((i * p.hop * 10000).toLong() / 10000.0)).append(' ').append(e[i]).append('\n')
            workspace.fs.mkdirs(Paths.parent(path))
            workspace.fs.write(path, sb.toString().encodeToByteArray())
        }
    }

    fun beginGainStroke() {
        gainUndo.addLast(gainState)
        gainOwned = null
        while (gainUndo.size > 50) gainUndo.removeFirst()
    }

    /** Draws the loudness from [t0] at [db0] to [t1] at [db1] (dB of full scale); null erases the drawing there. */
    fun drawGain(t0: Double, db0: Float?, t1: Double, db1: Float?) {
        val p = power ?: return
        if (p.values.isEmpty()) return
        val e = gainForStroke(p.values.size)
        val a = (minOf(t0, t1) / p.hop).toInt().coerceIn(0, e.size - 1)
        val b = (maxOf(t0, t1) / p.hop).toInt().coerceIn(0, e.size - 1)
        for (i in a..b) {
            if (db0 == null || db1 == null) { e[i] = Float.NaN; continue }
            val f = if (b == a) 0f else (i - a).toFloat() / (b - a)
            val target = if (t0 <= t1) db0 + (db1 - db0) * f else db1 + (db0 - db1) * f
            e[i] = (target - p.values[i].coerceAtLeast(-60f)).coerceIn(-40f, 24f)
        }
        gainRev++
    }

    fun endGainStroke() = saveGainEdits()

    fun undoGain() {
        if (gainUndo.isEmpty()) return
        gainEdits = gainUndo.removeLast()
        saveGainEdits()
    }

    val canUndoGain: Boolean get() = gainUndo.isNotEmpty()

    /** Forgets the drawn loudness (can be undone). */
    fun resetGain() {
        if (gainEdits == null) return
        beginGainStroke()
        gainEdits = null
        saveGainEdits()
    }

    /** The drawn loudness was written into the sound: the drawing goes (the loudness is analysed again). */
    internal fun gainApplied() {
        gainUndo.clear()
        gainEdits = null
        saveGainEdits()
    }

    /** Drags note [i] of [tier] up or down to MIDI [pitch]. */
    fun notePitchDragTo(tier: Int, i: Int, pitch: Double) {
        val base = noteDragBase ?: return
        val t = base.tiers[tier] as? mlabeler.core.model.NoteTier ?: return
        dragDoc = base.replace(tier, mlabeler.core.edit.NoteEdits.setPitch(t, i, pitch))
    }
    /** Formants of the open recording, worked out when they are shown. */
    var formants by mutableStateOf<mlabeler.core.dsp.FormantTrack?>(null)
        private set
    private var formantsJob: Job? = null

    fun ensureFormants() {
        val a = audio ?: return
        if (formants != null || formantsJob?.isActive == true) return
        formantsJob = scope.launch { formants = withContext(Dispatchers.Default) { mlabeler.core.dsp.Formants.track(a.samples, a.sampleRate) } }
    }

    var power by mutableStateOf<mlabeler.core.dsp.Curve?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var loadError by mutableStateOf<String?>(null)
        private set

    internal val histories = mutableMapOf<String, History<LabelDoc>>()
    /** Files in the order they were last opened, the latest at the end (for [forgetOldHistories]). */
    private val openedOrder = ArrayDeque<String>()

    /**
     * Undo steps are kept for the files opened last; older ones that are saved are let go (each history holds up
     * to 500 versions of a file's labels, and a session can go through hundreds of files). Unsaved ones always stay.
     */
    /**
     * The system is short of memory: what can be made again is let go (the saved files' undo steps except the
     * open one's, the search index). Unsaved changes are kept.
     */
    fun trimMemory() {
        val open = item?.id
        val iter = histories.entries.iterator()
        while (iter.hasNext()) {
            val (id, h) = iter.next()
            if (id != open && !h.dirty) { iter.remove(); openedOrder.remove(id) }
        }
        labelIndex = null
        dropPrefetch()
    }

    private fun forgetOldHistories(opened: String) {
        openedOrder.remove(opened)
        openedOrder.addLast(opened)
        val keep = if (Platform.isMobile) 6 else 24
        var excess = openedOrder.size - keep
        val iter = openedOrder.iterator()
        while (excess > 0 && iter.hasNext()) {
            val id = iter.next()
            if (id == opened || histories[id]?.dirty == true) continue
            iter.remove()
            histories.remove(id)
            excess--
        }
    }
    private var history: History<LabelDoc>? = null
    /** Changes whenever the document or its saved state changes. */
    var docVersion by mutableIntStateOf(0)
        internal set
    private var dragDoc by mutableStateOf<LabelDoc?>(null)
    internal var committed by mutableStateOf<LabelDoc?>(null)

    val doc: LabelDoc? get() = dragDoc ?: committed

    /**
     * The labels as they were last committed: a drag doesn't change them, so everything outside the timeline
     * (details, entries, status bar) keeps its picture until the drag ends (UX spec A3).
     */
    val settledDoc: LabelDoc? get() = committed
    var mode by mutableStateOf(Mode.Labels)
    val oto = OtoState(this, app)
    val cleanup = Cleanup(this, app)

    val labelsDirty: Boolean get() { docVersion; return history?.dirty == true }
    val dirty: Boolean get() = if (mode == Mode.Oto) oto.dirty else labelsDirty
    val canUndo: Boolean get() { docVersion; return canUndoBrush || refStepToUndo() != null || audioStepToUndo() != null || if (mode == Mode.Oto) oto.canUndo else history?.canUndo == true }
    val canRedo: Boolean get() { docVersion; return canRedoBrush || refStepToRedo() != null || audioStepToRedo() != null || if (mode == Mode.Oto) oto.canRedo else history?.canRedo == true }

    var selection by mutableStateOf<Selection>(Selection.None)
    var activeTier by mutableIntStateOf(0)
    /** Interval tier whose boundaries are drawn over the waveform and spectrogram. */
    // a drag never changes which tiers there are: the settled labels answer this without following every move
    val guideTier: Int get() = settledDoc?.let { d -> if (d.tiers.getOrNull(activeTier) is IntervalTier) activeTier else d.phonemeTierIndex() } ?: 0

    // view
    var viewStart by mutableStateOf(0.0)
    var pixelsPerSecond by mutableStateOf(200.0)
    var viewWidthPx by mutableStateOf(1f)
        private set
    private var needsFit = false

    fun setViewWidth(px: Float) {
        if (px == viewWidthPx || px <= 1f) return
        viewWidthPx = px
        if (needsFit && audio != null) {
            needsFit = false
            if (fitLimit < Double.MAX_VALUE) fitStart() else fitAll()
        } else {
            clampView()
        }
    }
    /** Time under the mouse, or where the user tapped last. */
    var cursor by mutableStateOf<Double?>(null)
    var range by mutableStateOf<Pair<Double, Double>?>(null)
    var playhead by mutableStateOf<Double?>(null)
        private set
    var playing by mutableStateOf(false)
        private set
    private var editingRef by mutableStateOf<IntervalRef?>(null)
    /** The interval whose name is being typed. Locked labels (sound editing) don't open the field: it is said why. */
    var editingText: IntervalRef?
        get() = editingRef
        set(v) {
            if (v != null && labelsLocked) { app.message(mlabeler.app.ui.SoundTitles.locked()); return }
            editingRef = v
        }

    /** Sound editing is on and the labels may not be changed in it ([LayoutSettings.soundEditLabels]). */
    val labelsLocked: Boolean get() = soundMode && !settings.layout.soundEditLabels
    var problems by mutableStateOf<List<Problem>>(emptyList())
        private set
    var filter by mutableStateOf(FileFilter.All)
    var query by mutableStateOf("")
    var marksVersion by mutableIntStateOf(0)
        private set

    /** Gives keyboard focus back to the editor (set by the screen). */
    var requestFocus: () -> Unit = {}

    private val player = AudioOut()
    internal val labelMtime = mutableMapOf<String, Long>()
    /** When each file's labels were last changed (ms), for the file list. */
    var labelTimes by mutableStateOf<Map<String, Long>>(emptyMap())
        private set

    private fun readLabelTimes() {
        val list = items
        scope.launch {
            labelTimes = withContext(Dispatchers.Default) {
                list.mapNotNull { it.labelPath?.let { p -> runCatching { it.id to workspace.fs.lastModified(p) }.getOrNull() } }.toMap()
            }
        }
    }
    private var lastEdit = 0L
    private var warnedExternal = ""

    init {
        // autosave and reloading labels changed by other programs
        scope.launch {
            while (isActive) {
                delay(2000)
                try { watch() } catch (e: Exception) { if (e is CancellationException) throw e }
            }
        }
    }

    internal fun now() = kotlin.time.Clock.System.now().toEpochMilliseconds()

    /**
     * Label files are read and written here, one job at a time and in the order asked: a save of a file always
     * reaches the disk before that file is read again (UX spec A8), and none of it holds up the UI thread.
     */
    internal val labelIo: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1)

    /** A write of a file's labels going on in the background (saving on switching files, autosave). */
    private class LabelWrite(val job: Job, val version: Long)
    private val labelWrites = mutableMapOf<String, LabelWrite>()

    /** True while labels of [id] are being written in the background. */
    internal fun writingLabels(id: String): Boolean = labelWrites[id]?.job?.isActive == true

    internal suspend fun watch() {
        val auto = settings.edit.autosaveSeconds
        if (auto > 0 && dirty && dragDoc == null && editingText == null && now() - lastEdit > auto * 1000L) {
            if (mode == Mode.Oto) oto.save(quiet = true) else if (item?.id?.let { writingLabels(it) } != true) saveLabelsInBackground()
        }
        val it = item ?: return
        // our own write changes the file's time: not a change made outside
        if (writingLabels(it.id)) return
        val path = it.labelPath
        // the disk is asked off the UI thread (a folder of documents on a phone asks the system per file)
        val (am, m) = withContext(labelIo) {
            runCatching { workspace.fs.lastModified(it.audioPath) }.getOrDefault(0L) to path?.let { p -> workspace.fs.lastModified(p) }
        }
        // another file was opened meanwhile, or a save of this one began: the next round looks again
        if (item?.id != it.id || writingLabels(it.id)) return
        // the recording itself changed (cleaned in another editor): show the new sound, labels stay
        if (audioMtime > 0 && am > audioMtime && !loading && toolkitBusy == null) {
            audioMtime = am
            reloadAudio()
            app.message(S.audioReloaded())
            return
        }
        if (path == null || m == null) return
        val known = labelMtime[it.id] ?: return
        if (m <= known) return
        if (!labelsDirty) {
            val dur = duration
            val d = withContext(labelIo) { runCatching { workspace.readLabels(it, dur) }.getOrNull() }
            // edited or switched while the file was read: looked at again next time
            if (item?.id != it.id || labelsDirty || dragDoc != null) return
            labelMtime[it.id] = m
            if (d == null) return
            if (d != committed) {
                commit(d)
                history?.markSaved()
                docVersion++
                app.message(S.reloaded())
            }
        } else if (warnedExternal != "$path$m") {
            warnedExternal = "$path$m"
            app.message(S.changedOutside(), error = true)
        }
    }
    /** Reads the open file's labels again after they were written on disk (an undo step when they changed). */
    internal fun reloadOpenLabels() {
        val it = item ?: return
        val path = it.labelPath ?: return
        val d = runCatching { workspace.readLabels(it, duration) }.getOrNull() ?: return
        labelMtime[it.id] = runCatching { workspace.fs.lastModified(path) }.getOrDefault(0L)
        if (d != committed) {
            commit(d)
            history?.markSaved()
            docVersion++
        }
    }
    private var loadJob: Job? = null
    private var playJob: Job? = null

    internal val settings get() = app.settings
    val duration: Double get() = audio?.duration ?: doc?.end ?: 0.0
    val visibleDuration: Double get() = viewWidthPx / pixelsPerSecond

    fun moveOptions(invertRipple: Boolean = false, invertLinked: Boolean = false) = MoveOptions(
        ripple = settings.edit.ripple != invertRipple,
        linked = settings.edit.linked != invertLinked,
        minGap = settings.edit.minIntervalMs / 1000.0,
    )

    // ---------- files ----------

    /** Drive letters: compare paths without case. */
    private val windowsPaths: Boolean get() = workspace.root.getOrNull(1) == ':'

    private fun samePath(a: String, b: String): Boolean {
        val x = a.replace('\\', '/').trimEnd('/')
        val y = b.replace('\\', '/').trimEnd('/')
        return if (windowsPaths) x.equals(y, ignoreCase = true) else x == y
    }

    fun contains(path: String): Boolean {
        val root = workspace.root.replace('\\', '/').trimEnd('/') + "/"
        val p = path.replace('\\', '/')
        return if (windowsPaths) p.lowercase().startsWith(root.lowercase()) else p.startsWith(root)
    }

    /** Opens the recording at [path] if it is in this folder's list. */
    fun openPath(path: String): Boolean {
        val i = items.indexOfFirst { samePath(it.audioPath, path) }
        if (i < 0) return false
        open(i)
        return true
    }

    /**
     * Copies recordings from elsewhere into this folder (next to the open one), with their labels of the same name;
     * a name that is taken gets " (2)". Recordings already in the folder are just opened. Returns how many were added.
     */
    fun addFiles(paths: List<String>): Int {
        val fs = workspace.fs
        val audio = paths.filter { Paths.ext(it).lowercase() in AUDIO_EXTENSIONS }
        val skipped = paths.filter { !fs.isDirectory(it) && Paths.ext(it).lowercase() !in AUDIO_EXTENSIONS }
        if (audio.isEmpty()) {
            app.message(if (skipped.any { Paths.ext(it).lowercase() in ALL_AUDIO_EXTENSIONS }) dropOtherAudio() else dropNoAudio(), error = true)
            return 0
        }
        val dir = item?.let { Paths.parent(it.audioPath) } ?: workspace.root
        var added = 0
        var first: String? = null
        for (src in audio) {
            if (contains(src)) { if (first == null) first = src; continue }
            val stem = Paths.stem(src)
            val ext = Paths.ext(src)
            var name = stem
            var n = 2
            while (fs.exists(Paths.join(dir, "$name.$ext"))) name = "$stem ($n)".also { n++ }
            val target = Paths.join(dir, "$name.$ext")
            try {
                fs.copy(src, target)
                for (le in listOf("lab", "TextGrid", "ds", "txt")) {
                    val l = Paths.join(Paths.parent(src), "$stem.$le")
                    if (fs.exists(l)) fs.copy(l, Paths.join(dir, "$name.$le"))
                }
                added++
                if (first == null) first = target
            } catch (e: Exception) {
                app.message(S.cannotSave.format(e.message ?: e.toString()), error = true)
            }
        }
        if (added > 0) {
            rescan()
            app.message(dropAdded.format(added, Paths.name(dir)))
        }
        first?.let { openPath(it) }
        return added
    }

    fun scan() {
        workspace.scan()
        acceptScan(detectMode(workspace))
    }

    internal fun acceptScan(detectedMode: Mode) {
        items = workspace.items
        readLabelTimes()
        mode = detectedMode
        if (index !in items.indices) {
            val last = workspace.state.lastItem
            open(items.indexOfFirst { it.id == last }.takeIf { it >= 0 } ?: if (items.isNotEmpty()) 0 else -1)
        }
    }

    /** Where a comparison comes from. */
    enum class RefKind { Folder, File, Snapshot, Model }

    /**
     * A labelling shown next to the edited one for comparison (read-only): the labels of this recording in a
     * comparison folder ([folder]), a labels file tied to this recording ([RefKind.File], [folder] is the file), a
     * tier moved out of the labels ([RefKind.Snapshot]) or a model's result ([RefKind.Model], for the part [range]).
     * [key] tells it from the recording's other comparisons ("folder:", "file:", "snap:"; empty for a model's result
     * not kept yet).
     */
    data class Reference(
        val name: String, val folder: String, val doc: LabelDoc, val range: Pair<Double, Double>? = null,
        val kind: RefKind = if (folder.isEmpty()) RefKind.Model else RefKind.Folder, val key: String = "",
    )

    /** A line of the Compare panel: where it comes from and its labels for the open recording (null: none there, or unreadable). */
    data class CompareEntry(val key: String, val kind: RefKind, val title: String, val source: String, val ref: Reference?)

    var references by mutableStateOf<List<Reference>>(emptyList())
        private set

    /** Everything compared with the open recording, in the order of the Compare panel. */
    var compareEntries by mutableStateOf<List<CompareEntry>>(emptyList())
        private set

    /** References hidden from the picture (still listed in the side panel): their keys, see [refKey]. Kept in .mlabeler. */
    var hiddenRefs by mutableStateOf<Set<String>>(emptySet())
        private set

    fun refKey(r: Reference) = r.key.ifEmpty { r.folder.ifEmpty { "model:" + r.name + ":" + r.range } }

    fun isHidden(r: Reference) = refKey(r) in hiddenRefs

    /** Hides or shows [r] in the picture: a folder for every recording, the others for this one. */
    fun setHidden(r: Reference, hidden: Boolean) {
        val key = refKey(r)
        hiddenRefs = if (hidden) hiddenRefs + key else hiddenRefs - key
        val id = item?.id ?: return
        if (r.kind == RefKind.Folder) workspace.updateState { s -> s.copy(compareHidden = (s.compareHidden - r.folder).let { if (hidden) it + r.folder else it }) }
        else if (r.key.isNotEmpty()) workspace.updateItem(id) { st -> st.copy(compareHidden = (st.compareHidden - key).let { if (hidden) it + key else it }) }
    }

    /** Interval tiers drawn below the edited ones: (reference index, tier). */
    val referenceTiers: List<Pair<Int, IntervalTier>> get() =
        references.withIndex().filter { (_, r) -> !isHidden(r) }.flatMap { (k, r) -> r.doc.tiers.filterIsInstance<IntervalTier>().map { k to it } }

    /** Comparison of several phoneme recognisers against these labels (Tools → Compare autolabel models). */
    val modelComparison by lazy { ModelComparison(this) }

    /** Results of models for comparison not kept yet (by file): [loadReferences] keeps them in .mlabeler (see [addModelResult]). */
    internal val modelResults = mutableMapOf<String, List<Reference>>()

    /** Snapshots' labels as they were made (by file path), so a model's confidence stays while the folder is open. */
    private val snapshotDocs = mutableMapOf<String, LabelDoc>()

    /**
     * Keeps model result [r] of recording [id] for comparison (a snapshot in .mlabeler, so it is there after a
     * restart); [replace]: in place of the earlier result of the same model.
     */
    fun addModelResult(id: String, r: Reference, replace: Boolean = false) {
        val s = workspace.writeSnapshot(id, r.name, r.doc, model = true, range = r.range)
        snapshotDocs[workspace.snapshotPath(id, s)] = r.doc
        val old = if (replace) workspace.itemState(id).snapshots.filter { it.model && it.name == r.name } else emptyList()
        for (o in old) runCatching { workspace.fs.delete(workspace.snapshotPath(id, o)) }
        workspace.updateItem(id) { st -> st.copy(snapshots = st.snapshots - old.toSet() + s) }
        if (id == item?.id) loadReferences()
    }

    fun loadReferences() {
        val it = item
        val dur = duration
        if (it == null) {
            compareEntries = emptyList(); references = emptyList(); hiddenRefs = emptySet(); hiddenTiers = emptySet()
            return
        }
        modelResults.remove(it.id)?.forEach { r -> runCatching { addModelResult(it.id, r) } }
        val st = workspace.itemState(it.id)
        val folders = workspace.state.compareFolders.filter { d -> d !in st.compareDropped }.map { dir ->
            val key = "folder:$dir"
            CompareEntry(key, RefKind.Folder, Paths.name(dir), dir,
                workspace.readLabelsIn(dir, it.name, dur)?.let { d -> Reference(Paths.name(dir), dir, d, kind = RefKind.Folder, key = key) })
        }
        val files = st.compareFiles.map { stored ->
            val path = workspace.resolvePath(stored)
            val key = "file:$stored"
            CompareEntry(key, RefKind.File, Paths.name(path), path,
                runCatching { workspace.readLabelsFile(path, dur, it.name) }.getOrNull()?.let { d -> Reference(Paths.name(path), path, d, kind = RefKind.File, key = key) })
        }
        val snaps = st.snapshots.map { s ->
            val key = "snap:" + s.file
            val kind = if (s.model) RefKind.Model else RefKind.Snapshot
            val path = workspace.snapshotPath(it.id, s)
            val range = if (s.start != null && s.end != null) s.start!! to s.end!! else null
            CompareEntry(key, kind, s.name, path, (snapshotDocs[path] ?: workspace.readSnapshot(it.id, s))?.let { d -> Reference(s.name, "", d, range, kind, key) })
        }
        compareEntries = folders + files + snaps
        references = compareEntries.mapNotNull { e -> e.ref }
        hiddenRefs = (workspace.state.compareHidden.map { d -> "folder:$d" } + st.compareHidden).toSet()
        hiddenTiers = st.hiddenTiers.toSet()
        keepActiveTierShown()
    }

    // ---------- tiers hidden from the picture ----------

    /** Names of the open recording's tiers that are not drawn (the eye in the Tiers panel); kept in .mlabeler. */
    var hiddenTiers by mutableStateOf<Set<String>>(emptySet())
        private set

    /** Indices of the hidden tiers, ascending (none when that would be all of them). */
    val hiddenTierIndices: List<Int> get() {
        val names = hiddenTiers
        if (names.isEmpty() || mode == Mode.Oto) return emptyList()
        val d = settledDoc ?: return emptyList()
        return d.tiers.indices.filter { d.tiers[it].name in names }.takeIf { it.size < d.tiers.size } ?: emptyList()
    }

    fun isTierHidden(k: Int): Boolean = k in hiddenTierIndices

    /**
     * Hides tier [k] from the picture (or shows it again): it gets no lane and moving between tiers passes it by;
     * the last shown tier can't be hidden. Hidden by name, for this recording.
     */
    fun setTierHidden(k: Int, hidden: Boolean) {
        val d = committed ?: return
        val name = d.tiers.getOrNull(k)?.name ?: return
        if (hidden && d.tiers.indices.none { it != k && d.tiers[it].name !in hiddenTiers && d.tiers[it].name != name }) return
        hiddenTiers = if (hidden) hiddenTiers + name else hiddenTiers - name
        item?.id?.let { id -> workspace.updateItem(id) { st -> st.copy(hiddenTiers = hiddenTiers.toList()) } }
        keepActiveTierShown()
        docVersion++
    }

    /** A tier keeps its hidden mark when renamed. */
    fun renameHiddenTier(old: String, new: String) {
        if (old !in hiddenTiers || old == new) return
        hiddenTiers = hiddenTiers - old + new
        item?.id?.let { id -> workspace.updateItem(id) { st -> st.copy(hiddenTiers = hiddenTiers.toList()) } }
    }

    /** The active tier (and the selection) move off a hidden tier to the nearest shown one. */
    private fun keepActiveTierShown() {
        val hidden = hiddenTierIndices
        val d = settledDoc ?: return
        val sel = selection
        val selTier = when (sel) {
            is Selection.Interval -> sel.ref.tier
            is Selection.Bound -> sel.ref.tier
            is Selection.Note -> sel.tier
            Selection.None -> -1
        }
        if (selTier in hidden) selection = Selection.None
        if (activeTier !in hidden) return
        val shown = d.tiers.indices.filter { it !in hidden }
        activeTier = shown.filter { d.tiers[it] is IntervalTier }.minByOrNull { kotlin.math.abs(it - activeTier) }
            ?: shown.minByOrNull { kotlin.math.abs(it - activeTier) } ?: 0
    }

    /** The place [goToDifference] went to last. */
    private var lastDifference: Double? = null

    /**
     * Selects the next (or the previous) place where [r] differs from the labels: a boundary 30 ms or more away, or
     * another text. Returns how many such places there are (0: none).
     */
    fun goToDifference(r: Reference, forward: Boolean): Int {
        val d = doc ?: return 0
        // (time, tier of the labels it belongs to)
        val spots = r.doc.tiers.filterIsInstance<IntervalTier>().flatMap { t ->
            val main = mlabeler.core.check.Compare.counterpart(d, t) ?: return@flatMap emptyList()
            val k = d.tiers.indexOf(main)
            mlabeler.core.check.Compare.differences(main, t).map { it to k }
        }.sortedBy { it.first }
        if (spots.isEmpty()) return 0
        val span = selectedSpan()
        val last = lastDifference
        val here = if (last != null && span != null && last >= span.first - 1e-6 && last <= span.second + 1e-6) last
            else span?.let { (a, b) -> (a + b) / 2 } ?: cursor ?: viewStart
        val (t, k) = if (forward) spots.firstOrNull { it.first > here + 0.003 } ?: spots.first()
            else spots.lastOrNull { it.first < here - 0.003 } ?: spots.last()
        lastDifference = t
        val i = (d.tiers.getOrNull(k) as? IntervalTier)?.indexAt(t) ?: -1
        if (i >= 0) selectInterval(IntervalRef(k, i)) else reveal(t - 0.2, t + 0.2)
        return spots.size
    }

    /**
     * Removes model result [r] from the comparison (one undo step); with [offerBack] (the ✕ of the Compare panel)
     * the message about it has a button that puts it back where it was.
     */
    fun dropModelResult(r: Reference, offerBack: Boolean = false) = removeComparison(refKey(r), offerBack)

    /**
     * Takes comparison [key] away (one undo step): a folder for every recording, a file or a snapshot for this one.
     * With [offerBack] the message about it has a button that puts it back where it was.
     */
    fun removeComparison(key: String, offerBack: Boolean = true) {
        val id = item?.id ?: return
        val e = compareEntries.firstOrNull { it.key == key } ?: return
        when (e.kind) {
            RefKind.Folder -> removeCompareFolder(e.source)
            RefKind.File -> {
                val stored = key.removePrefix("file:")
                val at = workspace.itemState(id).compareFiles.indexOf(stored)
                refAction { workspace.updateItem(id) { st -> st.copy(compareFiles = st.compareFiles - stored) } }
                if (offerBack && at >= 0) app.message(compareRemovedT.format(e.title), action = bringBackT()) {
                    changeComparison(id) {
                        workspace.updateItem(id) { st -> if (stored in st.compareFiles) st else st.copy(compareFiles = st.compareFiles.toMutableList().apply { add(at.coerceAtMost(size), stored) }) }
                    }
                }
            }
            RefKind.Snapshot, RefKind.Model -> {
                val list = workspace.itemState(id).snapshots
                val s = list.firstOrNull { "snap:" + it.file == key } ?: return
                val at = list.indexOf(s)
                val path = workspace.snapshotPath(id, s)
                val bytes = runCatching { workspace.fs.read(path) }.getOrNull()
                val kept = snapshotDocs[path]
                refAction { dropSnapshot(id, s) }
                if (offerBack && bytes != null) app.message(compareRemovedT.format(e.title), action = bringBackT()) {
                    changeComparison(id) {
                        if (workspace.itemState(id).snapshots.none { it.file == s.file }) {
                            workspace.fs.mkdirs(Paths.parent(path))
                            workspace.fs.write(path, bytes)
                            kept?.let { snapshotDocs[path] = it }
                            workspace.updateItem(id) { st -> st.copy(snapshots = st.snapshots.toMutableList().apply { add(at.coerceAtMost(size), s) }) }
                        }
                    }
                }
            }
        }
    }

    /** Snapshot [s] of recording [id] is no longer compared: its file goes. */
    private fun dropSnapshot(id: String, s: mlabeler.core.io.CompareSnapshot) {
        val path = workspace.snapshotPath(id, s)
        runCatching { workspace.fs.delete(path) }
        snapshotDocs.remove(path)
        workspace.updateItem(id) { st -> st.copy(snapshots = st.snapshots.filter { it.file != s.file }) }
    }

    /** [change] of the comparison of recording [id]: one undo step when it is open, else just done. */
    private fun changeComparison(id: String, change: () -> Unit) {
        if (item?.id == id) refAction { change() } else change()
    }

    // ---------- autolabel through the toolkit ----------

    private var busyText by mutableStateOf<String?>(null)
    /** What the toolkit is doing for this folder, in words; null when nothing. */
    var toolkitBusy: String?
        get() = busyText
        set(v) {
            val was = busyText != null
            busyText = v
            if (v == null) {
                toolkitDetail = null
                if (was && toolkitBusySince > 0) app.workFinished(toolkitBusySince)
            }
        }
    /** The kind of long work going on, in English, and the model doing it ("" = none), for the Discord profile. */
    var workKind by mutableStateOf<String?>(null)
    var workModel by mutableStateOf<String?>(null)
    /**
     * Names the long work about to begin (shown in the Discord profile while [toolkitBusy] is set). Kept after the
     * work ends: a cancelled job finishing late must not wipe the name of the one that replaced it.
     */
    fun describeWork(kind: String, model: String? = null) {
        workKind = kind
        workModel = model?.takeIf { it.isNotBlank() }
    }
    /** The toolkit job being waited for: its step and numbers (a download's megabytes, files done). */
    var toolkitDetail by mutableStateOf<mlabeler.app.toolkit.JobProgress?>(null)
    /** When the current toolkit work began (ms) and its earlier steps, for the busy panel. */
    var toolkitBusySince = 0L
        internal set

    /** What the busy panel calls the work (null = autolabel), e.g. a note being sung, which does not touch the labels. */
    var toolkitTitle by mutableStateOf<String?>(null)
        private set

    /** Marks the start of toolkit work shown in the busy panel (its time counts from here); [title]: see [toolkitTitle]. */
    fun beginToolkitWork(what: String, title: String? = null) {
        toolkitTitle = title
        toolkitBusySince = now()
        toolkitSteps.clear()
        toolkitDetail = null
        toolkitProgress = null
        toolkitBusy = what
    }
    val toolkitSteps = androidx.compose.runtime.mutableStateListOf<String>()
    /** 0..1 while the toolkit works on a job, null when unknown. */
    var toolkitProgress by mutableStateOf<Double?>(null)
    /** Model results (comparison tiers) of the open file. */
    val modelReferences: List<Reference> get() = references.filter { it.kind == RefKind.Model }

    /** Puts a model's result into the labels in place of the matching tier and removes it from the comparison (one undo step). */
    fun acceptModelResult(r: Reference) {
        val before = committed
        if (refAction(labels = { d -> withReference(d, r) }) { id -> dropSource(id, r) }) showChanges(before, committed)
    }
    var toolkitJob: Job? = null
    /** Coroutine scope of this folder (background work that stops when the folder closes). */
    val workScope: CoroutineScope get() = scope

    /**
     * Writes the labels of [f], a file other than the open one, for work over many files (autolabel, refinement, a
     * plugin): its undo history goes, the list of files and the change times follow.
     */
    fun writeOtherLabels(f: Item, doc: LabelDoc, duration: Double, format: mlabeler.core.format.LabelFormat? = null) {
        val updated = exclusiveWrite { bumpWrite(f.id); workspace.writeLabels(f, doc, duration, format) }
        histories.remove(f.id)
        items = items.map { x -> if (x.id == f.id) updated else x }
        updated.labelPath?.let { p -> labelTimes = labelTimes + (updated.id to (runCatching { workspace.fs.lastModified(p) }.getOrNull() ?: 0L)) }
        labelMtime[updated.id] = updated.labelPath?.let { p -> workspace.fs.lastModified(p) } ?: 0L
    }

    /** The labels of [f] as they are now: the open one's, unsaved changes of another, else its file; null without any. */
    fun currentLabels(f: Item): LabelDoc? =
        if (f.id == item?.id) doc else histories[f.id]?.current ?: f.labelPath?.let { runCatching { workspace.readLabels(f, 0.0) }.getOrNull() }

    /** After labels of many files changed at once: the search over all labels reads them again. */
    fun labelsChangedOnDisk() { labelIndex = null; docVersion++ }

    /** Where each file's text comes from when many files are aligned at once. */
    enum class BatchText { TxtNextToIt, Labels, None }

    /** Files for [autolabelFiles]: those without labels, those not marked done, or all. */
    fun batchFiles(which: FileFilter): List<Item> = items.filter {
        when (which) {
            FileFilter.NoLabels -> it.labelPath == null
            FileFilter.NotDone -> !marks(it).done
            else -> true
        }
    }

    /**
     * Adds to the units of the transcription (.trans) the unit of [size] phonemes starting at the selected phoneme,
     * or takes it away when it is there; the units are a tier of their own ([mlabeler.core.format.SegUnits.TIER]).
     */
    fun toggleUnit(size: Int) {
        val d = doc ?: return
        val k = d.phonemeTierIndex()
        val ph = d.tiers.getOrNull(k) as? IntervalTier ?: return
        val ref = selectedInterval()
        val i = when {
            ref == null -> ph.indexAt(cursor ?: return)
            ref.tier == k -> ref.index
            else -> (d.tiers.getOrNull(ref.tier) as? IntervalTier)?.let { t -> ph.indexAt(t.startOf(ref.index) + 1e-6) } ?: -1
        }
        if (i < 0 || i + size > ph.size) return
        val u = d.tierIndex(mlabeler.core.format.SegUnits.TIER)
        val old = (if (u >= 0) d.tiers[u] else null) as? IntervalTier
        val t = mlabeler.core.format.SegUnits.toggle(old, ph, i, size)
        updateDoc { x -> if (u >= 0) x.replace(u, t) else x.copy(tiers = x.tiers + t) }
    }

    fun cancelToolkit() {
        toolkitJob?.cancel()
        toolkitBusy = null
        toolkitProgress = null
    }

    /** Compares the labels with those of the same names in [dir] (for every recording); one undo step. */
    fun addCompareFolder(dir: String) {
        val id = item?.id
        val change = {
            workspace.updateState { s -> s.copy(compareFolders = (s.compareFolders - dir) + dir) }
            // taken out for this recording before (made its tiers): back in
            if (id != null && dir in workspace.itemState(id).compareDropped) workspace.updateItem(id) { st -> st.copy(compareDropped = st.compareDropped - dir) }
        }
        if (id == null) { change(); loadReferences() } else refAction { change() }
    }

    /** Takes [dir] off the comparison (one undo step); the message about it has a button that puts it back where it was. */
    fun removeCompareFolder(dir: String) {
        val at = workspace.state.compareFolders.indexOf(dir)
        val id = item?.id
        val change = { workspace.updateState { s -> s.copy(compareFolders = s.compareFolders - dir) } }
        if (id == null) { change(); loadReferences() } else refAction { change() }
        if (at >= 0) app.message(compareRemovedT.format(Paths.name(dir)), action = bringBackT()) {
            val back = {
                workspace.updateState { s ->
                    if (dir in s.compareFolders) s else s.copy(compareFolders = s.compareFolders.toMutableList().apply { add(at.coerceAtMost(size), dir) })
                }
            }
            val now = item?.id
            if (now == null) { back(); loadReferences() } else refAction { back() }
        }
    }

    /**
     * Compares the labels with the labels file [path] (any format the labels can be in), for the open recording only;
     * one undo step. False (and a message) when it can't be read.
     */
    fun addCompareFile(path: String): Boolean {
        val it = item ?: return false
        val read = runCatching { workspace.readLabelsFile(path, duration, it.name) }
        if (read.isFailure) {
            app.message(compareFileUnreadableT.format(Paths.name(path), read.exceptionOrNull()?.message ?: ""), error = true)
            return false
        }
        val stored = workspace.storedPath(path)
        return refAction { id -> workspace.updateItem(id) { st -> st.copy(compareFiles = (st.compareFiles - stored) + stored) } }
    }

    /** Replaces the matching tier with the reference's (undoable); the reference stays. */
    fun takeReference(r: Reference) {
        updateDocShowingChanges { d -> withReference(d, r) }
    }

    /** [d] with the tiers of [r] in place of the tiers of the same name (else the phoneme tier); a model's result only over its part. */
    private fun withReference(d: LabelDoc, r: Reference): LabelDoc {
        var out = d
        for (t in r.doc.tiers.filterIsInstance<IntervalTier>()) {
            val k = out.tierIndex(t.name).takeIf { it >= 0 } ?: out.phonemeTierIndex()
            val cur = out.tiers[k] as? IntervalTier ?: continue
            val rg = r.range
            out = out.replace(k, if (rg != null) mlabeler.core.edit.RangeEdits.replace(cur, rg.first, rg.second, t) else t.copy(name = cur.name))
        }
        return out
    }

    /**
     * Moves tier [k] out of the labels into the comparison (kept in .mlabeler as a snapshot, read-only there); one
     * undo step. Only interval tiers, and never the last tier.
     */
    fun tierToReference(k: Int): Boolean {
        val d = committed ?: return false
        val t = d.tiers.getOrNull(k) as? IntervalTier ?: return false
        if (d.tiers.size < 2) return false
        val active = activeTier
        val moved = refAction(labels = { x -> Edits.removeTier(x, k) }) { id ->
            val one = LabelDoc(listOf(t))
            val s = workspace.writeSnapshot(id, t.name, one)
            snapshotDocs[workspace.snapshotPath(id, s)] = one
            workspace.updateItem(id) { st -> st.copy(snapshots = st.snapshots + s) }
        }
        if (moved) {
            activeTier = if (active > k) active - 1 else if (active == k) (committed?.phonemeTierIndex() ?: 0) else active
            keepActiveTierShown()
        }
        return moved
    }

    /**
     * Moves comparison [r] into the labels as new tiers at the end (one undo step), named "<tier> (<source>)" when
     * the name is taken; a model's result is empty outside its part. Its source is no longer compared: a folder for
     * this recording only, a file or a snapshot altogether.
     */
    fun referenceToTier(r: Reference): Boolean {
        val add = r.doc.tiers.filterIsInstance<IntervalTier>()
        if (add.isEmpty() || committed == null) return false
        val before = committed
        val first = committed?.tiers?.size ?: 0
        val moved = refAction(labels = { d ->
            var out = d
            val dur = maxOf(duration, d.end)
            for (t in add) {
                var name = if (out.tierIndex(t.name) >= 0) "${t.name} (${r.name})" else t.name
                val base = name
                var n = 2
                while (out.tierIndex(name) >= 0) name = "$base ${n++}"
                val rg = r.range
                val tier = if (rg != null) mlabeler.core.edit.RangeEdits.replace(IntervalTier.empty(name, dur), rg.first, rg.second, t)
                    else Edits.fitToDuration(LabelDoc(listOf(t.copy(name = name))), dur).tiers.single() as IntervalTier
                out = out.copy(tiers = out.tiers + tier)
            }
            out
        }) { id -> dropSource(id, r) }
        if (moved) {
            activeTier = first
            showChanges(before, committed)
        }
        return moved
    }

    /** [r] is no longer compared with recording [id]: a folder for it only, a file or a snapshot altogether. */
    private fun dropSource(id: String, r: Reference) {
        when (r.kind) {
            RefKind.Folder -> workspace.updateItem(id) { st -> st.copy(compareDropped = (st.compareDropped - r.folder) + r.folder) }
            RefKind.File -> { val stored = r.key.removePrefix("file:"); workspace.updateItem(id) { st -> st.copy(compareFiles = st.compareFiles - stored) } }
            RefKind.Snapshot, RefKind.Model -> workspace.itemState(id).snapshots.firstOrNull { "snap:" + it.file == r.key }?.let { dropSnapshot(id, it) }
        }
    }

    /** Removes tier [k] (one undo step); the message about it has a button that puts it back. */
    fun removeTier(k: Int) {
        val d = committed ?: return
        val t = d.tiers.getOrNull(k) ?: return
        if (d.tiers.size < 2) return
        val id = item?.id
        updateDoc { x -> Edits.removeTier(x, k) }
        if (activeTier > k) activeTier-- else if (activeTier == k) activeTier = committed?.phonemeTierIndex() ?: 0
        keepActiveTierShown()
        app.message(tierRemovedT.format(t.name), action = bringBackT()) {
            val now = committed
            if (item?.id == id && now != null && t !in now.tiers) {
                updateDoc { x -> x.copy(tiers = x.tiers.toMutableList().apply { add(k.coerceAtMost(size), t) }) }
                activeTier = k.coerceAtMost((committed?.tiers?.size ?: 1) - 1)
            }
        }
    }

    // ---------- changes of the comparison, undone with Ctrl+Z in order with label changes ----------

    /** What a change of the comparison touches: the folders, this recording's files and snapshots (their bytes too). */
    private class RefShot(
        val folders: List<String>, val files: List<String>, val dropped: List<String>,
        val snapshots: List<mlabeler.core.io.CompareSnapshot>, val bytes: Map<String, ByteArray>, val docs: Map<String, LabelDoc>,
    )

    /**
     * A change of the comparison of recording [id]: before and after, whether labels were changed with it, the label
     * version right after it and the last audio step then (the step is next to undo only while the labels are still
     * at that version and no audio step came after it), as [AudioStep] does.
     */
    private class RefStep(val id: String, val before: RefShot, val after: RefShot, val labels: Boolean, var version: Long, val audioTop: Any?)
    private val refUndo = ArrayDeque<RefStep>()
    private val refRedo = ArrayDeque<RefStep>()

    private fun refShot(id: String): RefShot {
        val st = workspace.itemState(id)
        val paths = st.snapshots.map { workspace.snapshotPath(id, it) }
        return RefShot(workspace.state.compareFolders, st.compareFiles, st.compareDropped, st.snapshots,
            paths.mapNotNull { p -> runCatching { p to workspace.fs.read(p) }.getOrNull() }.toMap(),
            paths.mapNotNull { p -> snapshotDocs[p]?.let { p to it } }.toMap())
    }

    private fun applyShot(id: String, s: RefShot) {
        for (o in workspace.itemState(id).snapshots) {
            val p = workspace.snapshotPath(id, o)
            if (p !in s.bytes) { runCatching { workspace.fs.delete(p) }; snapshotDocs.remove(p) }
        }
        for ((p, b) in s.bytes) {
            val same = runCatching { workspace.fs.exists(p) && workspace.fs.read(p).contentEquals(b) }.getOrDefault(false)
            if (!same) { workspace.fs.mkdirs(Paths.parent(p)); workspace.fs.write(p, b) }
        }
        snapshotDocs.putAll(s.docs)
        workspace.updateState { w ->
            val st = w.items[id] ?: mlabeler.core.io.ItemState()
            w.copy(compareFolders = s.folders, items = w.items + (id to st.copy(compareFiles = s.files, compareDropped = s.dropped, snapshots = s.snapshots)))
        }
    }

    /**
     * Changes the comparison of the open recording ([change], given its id) and, when given, its labels ([labels])
     * as one undo step. False when nothing was done (no recording, or the labels can't be changed now).
     */
    private fun refAction(labels: ((LabelDoc) -> LabelDoc)? = null, change: (String) -> Unit): Boolean {
        val id = item?.id ?: return false
        val before = refShot(id)
        val v0 = history?.version
        if (labels != null) {
            val d = committed ?: return false
            val nd = labels(d)
            // the labels already were that way: only the comparison changes
            if (nd != d) {
                commit(nd)
                if (history?.version == v0) return false
                fixSelection()
            }
        }
        change(id)
        refRedo.clear()
        refUndo.addLast(RefStep(id, before, refShot(id), history?.version != v0, history?.version ?: 0, audioUndo.lastOrNull()))
        while (refUndo.size > 100) refUndo.removeFirst()
        loadReferences()
        docVersion++
        return true
    }

    private fun refStepToUndo(): RefStep? = refUndo.lastOrNull()?.takeIf {
        mode != Mode.Oto && it.id == item?.id && it.version == (history?.version ?: 0) && it.audioTop === audioUndo.lastOrNull()
    }
    private fun refStepToRedo(): RefStep? = refRedo.lastOrNull()?.takeIf {
        mode != Mode.Oto && it.id == item?.id && it.version == (history?.version ?: 0) && it.audioTop === audioUndo.lastOrNull()
    }

    private fun undoRef(): Boolean {
        val s = refStepToUndo() ?: return false
        refUndo.removeLast()
        applyShot(s.id, s.before)
        stepLabels(s.labels, undo = true)
        s.version = history?.version ?: 0
        refRedo.addLast(s)
        loadReferences()
        docVersion++
        return true
    }

    private fun redoRef(): Boolean {
        val s = refStepToRedo() ?: return false
        refRedo.removeLast()
        applyShot(s.id, s.after)
        stepLabels(s.labels, undo = false)
        s.version = history?.version ?: 0
        refUndo.addLast(s)
        loadReferences()
        docVersion++
        return true
    }

    private fun stepLabels(labels: Boolean, undo: Boolean) {
        val h = history ?: return
        if (!labels) return
        val before = committed
        if (if (undo) h.undo() else h.redo()) {
            committed = h.current
            showChanges(before, committed)
            fixSelection()
            docChanged()
        }
    }

    private var specJob: Job? = null

    private var specKey: List<Any>? = null
    private fun currentSpecKey(): List<Any> = settings.view.let { listOf(it.windowMs, it.hopMs, it.bands, it.minDb, it.maxDb) }
    fun specNeedsUpdate() = specKey != null && specKey != currentSpecKey()

    /** [keepOld]: the picture on screen stays until the new one is complete (the same recording after a change of its sound). */
    private suspend fun computeSpectrogram(a: Audio, keepOld: Boolean = false) {
        val v = settings.view
        specKey = currentSpecKey()
        val mobile = mlabeler.app.Platform.isMobile
        var hop = if (v.hopMs > 0) v.hopMs / 1000.0 else if (a.duration <= (if (mobile) 120 else 900)) 0.0025 else 0.005
        // the picture takes a byte per band per frame: a long recording gets coarser frames rather than running a
        // phone out of memory (about 24 MB on a phone and 160 MB on a computer at most)
        val budget = if (mobile) 24_000_000.0 else 160_000_000.0
        val minHop = a.duration * v.bands.coerceAtLeast(1) / budget
        if (hop < minHop) hop = minOf(minHop, 0.05)
        val builder = Spectrogram.Builder(
            a.samples, a.sampleRate, hopSeconds = hop, windowSeconds = v.windowMs / 1000.0, bands = v.bands,
            // always up to 24 kHz (cut to half the sample rate); the Highest frequency setting only crops the picture
            maxFreq = 24000.0, minDb = v.minDb, maxDb = v.maxDb,
        )
        val spec = builder.result
        // a new picture starts from nothing; without this, reading the same file again keeps the old count and the
        // view is never redrawn past the first (empty) frame
        if (!keepOld) {
            spectrogramProgress = 0
            spectrogram = spec
        }
        // every core works on its own piece of each batch; the picture is refreshed a few times a second at most
        val workers = mlabeler.app.Platform.cores.coerceIn(1, 16)
        val chunk = 2048
        val scratch = List(workers) { builder.Scratch() }
        var lastShown = kotlin.time.TimeSource.Monotonic.markNow()
        var f = 0
        withContext(Dispatchers.Default) {
            while (f < builder.frames) {
                val batchEnd = minOf(builder.frames, f + workers * chunk)
                (f until batchEnd step chunk).mapIndexed { k, from ->
                    async { builder.fill(from, minOf(from + chunk, batchEnd), scratch[k]) }
                }.awaitAll()
                f = batchEnd
                ensureActive()
                builder.setReady(f)
                if (!keepOld && (lastShown.elapsedNow().inWholeMilliseconds > 400 || f >= builder.frames)) {
                    lastShown = kotlin.time.TimeSource.Monotonic.markNow()
                    spectrogramProgress = f
                }
            }
        }
        spectrogram = spec
        spectrogramProgress = spec.ready
    }

    /** Builds the spectrogram again after its settings changed. */
    fun recomputeSpectrogram() {
        val a = audio ?: return
        specJob?.cancel()
        specJob = scope.launch { computeSpectrogram(a) }
    }

    private var pendingInterval: Pair<String, Int>? = null

    /** Opens [itemIndex] and selects interval [i] of the tier called [tierName]. */
    fun openInterval(itemIndex: Int, tierName: String, i: Int) {
        if (itemIndex == index && audio != null) {
            val k = doc?.tierIndex(tierName) ?: -1
            if (k >= 0) selectInterval(IntervalRef(k, i))
            return
        }
        pendingInterval = tierName to i
        open(itemIndex)
    }

    private var pendingRange: Pair<Double, Double>? = null

    /** Opens [itemIndex] with [from]..[to] selected and in view. */
    fun openRange(itemIndex: Int, from: Double, to: Double) {
        if (itemIndex == index && audio != null) {
            range = from to to
            reveal(from, to)
            return
        }
        pendingRange = from to to
        open(itemIndex)
    }

    /**
     * Places worth a look in the open file, worst first: errors, then warnings, then the phonemes the aligner was
     * least sure of. Nothing is shown or changed until someone steps through them.
     */
    fun reviewQueue(): List<IntervalRef> {
        val d = doc ?: return emptyList()
        val seen = mutableSetOf<IntervalRef>()
        val out = mutableListOf<IntervalRef>()
        fun conf(r: IntervalRef) = (d.tiers.getOrNull(r.tier) as? IntervalTier)?.takeIf { r.index < it.size }?.confidenceOf(r.index)?.toDouble() ?: 1.0
        for (p in problems.sortedWith(compareBy<Problem>({ if (it.severity == mlabeler.core.check.Severity.Error) 0 else 1 }, { conf(it.ref) }, { it.ref.tier }, { it.ref.index }))) {
            if (seen.add(p.ref)) out += p.ref
        }
        val unsure = mutableListOf<Pair<IntervalRef, Double>>()
        for ((k, t) in d.tiers.withIndex()) if (t is IntervalTier) for (i in 0 until t.size) {
            val c = t.confidenceOf(i) ?: continue
            if (c < 0.8) unsure += IntervalRef(k, i) to c.toDouble()
        }
        for ((r, _) in unsure.sortedBy { it.second }) if (seen.add(r)) out += r
        return out
    }

    /** Selects the next ([step] 1) or previous (-1) place of [reviewQueue] after the selected one. */
    fun reviewStep(step: Int) {
        val q = reviewQueue()
        if (q.isEmpty()) { app.message(reviewNothing()); return }
        val cur = (selection as? Selection.Interval)?.ref
        val at = q.indexOf(cur)
        val next = when {
            at < 0 -> if (step > 0) 0 else q.size - 1
            else -> at + step
        }
        if (next !in q.indices) { app.message(reviewEnd.format(q.size)); return }
        selectInterval(q[next])
        app.message(reviewPos.format(next + 1, q.size))
    }

    /** What renaming the recording at [i] would touch (files, oto entries, csv rows) and why it can't be done. */
    fun planRename(i: Int, newStem: String): Workspace.FilePlan? = items.getOrNull(i)?.let { workspace.planRename(it, newStem.trim()) }

    /**
     * Renames the recording at [i] with every file named after it (labels, .trans, MIDI, UTAU caches), its oto
     * entries, its transcriptions.csv rows, marks and drawn pitch. Changes are saved first.
     */
    fun renameFile(i: Int, newStem: String) {
        val it = items.getOrNull(i) ?: return
        finishEditing()
        if (dirty) save(quiet = true)
        val openId = item?.id
        val wasOpen = i == index
        stop()
        try {
            val f0Old = f0Path(it.id)
            val renamed = workspace.rename(it, newStem.trim()) ?: return
            if (workspace.fs.exists(f0Old)) runCatching {
                workspace.fs.copy(f0Old, f0Path(renamed.id)); workspace.fs.delete(f0Old)
            }
            histories.remove(it.id)
            oto.forget()
            items = workspace.items
            labelIndex = null
            readLabelTimes()
            marksVersion++
            val target = if (wasOpen) renamed.id else openId
            index = items.indexOfFirst { x -> x.id == target }
            if (wasOpen && index >= 0) load(items[index])
            app.message(renamedFileT.format(Paths.name(it.audioPath), Paths.name(renamed.audioPath)))
        } catch (e: Exception) {
            app.message(fileOpFailedT.format(e.message ?: e.toString()), error = true)
        }
    }

    /** Moves the recording at [i] and its files into .mlabeler/trash and takes its entries out of oto.ini and csv. */
    fun trashFile(i: Int) {
        val it = items.getOrNull(i) ?: return
        finishEditing()
        if (dirty) save(quiet = true)
        val openId = item?.id
        val wasOpen = i == index
        stop()
        try {
            val dest = workspace.trash(it)
            histories.remove(it.id)
            oto.forget()
            items = workspace.items
            labelIndex = null
            readLabelTimes()
            marksVersion++
            index = if (wasOpen) -1 else items.indexOfFirst { x -> x.id == openId }
            if (wasOpen && items.isNotEmpty()) open(i.coerceAtMost(items.size - 1))
            app.message(trashedT.format(Paths.name(it.audioPath), workspace.relative(dest)))
        } catch (e: Exception) {
            app.message(fileOpFailedT.format(e.message ?: e.toString()), error = true)
        }
    }

    // ---------- units of the transcriptions over the whole folder ----------

    /** A place where a unit is or could be: the file, its first phoneme, how many, the times, whether it is chosen. */
    data class UnitPlace(val itemId: String, val unit: String, val index: Int, val size: Int, val start: Double, val end: Double, val chosen: Boolean)

    /** The .seg/.trans recordings of the folder: every chosen unit and every change between two phonemes. */
    suspend fun unitPlaces(progress: (Int, Int) -> Unit): List<UnitPlace> = withContext(Dispatchers.Default) {
        val segs = items.filter { it.labelFormat == mlabeler.core.format.LabelFormat.Seg }
        val out = mutableListOf<UnitPlace>()
        for ((n, it) in segs.withIndex()) {
            progress(n, segs.size)
            val d = (if (it.id == item?.id) committed else null) ?: runCatching {
                workspace.readLabels(it, AudioFiles.duration(workspace.fs, it.audioPath) ?: error(S.unsupportedAudio()))
            }.getOrNull() ?: continue
            val ph = d.tiers.getOrNull(d.phonemeTierIndex()) as? IntervalTier ?: continue
            val names = mlabeler.core.format.SegUnits.phonemeNames(ph)
            val unitsTier = d.tiers.filterIsInstance<IntervalTier>().firstOrNull { t -> t.name == mlabeler.core.format.SegUnits.TIER }
            val parsed = unitsTier?.let { u -> mlabeler.core.format.SegUnits.parse(u, ph) }.orEmpty()
            val chosen = parsed.associateBy { u -> u.index to u.phonemes.size }
            val places = (chosen.keys + (0 until names.size - 1).map { i -> i to 2 }).distinct()
            for ((i, size) in places) {
                // the unlabelled rest after the labels (they may end before the sound) is not a phoneme
                if (i < 0 || i + size > names.size || (i + size - 1 == ph.size - 1 && ph.texts.last().isEmpty())) continue
                // a kept transition plays as the lane has it, another a little around its change
                val b = chosen[i to size]?.bounds ?: mlabeler.core.format.SegUnits.defaultBounds(ph, i, size)
                out += UnitPlace(it.id, names.subList(i, i + size).joinToString(" "), i, size, b.first(), b.last(), (i to size) in chosen)
            }
        }
        progress(segs.size, segs.size)
        out
    }

    /** Plays the phonemes of [p] from its recording. */
    fun playPlace(p: UnitPlace) {
        val it = items.firstOrNull { x -> x.id == p.itemId } ?: return
        scope.launch {
            val a = withContext(Dispatchers.Default) { runCatching { workspace.fs.open(it.audioPath).use { s -> Wav.decode(s) } }.getOrNull() } ?: return@launch
            val s0 = (p.start * a.sampleRate).toInt().coerceIn(0, a.samples.size)
            val s1 = (p.end * a.sampleRate).toInt().coerceIn(s0, a.samples.size)
            playBuffer(Audio(a.sampleRate, a.samples.copyOfRange(s0, s1)))
        }
    }

    /** Saves the chosen units of the recordings in [changed] (file id → its places); returns the files written. */
    suspend fun applyUnits(changed: Map<String, List<Pair<Int, Int>>>): Int {
        var n = 0
        for ((id, places) in changed) {
            val it = items.firstOrNull { x -> x.id == id } ?: continue
            if (id == item?.id) {
                val d = committed ?: continue
                val ph = d.tiers.getOrNull(d.phonemeTierIndex()) as? IntervalTier ?: continue
                val u = d.tierIndex(mlabeler.core.format.SegUnits.TIER)
                val t = mlabeler.core.format.SegUnits.tierAt(ph, places, d.tiers.getOrNull(u) as? IntervalTier)
                updateDoc { x -> if (u >= 0) x.replace(u, t) else x.copy(tiers = x.tiers + t) }
                saveLabels(quiet = true)
                n++
                continue
            }
            val ok = withContext(Dispatchers.Default) {
                runCatching {
                    val a = workspace.fs.open(it.audioPath).use { s -> Wav.decode(s) }
                    val d = workspace.readLabels(it, a.duration)
                    val ph = d.tiers.getOrNull(d.phonemeTierIndex()) as? IntervalTier ?: return@runCatching false
                    val u = d.tierIndex(mlabeler.core.format.SegUnits.TIER)
                    val t = mlabeler.core.format.SegUnits.tierAt(ph, places, d.tiers.getOrNull(u) as? IntervalTier)
                    workspace.writeLabels(it, if (u >= 0) d.replace(u, t) else d.copy(tiers = d.tiers + t), a.duration)
                    histories.remove(it.id)
                    true
                }.getOrDefault(false)
            }
            if (ok) n++
        }
        items = workspace.items
        readLabelTimes()
        return n
    }

    // ---------- several files at once ----------

    /** Files picked in the list (by id) for doing something with all of them; the open file is apart from this. */
    var pickedFiles by mutableStateOf<Set<String>>(emptySet())
    private var pickAnchor: String? = null

    /** Ctrl+click: one file in or out of the picked ones. */
    fun togglePicked(item: Item) {
        pickedFiles = if (item.id in pickedFiles) pickedFiles - item.id else pickedFiles + item.id
        pickAnchor = item.id
    }

    /** Shift+click: every listed file from the last picked one to [item]. */
    fun pickRange(item: Item) {
        val list = filtered().map { it.second.id }
        val a = list.indexOf(pickAnchor ?: this.item?.id).takeIf { it >= 0 } ?: list.indexOf(this.item?.id)
        val b = list.indexOf(item.id)
        if (a < 0 || b < 0) { togglePicked(item); return }
        pickedFiles = pickedFiles + list.subList(minOf(a, b), maxOf(a, b) + 1)
    }

    fun clearPicked() { pickedFiles = emptySet(); pickAnchor = null }

    /** The picked files in the order of the list. */
    fun pickedItems(): List<Item> = items.filter { it.id in pickedFiles }

    /** Moves the files [ids] (with everything named after them) to the folder's trash, as [trashFile] does one. */
    fun trashFiles(ids: Set<String>) {
        finishEditing()
        if (dirty) save(quiet = true)
        stop()
        val openId = item?.id
        var moved = 0
        var dest = ""
        val failed = mutableListOf<String>()
        for (id in ids) {
            val it = workspace.items.firstOrNull { x -> x.id == id } ?: continue
            try {
                dest = workspace.trash(it)
                histories.remove(id)
                moved++
            } catch (e: Exception) {
                failed += Paths.name(it.audioPath) + ": " + (e.message ?: e.toString())
            }
        }
        oto.forget()
        items = workspace.items
        labelIndex = null
        readLabelTimes()
        marksVersion++
        clearPicked()
        index = items.indexOfFirst { x -> x.id == openId }
        if (index < 0 && items.isNotEmpty()) open(0)
        if (failed.isEmpty()) app.message(trashedManyT.format(moved, workspace.relative(dest)))
        else app.message(fileOpFailedT.format(failed.joinToString("; ")), error = true)
    }

    /**
     * Joins the recordings [files] (in this order) into a new one named [name] next to the first, [gap] seconds of
     * silence between them, with their labels: every interval tier of any of them, its times moved along (a file
     * without that tier leaves it unlabelled there). The labels are in the first file's format. With [removeOld] the
     * joined files go to the trash. Returns false when it couldn't (the message says why).
     */
    fun mergeFiles(files: List<Item>, name: String, gap: Double, removeOld: Boolean): Boolean {
        if (files.size < 2) return false
        finishEditing()
        if (dirty) save(quiet = true)
        stop()
        val first = files.first()
        val dir = Paths.parent(first.audioPath)
        val wavPath = Paths.join(dir, name.trim() + ".wav")
        if (name.isBlank() || name.any { it in "/\\:*?\"<>|" }) { app.message(fileOpFailedT.format(badMergeNameT()), error = true); return false }
        if (workspace.fs.exists(wavPath)) { app.message(fileOpFailedT.format(mergeExistsT.format(Paths.name(wavPath))), error = true); return false }
        return try {
            val parts = files.map { f ->
                val a = AudioFiles.read(workspace.fs, f.audioPath)
                val d = runCatching { if (f.id == item?.id) committed else null }.getOrNull() ?: runCatching { workspace.readLabels(f, a.duration) }.getOrNull()
                Triple(f, a, d)
            }
            val rate = parts.first().second.sampleRate
            val sounds = parts.map { (_, a, _) -> if (a.sampleRate == rate) a.samples else mlabeler.core.dsp.Stretch.resample(a.samples, a.sampleRate.toDouble() / rate) }
            val gapN = (gap * rate).toInt().coerceAtLeast(0)
            val all = FloatArray(sounds.sumOf { it.size } + gapN * (sounds.size - 1))
            val offsets = mutableListOf<Double>()
            var pos = 0
            for ((k, x) in sounds.withIndex()) {
                offsets += pos.toDouble() / rate
                x.copyInto(all, pos)
                pos += x.size + if (k < sounds.size - 1) gapN else 0
            }
            val total = all.size.toDouble() / rate
            // the tiers by name, in the order they first turn up
            val names = parts.flatMap { (_, _, d) -> d?.tiers?.filterIsInstance<IntervalTier>()?.map { it.name } ?: emptyList() }.distinct()
            val tiers = names.map { tierName ->
                val ivs = mutableListOf<Triple<Double, Double, String>>()
                for ((k, part) in parts.withIndex()) {
                    val t = part.third?.tiers?.filterIsInstance<IntervalTier>()?.firstOrNull { it.name == tierName } ?: continue
                    val o = offsets[k]
                    val len = sounds[k].size.toDouble() / rate
                    for (i in 0 until t.size) {
                        if (t.texts[i].isEmpty()) continue
                        val a = t.startOf(i).coerceIn(0.0, len)
                        val b = t.endOf(i).coerceIn(0.0, len)
                        if (b > a) ivs += Triple(o + a, o + b, t.texts[i])
                    }
                }
                IntervalTier.fromIntervals(tierName, ivs, total)
            }
            val doc = if (tiers.isEmpty()) LabelDoc.empty(total) else LabelDoc(tiers)
            workspace.fs.write(wavPath, Wav.encode16(Audio(rate, all)))
            items = workspace.scan()
            val newItem = items.first { it.audioPath == wavPath }
            workspace.writeLabels(newItem, doc, total, first.labelFormat ?: workspace.state.defaultFormat)
            if (removeOld) trashFiles(files.map { it.id }.toSet()) else { items = workspace.scan(); clearPicked() }
            items = workspace.items
            labelIndex = null
            readLabelTimes()
            marksVersion++
            items.indexOfFirst { it.audioPath == wavPath }.takeIf { it >= 0 }?.let { open(it) }
            app.message(mergedT.format(files.size, Paths.name(wavPath)))
            true
        } catch (e: Exception) {
            app.message(fileOpFailedT.format(e.message ?: e.toString()), error = true)
            false
        }
    }

    /**
     * Scans the folder again, keeping the open file. A recording renamed or moved by another program (Explorer)
     * stays open under its new name, and unsaved labels of recordings that left the list are never lost (see
     * [followVanished]).
     */
    fun rescan() {
        val id = item?.id
        val fresh = workspace.scan()
        val followed = followVanished(items, fresh)
        items = fresh
        labelIndex = null
        readLabelTimes()
        val target = id?.let { followed[it] ?: it }
        index = items.indexOfFirst { it.id == target }
        if (index >= 0 && target != id) {
            lastLoadedPath = items[index].audioPath
            loadReferences()
        }
        if (index < 0 && items.isNotEmpty()) open(0)
    }

    /** Size and time of each opened recording as it was read (see [followVanished]). */
    internal val audioStamps = mutableMapOf<String, Pair<Long, Long>>()

    private fun stampOf(path: String): Pair<Long, Long>? =
        runCatching { workspace.fs.size(path) to workspace.fs.lastModified(path) }.getOrNull()?.takeIf { it.second > 0 }

    /**
     * Recordings in [before] but not in [after] (renamed, moved or deleted by another program) that are open or have
     * unsaved labels: each follows the one new recording with the same size and time (a rename or a move keeps
     * both; among several, the one of the same type), so its labels, undo steps and marks go with it. When there is
     * no such recording, unsaved labels are written where they can't be lost (see [keepUnsaved]). Returns the new id
     * of each recording followed.
     */
    private fun followVanished(before: List<Item>, after: List<Item>): Map<String, String> {
        val now = after.mapTo(HashSet()) { it.id }
        val open = item?.id
        val gone = before.filter { it.id !in now && (it.id == open || histories[it.id]?.dirty == true) }
        if (gone.isEmpty()) return emptyMap()
        val was = before.mapTo(HashSet()) { it.id }
        val fresh = after.filter { it.id !in was }
        val freshStamps = fresh.associate { it.id to stampOf(it.audioPath) }
        val out = mutableMapOf<String, String>()
        for (old in gone) {
            val stamp = audioStamps[old.id]
            val same = if (stamp == null) emptyList() else fresh.filter { f -> f.id !in out.values && freshStamps[f.id] == stamp }
            val match = same.singleOrNull() ?: same.filter { Paths.ext(it.audioPath) == Paths.ext(old.audioPath) }.singleOrNull()
            val h = histories[old.id]
            if (match != null) {
                followFile(old, match)
                out[old.id] = match.id
                if (h?.dirty == true) app.message(followedT.format(old.id, match.id))
            } else if (h?.dirty == true) {
                keepUnsaved(old, h)
            }
        }
        return out
    }

    /** What this folder keeps about recording [old] (undo history, marks, drawn pitch…) now belongs to [new]. */
    private fun followFile(old: Item, new: Item) {
        histories.remove(old.id)?.let { histories[new.id] = it }
        openedOrder.indexOf(old.id).takeIf { it >= 0 }?.let { openedOrder[it] = new.id }
        labelMtime.remove(old.id)
        new.labelPath?.let { p -> labelMtime[new.id] = runCatching { workspace.fs.lastModified(p) }.getOrDefault(0L) }
        modelResults.remove(old.id)?.let { modelResults[new.id] = it }
        runCatching { workspace.moveItemFiles(old.id, new.id) }
        audioStamps.remove(old.id)?.let { audioStamps[new.id] = it }
        if (old.id in pickedFiles) pickedFiles = pickedFiles - old.id + new.id
        for ((from, to) in listOf(f0Path(old.id) to f0Path(new.id), gainPath(old.id) to gainPath(new.id))) runCatching {
            if (workspace.fs.exists(from)) { workspace.fs.copy(from, to); workspace.fs.delete(from) }
        }
        workspace.updateState { s ->
            val st = s.items[old.id]
            s.copy(items = if (st == null) s.items else s.items - old.id + (new.id to st), lastItem = if (s.lastItem == old.id) new.id else s.lastItem)
        }
    }

    /** A recording that is no longer in the list, as far as its [id] tells (its labels file is not known). */
    private fun itemFor(id: String) = Item(id, id.split('/').fold(workspace.root) { dir, part -> Paths.join(dir, part) }, null, null)

    /**
     * Writes the unsaved labels [h] of [old], a recording no longer in the list: next to it when it is still there
     * (only hidden from the list), else with all their tiers into .mlabeler/recovered, saying where. The history
     * goes in both cases; false (and the history kept) when even that write failed.
     */
    private fun keepUnsaved(old: Item, h: History<LabelDoc>): Boolean {
        val d = h.current
        try {
            if (workspace.fs.exists(old.audioPath)) {
                exclusiveWrite {
                    bumpWrite(old.id)
                    workspace.writeLabels(old, d, d.end, if (old.labelFormat == null) workspace.state.defaultFormat else null)
                }
            } else {
                val path = exclusiveWrite { workspace.writeRecovered(old.id, d) }
                app.message(recoveredT.format(old.id, workspace.relative(path)), error = true)
            }
        } catch (e: Exception) {
            app.message(S.cannotSave.format(e.message ?: e.toString()), error = true)
            return false
        }
        histories.remove(old.id)
        openedOrder.remove(old.id)
        if (history === h) {
            history = null
            committed = null
        }
        return true
    }

    fun marks(item: Item): ItemMarks {
        marksVersion
        return workspace.itemState(item.id).marks
    }

    fun bumpMarks() { marksVersion++ }

    /** Changes what this folder is labelled with; remembered in the folder. */
    fun setKind(m: Mode) {
        workspace.updateState { it.copy(kind = if (m == Mode.Oto) "oto" else "labels") }
        if (mode == m) return
        mode = m
        query = ""
        if (m == Mode.Oto) oto.onItemOpened()
    }

    fun setMarks(item: Item, transform: (ItemMarks) -> ItemMarks) {
        workspace.updateItem(item.id) { it.copy(marks = transform(it.marks)) }
        marksVersion++
    }

    /** Words of every label file, for searching files by phoneme. Built in the background on the first search. */
    internal var labelIndex by mutableStateOf<Map<String, Set<String>>?>(null)
    private var indexJob: Job? = null

    private fun ensureLabelIndex() {
        if (labelIndex != null || indexJob?.isActive == true) return
        val list = items
        indexJob = scope.launch {
            labelIndex = withContext(Dispatchers.Default) {
                list.associate { item ->
                    val words = item.labelPath?.let { p ->
                        runCatching { decodeGuess(workspace.fs.read(p), "UTF-8").first }.getOrNull()
                            ?.split(Regex("[\\s,\"]+"))?.filter { it.isNotEmpty() && it.toDoubleOrNull() == null }?.toSet()
                    } ?: emptySet()
                    item.id to words
                }
            }
        }
    }

    fun filtered(): List<Pair<Int, Item>> {
        marksVersion
        val q = query.trim().lowercase()
        if (q.isEmpty() && filter == FileFilter.All) return items.mapIndexed { i, it -> i to it }
        val tokens = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (q.isNotEmpty()) ensureLabelIndex()
        val index = labelIndex
        return items.withIndex().filter { (_, it) ->
            (q.isEmpty() || it.id.lowercase().contains(q) || (index?.get(it.id)?.let { w -> tokens.all { t -> t in w } } == true)) && when (filter) {
                FileFilter.All -> true
                FileFilter.NotDone -> !marks(it).done
                FileFilter.Starred -> marks(it).star
                FileFilter.NoLabels -> it.labelPath == null
            }
        }.map { it.index to it.value }
    }

    fun open(i: Int) {
        finishEditing()
        if (i == index && audio != null) return
        if (i !in items.indices) {
            index = -1
            return
        }
        // the labels of the file being left are written in the background: switching files is not held up by the
        // disk, and the next read of that file waits for this write (UX spec A7/A8)
        if (settings.edit.saveOnSwitch && labelsDirty) saveLabelsInBackground()
        rememberView()
        carriedZoom = if (audio != null) pixelsPerSecond else null
        stop()
        index = i
        val it = items[i]
        workspace.updateState { s -> s.copy(lastItem = it.id) }
        load(it)
        // keys (Delete, Space…) go to the editor again after a click in the file list
        runCatching { requestFocus() }
    }

    fun openRelative(delta: Int) {
        finishEditing()
        val list = filtered()
        if (list.isEmpty()) return
        val pos = list.indexOfFirst { it.first == index }
        val next = if (pos < 0) 0 else (pos + delta).coerceIn(0, list.size - 1)
        open(list[next].first)
    }

    private fun rememberView() {
        val it = item ?: return
        workspace.updateItem(it.id) { s -> s.copy(viewStart = viewStart, pixelsPerSecond = pixelsPerSecond) }
    }

    /** Modification time of the open recording when it was read. */
    private var audioMtime = 0L

    /** Plays a prepared piece of sound (e.g. a cleaning preview). */
    fun playBuffer(a: Audio) {
        stop()
        runCatching { player.play(a, 0, a.samples.size, false) }.onFailure { app.message(S.cannotPlay.format(it.message ?: it.toString()), error = true); return }
        playing = true
        playJob = scope.launch {
            delay(30)
            while (isActive && player.isPlaying) delay(30)
            playing = false
        }
    }

    /** Reads the open recording again (after it was changed on disk); labels, undo history and view stay. */
    fun reloadAudio() {
        if (workspace.audioChanged()) rescan()
        val it = item ?: return
        finishEditing()
        rememberView()
        stop()
        // what is on screen stays until the changed sound is ready, so nothing flickers
        if (audio != null && loadError == null && it.audioPath == lastLoadedPath) { load(it, keep = true); return }
        val sel = selection
        // the view stays exactly where it was (a cut or a fade must not jump to the whole file)
        val view = viewStart to pixelsPerSecond
        load(it)
        pendingSelection = sel
        pendingView = view
    }

    private var pendingView: Pair<Double, Double>? = null

    private var pendingSelection: Selection? = null
    private var lastLoadedPath = ""
    /** Scale of the previously open file, carried to the next one when [EditSettings.keepZoom] is on. */
    private var carriedZoom: Double? = null

    /** Lets go of the sound and everything worked out from it. */
    private fun dropSound() {
        audio = null
        peaks = null
        pitch = null
        f0Edits = null
        gainEdits = null
        power = null
        formantsJob?.cancel()
        formants = null
        spectrogram = null
    }

    /**
     * Reads [item] and shows it. [keep]: it is the recording already open, its sound was changed; the old waveform,
     * spectrogram, curves, view, selection and tools stay until the new ones take their places.
     */
    private fun load(item: Item, keep: Boolean = false) {
        loadJob?.cancel()
        // (a spectrogram of the sound before would otherwise take the place of the new one)
        specJob?.cancel()
        // the recording's time is read with it in the background; 0 until then (the watch waits for it)
        audioMtime = 0L
        if (item.audioPath != lastLoadedPath) cleanup.clearFound()
        lastLoadedPath = item.audioPath
        if (!keep) {
            dropSound()
            f0Pencil = false
            vuvTool = false
            dynPencil = false
            references = emptyList()
            selection = Selection.None
        }
        loadError = null
        range = null
        editingText = null
        loading = true
        val cached = histories[item.id]
        forgetOldHistories(item.id)
        history = cached
        committed = cached?.current
        docVersion++
        // the neighbour decoded ahead of time: taken when this is it, else let go (only one is kept)
        prefetchJob?.cancel()
        val candidate = prefetched?.takeIf { it.path == item.audioPath }
        prefetched = null
        loadJob = scope.launch {
            // the sound and its peaks come together, so the waveform is there in the first frame it is shown
            // (UX spec A7); the labels follow, read after a write of this file still going on
            val (mtime, stamp) = withContext(Dispatchers.Default) {
                runCatching { workspace.fs.lastModified(item.audioPath) }.getOrDefault(0L) to stampOf(item.audioPath)
            }
            ensureActive()
            audioMtime = mtime
            // to follow the recording when another program renames or moves it (see followVanished)
            if (stamp != null) audioStamps[item.id] = stamp
            val ready = candidate?.takeIf { it.mtime == mtime }
            val decoded = ready?.let { Result.success(it.audio to it.peaks) } ?: withContext(Dispatchers.Default) {
                runCatching {
                    val a = AudioFiles.read(workspace.fs, item.audioPath)
                    a to Peaks.build(a.samples, a.sampleRate)
                }
            }
            ensureActive()
            val (a, builtPeaks) = decoded.getOrElse {
                loading = false
                if (keep) dropSound()
                // a recording too long for the memory of this device: said plainly (not "Java heap space")
                val why = if (it is OutOfMemoryError) tooLongForMemory() else it.message ?: it.toString()
                loadError = S.cannotOpen.format(item.name, why)
                return@launch
            }
            if (cached == null) {
                val (mtime, d) = loadLabelsFor(item, a.duration)
                ensureActive()
                labelMtime[item.id] = mtime
                val docValue = d.getOrElse {
                    app.message(S.labelsUnreadable.format(it.message ?: ""), error = true)
                    LabelDoc.empty(a.duration)
                }
                val h = History(docValue)
                histories[item.id] = h
                history = h
                committed = docValue
            }
            audio = a
            peaks = builtPeaks
            if (keep) {
                // worked out again for the new sound when they are shown
                formantsJob?.cancel()
                formants = null
            }
            val st = workspace.itemState(item.id)
            val carried = carriedZoom
            carriedZoom = null
            if (keep) {
                clampView()
            } else if (carried != null && settings.edit.keepZoom) {
                // the same scale as the file before; the place in this file where it was left (or its start)
                pixelsPerSecond = carried
                viewStart = if (st.pixelsPerSecond > 0) st.viewStart else 0.0
                clampView()
            } else if (st.pixelsPerSecond > 0) {
                pixelsPerSecond = st.pixelsPerSecond
                viewStart = st.viewStart
                clampView()
            } else {
                fitStart()
            }
            pendingView?.let { (start, pps) -> pendingView = null; pixelsPerSecond = pps; viewStart = start; clampView() }
            if (!keep || activeTier !in (doc?.tiers?.indices ?: IntRange.EMPTY)) activeTier = doc?.phonemeTierIndex() ?: 0
            pendingRange?.let { (a0, b0) -> pendingRange = null; range = a0 to b0; reveal(a0, b0) }
            pendingInterval?.let { (tierName, i) ->
                pendingInterval = null
                val k = doc?.tierIndex(tierName) ?: -1
                if (k >= 0) selectInterval(IntervalRef(k, i))
            }
            pendingSelection?.let { selection = it; pendingSelection = null }
            loading = false
            docChanged()
            oto.onItemOpened()
            loadReferences()
            // what the eye needs first: the spectrogram, then the loudness and the pitch lanes (UX spec A7)
            computeSpectrogram(a, keepOld = keep && spectrogram != null)
            power = withContext(Dispatchers.Default) { mlabeler.core.dsp.Pitch.power(a.samples, a.sampleRate) }
            loadGainEdits()
            val hadPitch = pitch != null
            pitch = withContext(Dispatchers.Default) { pitchOf(item, a) }
            loadF0Edits()
            // (the pitch lane doesn't jump after a change of the sound)
            if (!hadPitch) fitPitchRange()
            schedulePrefetch()
        }
    }

    // ---------- the next file, decoded ahead of time ----------

    /** The recording after the open one in the list, decoded with its peaks while the user looks at this one. */
    private class Prefetched(val path: String, val mtime: Long, val audio: Audio, val peaks: Peaks)
    private var prefetched: Prefetched? = null
    private var prefetchJob: Job? = null

    /**
     * After 300 ms with nothing else to do, decodes the next file of the list (at most one is kept; on a phone
     * only recordings shorter than a minute). It runs after the open file's own analysis, so it never makes that
     * one later; opening another file or [trimMemory] drops it.
     */
    private fun schedulePrefetch() {
        prefetchJob?.cancel()
        val list = filtered()
        val pos = list.indexOfFirst { it.first == index }
        val next = list.getOrNull(pos + 1)?.second ?: return
        if (prefetched?.path == next.audioPath) return
        prefetched = null
        prefetchJob = scope.launch {
            delay(300)
            val got = withContext(Dispatchers.Default) {
                runCatching {
                    val mtime = workspace.fs.lastModified(next.audioPath)
                    // a phone keeps only a short neighbour, and learns the length from a WAV header (finding the
                    // length of another format means decoding it); a computer skips very long ones (twice the memory)
                    val header = runCatching { workspace.fs.open(next.audioPath).use { s -> Wav.duration(s) } }.getOrNull()
                    if (Platform.isMobile && (header == null || header >= 60.0)) return@runCatching null
                    if (header != null && header >= 20 * 60.0) return@runCatching null
                    val a = AudioFiles.read(workspace.fs, next.audioPath)
                    ensureActive()
                    if (a.duration >= (if (Platform.isMobile) 60.0 else 20 * 60.0)) return@runCatching null
                    Prefetched(next.audioPath, mtime, a, Peaks.build(a.samples, a.sampleRate))
                }.getOrNull()
            }
            ensureActive()
            prefetched = got
        }
    }

    private fun dropPrefetch() {
        prefetchJob?.cancel()
        prefetchJob = null
        prefetched = null
    }

    // ---------- document ----------

    private fun docChanged() {
        docVersion++
        recheck()
    }

    /** Runs the checks again on the open labels (after their settings changed: a kind turned off or on). */
    fun recheck() {
        val d = committed ?: return
        val builtIn = Checks.run(d, settings.checks)
        problems = shownProblems(d, builtIn + scriptProblems.takeIf { scriptDoc === d }.orEmpty())
        runScripts(d, builtIn)
    }

    /** Skipped problems of this folder (Skip this check), kept in .mlabeler. */
    private val problemSkips by lazy { ProblemSkips(workspace.fs, workspace.metaDir) }
    /** Problems of the open file hidden because they were skipped (the problems list offers to bring them back). */
    var skippedProblems by mutableIntStateOf(0)
        private set
    /** Skipped problems in the whole folder (shown on the settings page); bumped by every change. */
    var skippedInFolder by mutableIntStateOf(0)
        private set

    /** [found] without the kinds turned off and the problems skipped in this file. */
    private fun shownProblems(d: LabelDoc, found: List<Problem>): List<Problem> {
        val s = settings.checks
        val skipped = item?.let { problemSkips.of(it.id) }.orEmpty()
        var hidden = 0
        val out = found.filter { p ->
            if (!s.enabled(p.kind)) return@filter false
            val skip = skipped.isNotEmpty() && ProblemSkips.key(d, p) in skipped
            if (skip) hidden++
            !skip
        }
        skippedProblems = hidden
        skippedInFolder = problemSkips.count()
        return out
    }

    /** Hides [p] in this file for good (Skip this check); it comes back when its interval changes. */
    fun skipProblem(p: Problem) {
        val d = committed ?: return
        val id = item?.id ?: return
        val key = ProblemSkips.key(d, p) ?: return
        problemSkips.add(id, key)
        recheck()
    }

    /** Turns off every check of [kind] (All such checks off); Settings → Checks turns it back on. */
    fun disableProblemKind(kind: Problem.Kind) {
        app.update { it.copy(checks = it.checks.disable(kind)) }
        recheck()
    }

    /** Turns [kind] back on; null = every kind. */
    fun enableProblemKind(kind: Problem.Kind?) {
        app.update { it.copy(checks = it.checks.enable(kind)) }
        recheck()
    }

    /** Brings back the skipped problems of the open file, or ([all]) of every file of the folder. */
    fun resetSkippedProblems(all: Boolean) {
        problemSkips.clear(if (all) null else item?.id ?: return)
        skippedInFolder = problemSkips.count()
        recheck()
    }

    private var scriptProblems: List<mlabeler.core.check.Problem> = emptyList()
    private var scriptDoc: LabelDoc? = null
    private var scriptJob: Job? = null
    /** Own check scripts, read again when the folder opens or the settings page asks (read off the UI thread). */
    var checkScripts by mutableStateOf<List<mlabeler.app.plugins.CheckScripts.Script>>(emptyList())
    private var scriptsLoad: Job? = null

    fun reloadCheckScripts() {
        scriptsLoad?.cancel()
        scriptsLoad = scope.launch {
            val loaded = withContext(Dispatchers.Default) {
                runCatching { mlabeler.app.plugins.CheckScripts.load(workspace.root) }.getOrDefault(emptyList())
            }
            checkScripts = loaded
            docChanged()
        }
    }

    // after the fields above: the first read may finish at once
    init { reloadCheckScripts() }

    private fun runScripts(d: LabelDoc, builtIn: List<mlabeler.core.check.Problem>) {
        scriptJob?.cancel()
        val scripts = checkScripts
        if (!settings.checks.scripts || !settings.checks.enabled(Problem.Kind.Script) || scripts.isEmpty()) { scriptProblems = emptyList(); return }
        val name = item?.name ?: ""
        val dur = duration
        scriptJob = scope.launch {
            delay(250)
            // the scripts and the conversion of the labels for them run off the UI thread (UX spec A8)
            val found = withContext(Dispatchers.Default) {
                runCatching { mlabeler.app.plugins.CheckScripts.run(scripts, d, name, dur) }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; emptyList() }
            }
            // a result for labels that changed meanwhile is dropped: the newer run brings its own
            if (committed !== d) return@launch
            scriptProblems = found
            scriptDoc = d
            problems = shownProblems(d, builtIn + found)
        }
    }

    /** Sound editing mode: the recording is changed; the labels only when that is allowed ([labelsLocked]) or with cut sound. */
    private var soundModeOn by mutableStateOf(false)
    var soundMode: Boolean
        get() = soundModeOn
        set(v) {
            soundModeOn = v
            if (!v) { brush = false; clearMask() }
        }

    /** Sound editing: the brush paints a part of the spectrogram ([spectralMask]); Delete removes that sound. */
    var brush by mutableStateOf(false)
    /** What the brush painted, in time and mel, for the file [maskItem]. */
    val spectralMask = mlabeler.core.dsp.SpectralMask()
    var maskItem: String? = null
    /** Changes with every dab, so the picture of the mask is drawn again. */
    var maskVersion by mutableStateOf(0)
    /** The brush over the spectrogram (pixels), for its circle; null elsewhere. */
    var brushAt by mutableStateOf<Pair<Float, Float>?>(null)

    fun clearMask() {
        maskStrokes.clear()
        maskRedo.clear()
        if (spectralMask.dabs.isEmpty()) return
        spectralMask.clear()
        maskVersion++
    }

    /** Where each brush stroke starts in [spectralMask]: strokes add up and Ctrl+Z takes them back one by one. */
    private val maskStrokes = ArrayList<Int>()
    /** Strokes taken back with Ctrl+Z, for Ctrl+Y. */
    private val maskRedo = ArrayList<List<mlabeler.core.dsp.SpectralMask.Dab>>()

    /** Starts a brush stroke: it adds to what is painted on this file (an erasing one takes from it). */
    fun beginBrushStroke() {
        val id = item?.id
        if (maskItem != id) { clearMask(); maskItem = id }
        maskStrokes.add(spectralMask.dabs.size)
        maskRedo.clear()
        maskVersion++
    }

    val canUndoBrush: Boolean get() { maskVersion; return soundMode && maskItem == item?.id && maskStrokes.isNotEmpty() }
    val canRedoBrush: Boolean get() { maskVersion; return soundMode && maskItem == item?.id && maskRedo.isNotEmpty() }

    /** Takes back the last brush stroke not yet applied to the sound. */
    fun undoBrushStroke(): Boolean {
        if (!canUndoBrush) return false
        val start = maskStrokes.removeAt(maskStrokes.size - 1).coerceIn(0, spectralMask.dabs.size)
        maskRedo.add(spectralMask.dabs.subList(start, spectralMask.dabs.size).toList())
        spectralMask.truncate(start)
        maskVersion++
        return true
    }

    fun redoBrushStroke(): Boolean {
        if (!canRedoBrush) return false
        val dabs = maskRedo.removeAt(maskRedo.size - 1)
        maskStrokes.add(spectralMask.dabs.size)
        dabs.forEach { spectralMask.add(it) }
        maskVersion++
        return true
    }

    /** A change of the "segments" lane (a plan for cutting, not labels of the sound) is allowed in sound editing too. */
    fun updateSegmentsLane(transform: (LabelDoc) -> LabelDoc) {
        audioEditCommit = true
        try { updateDoc(transform) } finally { audioEditCommit = false }
    }
    private var audioEditCommit = false

    fun commit(newDoc: LabelDoc) {
        if (labelsLocked && !audioEditCommit) {
            dragDoc = null
            app.message(mlabeler.app.ui.SoundTitles.locked())
            return
        }
        lastEdit = now()
        val h = history ?: return
        audioRedo.clear()
        refRedo.clear()
        h.push(newDoc)
        committed = h.current
        dragDoc = null
        docChanged()
    }

    // ---------- changes of the recording itself, undone with Ctrl+Z in order with label changes ----------

    /** A change of the audio file: its bytes before and after, whether labels were changed with it, and the label
     *  version right after it (the step is next to undo only while the labels are still at that version). */
    private class AudioStep(val path: String, val before: ByteArray, val after: ByteArray, val labels: Boolean, var version: Long)
    private val soundSavedT = mlabeler.app.i18n.L("the sound is already in {0} (its changes are written at once)", "звук уже в {0} (его изменения записываются сразу)")
    private val layoutFixedT = mlabeler.app.i18n.L("йцук → qwer: {0} → {1}", "йцук → qwer: {0} → {1}")
    private val audioUndo = ArrayDeque<AudioStep>()
    private val audioRedo = ArrayDeque<AudioStep>()

    /** Writes [after] to [path] (the open recording) and, when given, [labels] as one undo step. */
    fun applyAudioEdit(path: String, before: ByteArray, after: ByteArray, labels: LabelDoc?) {
        workspace.fs.write(path, after)
        val v0 = history?.version
        if (labels != null) { audioEditCommit = true; try { commit(labels) } finally { audioEditCommit = false } }
        audioRedo.clear()
        audioUndo.addLast(AudioStep(path, before, after, history?.version != v0, history?.version ?: 0))
        // kept in memory: a few steps, at most ~400 MB
        while (audioUndo.size > 1 && (audioUndo.size > 20 || audioUndo.sumOf { it.before.size.toLong() + it.after.size } > 400L shl 20)) audioUndo.removeFirst()
        reloadAudio()
    }

    private fun audioStepToUndo(): AudioStep? = audioUndo.lastOrNull()?.takeIf { it.path == item?.audioPath && it.version == (history?.version ?: 0) }
    private fun audioStepToRedo(): AudioStep? = audioRedo.lastOrNull()?.takeIf { it.path == item?.audioPath && it.version == (history?.version ?: 0) }
    val canUndoAudio: Boolean get() { docVersion; return audioStepToUndo() != null }

    /** Undoes the last change of the recording (and the label change made with it). */
    fun undoAudio(): Boolean {
        val s = audioStepToUndo() ?: return false
        audioUndo.removeLast()
        workspace.fs.write(s.path, s.before)
        val h = history
        if (s.labels && h != null && h.undo()) { committed = h.current; fixSelection(); docChanged() }
        s.version = history?.version ?: 0
        audioRedo.addLast(s)
        reloadAudio()
        docVersion++
        return true
    }

    private fun redoAudio(): Boolean {
        val s = audioStepToRedo() ?: return false
        audioRedo.removeLast()
        workspace.fs.write(s.path, s.after)
        val h = history
        if (s.labels && h != null && h.redo()) { committed = h.current; fixSelection(); docChanged() }
        s.version = history?.version ?: 0
        audioUndo.addLast(s)
        reloadAudio()
        docVersion++
        return true
    }

    fun undo() {
        // brush strokes not yet applied to the sound go first, one by one
        if (undoBrushStroke()) return
        if (maskRedo.isNotEmpty()) { maskRedo.clear(); maskVersion++ }
        if (runCatching { undoRef() }.getOrElse { app.message(it.message ?: it.toString(), error = true); true }) return
        if (runCatching { undoAudio() }.getOrElse { app.message(it.message ?: it.toString(), error = true); true }) return
        if (mode == Mode.Oto) return oto.undo()
        val h = history ?: return
        val before = committed
        if (h.undo()) {
            committed = h.current
            showChanges(before, committed)
            fixSelection()
            docChanged()
        }
    }

    fun redo() {
        if (redoBrushStroke()) return
        if (runCatching { redoRef() }.getOrElse { app.message(it.message ?: it.toString(), error = true); true }) return
        if (runCatching { redoAudio() }.getOrElse { app.message(it.message ?: it.toString(), error = true); true }) return
        if (mode == Mode.Oto) return oto.redo()
        val h = history ?: return
        val before = committed
        if (h.redo()) {
            committed = h.current
            showChanges(before, committed)
            fixSelection()
            docChanged()
        }
    }

    private fun fixSelection() {
        val d = doc ?: return
        val sel = selection
        val ok = when (sel) {
            is Selection.Interval -> (d.tiers.getOrNull(sel.ref.tier) as? IntervalTier)?.let { sel.ref.index < it.size } == true
            is Selection.Bound -> (d.tiers.getOrNull(sel.ref.tier) as? IntervalTier)?.let { sel.ref.bound < it.bounds.size } == true
            Selection.None -> true
            is Selection.Note -> (d.tiers.getOrNull(sel.tier) as? mlabeler.core.model.NoteTier)?.let { sel.index < it.notes.size } == true
        }
        if (!ok) selection = Selection.None
        if (activeTier !in d.tiers.indices) activeTier = 0
    }

    fun save(quiet: Boolean = false): Boolean {
        if (mode == Mode.Oto) return oto.save(quiet)
        return saveLabels(quiet)
    }

    /**
     * Pitch of the recording: analysed here, and where a .ds has its own f0 (from the dataset's pitch extractor),
     * that f0 instead.
     */
    private fun pitchOf(item: Item, a: Audio): mlabeler.core.dsp.Curve {
        val own = mlabeler.core.dsp.Pitch.yin(a.samples, a.sampleRate)
        val path = item.labelPath
        if (item.labelFormat != mlabeler.core.format.LabelFormat.Ds || path == null) return own
        val ds = runCatching { mlabeler.core.format.DsFile.readF0(workspace.fs.read(path).decodeToString()) }.getOrDefault(emptyList())
        if (ds.isEmpty()) return own
        val v = own.values.copyOf()
        for (i in v.indices) {
            val t = i * own.hop
            for ((off, step, f0) in ds) {
                val j = kotlin.math.round((t - off) / step).toInt()
                if (j in f0.indices) { v[i] = f0[j]; break }
            }
        }
        return mlabeler.core.dsp.Curve(own.hop, v)
    }

    /** Drawn f0 at a time (Hz), for writing it into a .ds; null where nothing was drawn. */
    private fun drawnF0At(time: Double): Float? {
        val e = f0Edits ?: return null
        val hop = pitch?.hop ?: return null
        return e.getOrNull(kotlin.math.round(time / hop).toInt())?.takeIf { !it.isNaN() }
    }

    internal fun saveLabels(quiet: Boolean): Boolean {
        val it = item ?: return true
        val d = committed ?: return true
        val h = history ?: return true
        try {
            // a background write of this file not yet on disk becomes stale: only the newest labels stay there
            val updated = exclusiveWrite {
                bumpWrite(it.id)
                workspace.writeLabels(it, d, duration, if (it.labelFormat == null) (workspace.state.defaultFormat) else null,
                    f0 = if (f0Edits != null) ::drawnF0At else null)
            }
            items = items.map { x -> if (x.id == it.id) updated else x }
            h.markSaved()
            labelIndex = null
            updated.labelPath?.let { p -> labelTimes = labelTimes + (updated.id to (runCatching { workspace.fs.lastModified(p) }.getOrNull() ?: 0L)) }
            labelMtime[updated.id] = updated.labelPath?.let { p -> workspace.fs.lastModified(p) } ?: 0L
            docVersion++
            if (!quiet) {
                // the sound is written at once by every change, not by this command: said, or it looks unsaved
                val sound = audioUndo.any { s -> s.path == it.audioPath } || audioRedo.any { s -> s.path == it.audioPath }
                app.message(S.saved.format(Paths.name(updated.labelPath ?: "")) + if (sound) " · " + soundSavedT.format(Paths.name(it.audioPath)) else "")
            }
            return true
        } catch (e: Exception) {
            app.message(S.cannotSave.format(e.message ?: e.toString()), error = true)
            return false
        }
    }

    /**
     * Writes the open file's labels in the background (switching files, autosave): the file is read again only
     * after this write is through ([labelIo] keeps the order, see [loadLabelsFor]). The undo history stays dirty
     * until the write succeeds, so a failure is written again when the folder closes.
     */
    internal fun saveLabelsInBackground() {
        val h = history ?: return
        val it = item ?: run {
            // the open recording left the list (see rescan): its unsaved labels are not dropped with it
            val id = histories.entries.firstOrNull { e -> e.value === h }?.key
            if (h.dirty && id != null) keepUnsaved(itemFor(id), h)
            return
        }
        val d = committed ?: return
        val dur = duration
        val format = if (it.labelFormat == null) workspace.state.defaultFormat else null
        // what is drawn now: the next file clears f0Edits and pitch before this write may run
        val f0 = f0Edits?.copyOf()?.let { e -> pitch?.hop?.let { hop -> { t: Double -> e.getOrNull(kotlin.math.round(t / hop).toInt())?.takeIf { v -> !v.isNaN() } } } }
        writeInBackground(it, h, d, dur, format, f0)
    }

    private fun writeInBackground(it: Item, h: History<LabelDoc>, d: LabelDoc, dur: Double, format: mlabeler.core.format.LabelFormat?, f0: ((Double) -> Float?)?) {
        val version = h.version
        val seq = exclusiveWrite { bumpWrite(it.id) }
        // a write of this file still going on: this one goes after it
        val previous = labelWrites[it.id]?.job
        val job = scope.launch {
            previous?.join()
            val result = withContext(labelIo) {
                runCatching {
                    // a newer write was asked for meanwhile (here or by a save on the UI thread): this one is older
                    val updated = exclusiveWrite { if (writeSeq[it.id] != seq) null else workspace.writeLabels(it, d, dur, format, f0 = f0) }
                        ?: return@runCatching null
                    updated to (updated.labelPath?.let { p -> runCatching { workspace.fs.lastModified(p) }.getOrNull() } ?: 0L)
                }
            }
            result.onSuccess { r ->
                val (updated, mtime) = r ?: return@onSuccess
                items = items.map { x -> if (x.id == it.id) updated else x }
                labelIndex = null
                labelTimes = labelTimes + (updated.id to mtime)
                labelMtime[updated.id] = mtime
                // edited again while it was written: it stays dirty and is written again later
                if (h.version == version) h.savedVersion = version
                docVersion++
            }.onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                app.message(S.cannotSave.format(e.message ?: e.toString()), error = true)
            }
        }
        labelWrites[it.id] = LabelWrite(job, version)
    }

    /**
     * Per file: bumped by every write asked for, so a background write that waited can tell it is stale. Read and
     * changed only inside [exclusiveWrite], so the check and the write it allows are one step.
     */
    private val writeSeq = mutableMapOf<String, Int>()
    private fun bumpWrite(id: String): Int = ((writeSeq[id] ?: 0) + 1).also { writeSeq[id] = it }

    /**
     * Label files are written by one thread at a time: a save on the UI thread (Ctrl+S, closing) and one in the
     * background never write together, and a stale background write can't land after a newer one. Writes take
     * milliseconds, so the wait is a short spin.
     */
    @OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
    private val writing = kotlin.concurrent.atomics.AtomicInt(0)

    @OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
    private inline fun <T> exclusiveWrite(write: () -> T): T {
        while (!writing.compareAndSet(0, 1)) { /* another write of labels is finishing */ }
        try { return write() } finally { writing.store(0) }
    }

    /** Waits for writes of [it] still going on, then reads its labels and their time (off the UI thread). */
    private suspend fun loadLabelsFor(it: Item, duration: Double): Pair<Long, Result<LabelDoc>> {
        labelWrites[it.id]?.job?.join()
        // the write may have made the file (a recording without labels gets them on its first save)
        val fresh = items.firstOrNull { x -> x.id == it.id } ?: it
        return withContext(labelIo) {
            val mtime = runCatching { fresh.labelPath?.let { p -> workspace.fs.lastModified(p) } ?: 0L }.getOrDefault(0L)
            mtime to runCatching { workspace.readLabels(fresh, duration) }
        }
    }

    /** Includes files edited earlier with save-on-switch disabled. Failed writes keep their undo histories dirty. */
    fun savePendingChanges(): Boolean {
        finishEditing()
        var saved = !labelsDirty || saveLabels(quiet = true)
        for ((id, h) in histories.toList()) {
            if (!h.dirty || id == item?.id) continue
            try {
                val original = items.firstOrNull { it.id == id }
                if (original == null) {
                    // gone from the folder without being followed (see rescan): the labels go where they can't be
                    // lost, and closing is not held up by a recording that isn't there
                    if (!keepUnsaved(itemFor(id), h)) saved = false
                    continue
                }
                val d = h.current
                // a background write of this file (saved on switching) not yet on disk is not needed any more
                val updated = exclusiveWrite {
                    bumpWrite(id)
                    workspace.writeLabels(original, d, d.end,
                        if (original.labelFormat == null) workspace.state.defaultFormat else null)
                }
                items = items.map { if (it.id == id) updated else it }
                h.markSaved()
            } catch (e: Exception) {
                saved = false
                app.message(S.cannotSave.format(e.message ?: e.toString()), error = true)
            }
        }
        if (!oto.save(quiet = true)) saved = false
        labelIndex = null
        docVersion++
        return saved
    }

    fun saveAllOnClose(): Boolean {
        if (settings.edit.saveOnSwitch && !savePendingChanges()) return false
        rememberView()
        dropPrefetch()
        player.release()
        scope.cancel()
        return true
    }

    // ---------- selection ----------

    private fun tier(i: Int) = doc?.tiers?.getOrNull(i) as? IntervalTier

    fun selectInterval(ref: IntervalRef, reveal: Boolean = true) {
        // a list may still show an interval that is gone
        if (tier(ref.tier)?.let { ref.index !in 0 until it.size } == true) return
        selection = Selection.Interval(ref)
        // one selection at a time: a selected phoneme replaces a selected part
        range = null
        activeTier = ref.tier
        if (reveal) tier(ref.tier)?.let { reveal(it.startOf(ref.index), it.endOf(ref.index)) }
    }

    fun selectBound(ref: BoundRef, reveal: Boolean = true) {
        selection = Selection.Bound(ref)
        activeTier = ref.tier
        if (reveal) tier(ref.tier)?.let { reveal(it.bounds[ref.bound], it.bounds[ref.bound]) }
    }

    /** Next/previous interval in the active tier. */
    fun stepInterval(delta: Int) {
        val t = tier(activeTier) ?: return
        val cur = when (val s = selection) {
            is Selection.Interval -> if (s.ref.tier == activeTier) s.ref.index else null
            is Selection.Bound -> if (s.ref.tier == activeTier) (if (delta > 0) s.ref.bound - 1 else s.ref.bound) else null
            else -> null
        }
        val next = when {
            cur == null -> t.indexAt(cursor ?: (viewStart + visibleDuration / 2)).coerceAtLeast(0)
            else -> (cur + delta).coerceIn(0, t.size - 1)
        }
        selectInterval(IntervalRef(activeTier, next))
    }

    /** Left/right: from an interval to its boundary, from a boundary to the next boundary. */
    fun stepBound(delta: Int) {
        val t = tier(activeTier) ?: return
        val next = when (val s = selection) {
            is Selection.Interval -> if (delta < 0) s.ref.index else s.ref.index + 1
            is Selection.Bound -> (s.ref.bound + delta).coerceIn(0, t.bounds.size - 1)
            else -> t.nearestBound(cursor ?: (viewStart + visibleDuration / 2))
        }
        selectBound(BoundRef(activeTier, next))
    }

    fun stepTier(delta: Int) {
        val d = doc ?: return
        val time = selectionTime() ?: cursor ?: (viewStart + visibleDuration / 2)
        var k = activeTier
        val hidden = hiddenTierIndices
        do {
            k += delta
        } while (k in d.tiers.indices && (d.tiers[k] !is IntervalTier || k in hidden))
        if (k !in d.tiers.indices) return
        val t = d.tiers[k] as IntervalTier
        if (selection is Selection.Bound) selectBound(BoundRef(k, t.nearestBound(time)), reveal = false)
        else selectInterval(IntervalRef(k, t.indexAt(time).coerceAtLeast(0)), reveal = false)
    }

    private fun selectionTime(): Double? = when (val s = selection) {
        is Selection.Interval -> tier(s.ref.tier)?.let { (it.startOf(s.ref.index) + it.endOf(s.ref.index)) / 2 }
        is Selection.Bound -> tier(s.ref.tier)?.bounds?.get(s.ref.bound)
        else -> null
    }

    fun selectedInterval(): IntervalRef? = (selection as? Selection.Interval)?.ref

    /** Start and end of the selected interval, seconds. */
    fun selectedSpan(): Pair<Double, Double>? = (selection as? Selection.Interval)?.ref?.let { r -> tier(r.tier)?.let { it.startOf(r.index) to it.endOf(r.index) } }

    /** What is typed in the label field right now, and for which interval. */
    var editingDraft: Pair<IntervalRef, String>? = null

    /** Commits a label being typed, if any (before playing, switching files, running a command): no Enter needed. */
    fun finishEditing() {
        val e = editingText ?: return
        editingText = null
        val d = editingDraft
        if (d != null && d.first == e) setTypedText(e, d.second.trim())
    }

    /**
     * A name typed by hand. With [EditSettings.fixKeyLayout] a phoneme typed in the Russian layout (ЫЗ) becomes what
     * the same keys give in the English one (SP), and it is said; other tiers (words) may well be in Russian.
     */
    fun setTypedText(ref: IntervalRef, text: String) {
        val d = committed ?: return
        val before = tier(ref.tier)?.texts?.getOrNull(ref.index)
        val fixed = if (settings.edit.fixKeyLayout && text != before && ref.tier == d.phonemeTierIndex()) KeyLayout.toEnglish(text) else text
        setText(ref, fixed)
        if (fixed != text && !labelsLocked) app.message(layoutFixedT.format(text, fixed), accent = true)
    }

    // ---------- edits ----------

    private var dragBase: LabelDoc? = null

    fun beginDrag(ref: BoundRef) {
        dragBase = committed
        selectBound(ref, reveal = false)
    }

    fun dragTo(ref: BoundRef, time: Double, invertRipple: Boolean, invertLinked: Boolean) {
        val base = dragBase ?: return
        if (backToStart(base, ref, time)) return
        dragDoc = Edits.moveBound(base, ref, snapToZero(time).coerceIn(0.0, duration), duration, moveOptions(invertRipple, invertLinked))
    }

    fun endDrag(bound: BoundRef? = null) {
        endPreview()
        val d = dragDoc
        dragBase = null
        if (d != null) commit(d) else dragDoc = null
        // the phoneme the boundary belongs to becomes selected, so Space plays it right away
        if (bound != null && settings.edit.selectAfterDrag) boundOwnerInterval(bound)?.let { selectInterval(it, reveal = false) }
    }

    /** A boundary was pressed but not moved. */
    fun cancelDrag(bound: BoundRef? = null) {
        endPreview()
        dragBase = null
        dragDoc = null
        if (bound != null && settings.edit.selectAfterDrag) boundOwnerInterval(bound)?.let { selectInterval(it, reveal = false) }
    }

    fun moveSelectedBound(time: Double) {
        val ref = (selection as? Selection.Bound)?.ref ?: return
        val d = committed ?: return
        commit(Edits.moveBound(d, ref, time, duration, moveOptions()))
    }

    /**
     * A drag back to where the boundary started (UX spec B2): the labels as they were, without a zero-crossing snap,
     * so letting go there adds no undo step.
     */
    private fun backToStart(base: LabelDoc, ref: BoundRef, time: Double): Boolean {
        val from = (base.tiers.getOrNull(ref.tier) as? IntervalTier)?.bounds?.getOrNull(ref.bound) ?: return false
        if (kotlin.math.abs(time - from) > 1e-9) return false
        dragDoc = null
        return true
    }

    /** Tier the selected part works on, and the inner boundaries inside the part. */
    private fun rangeBounds(): Pair<Int, List<Int>>? {
        val (a, b) = range ?: return null
        val k = if (tier(activeTier) != null) activeTier else committed?.phonemeTierIndex() ?: return null
        val t = tier(k) ?: return null
        val inside = (1 until t.bounds.size - 1).filter { t.bounds[it] > a + 1e-6 && t.bounds[it] < b - 1e-6 }
        return if (inside.isEmpty()) null else k to inside
    }

    /** Removes every boundary inside the selected part: its phonemes become one (the first name stays). */
    fun deleteInRange(): Boolean {
        val d = committed ?: return false
        val (k, inside) = rangeBounds() ?: return false
        var doc = d
        for (b in inside.reversed()) doc = Edits.removeBound(doc, BoundRef(k, b))
        commit(doc)
        app.message(removedInRange.format(inside.size))
        fixSelection()
        return true
    }

    /** Moves every boundary inside the selected part together (and the part with them). */
    fun nudgeRange(seconds: Double): Boolean {
        val d = committed ?: return false
        val (k, inside) = rangeBounds() ?: return false
        val t = tier(k) ?: return false
        val lo = t.bounds[inside.first() - 1] + settings.edit.minIntervalMs / 1000.0
        val hi = t.bounds[inside.last() + 1] - settings.edit.minIntervalMs / 1000.0
        val dt = seconds.coerceIn(lo - t.bounds[inside.first()], hi - t.bounds[inside.last()])
        if (kotlin.math.abs(dt) < 1e-9) return true
        val nb = t.bounds.toMutableList()
        for (b in inside) nb[b] = nb[b] + dt
        commit(d.replace(k, t.copy(bounds = nb)))
        range = range?.let { (a, b) -> a + dt to b + dt }
        return true
    }

    /** Dragging every boundary inside the selected part together: the labels and the part as they were at the start. */
    private var groupDrag: Triple<LabelDoc, Int, List<Int>>? = null
    private var groupRange: Pair<Double, Double>? = null

    /** True when the selected part has boundaries in it and they can be dragged together. */
    fun beginGroupDrag(): Boolean {
        val d = committed ?: return false
        val (k, inside) = rangeBounds() ?: return false
        groupDrag = Triple(d, k, inside)
        groupRange = range
        return true
    }

    /** Moves the boundaries by [seconds] from where they were at [beginGroupDrag], not past their neighbours. */
    fun groupDragBy(seconds: Double) {
        val (d, k, inside) = groupDrag ?: return
        val t = d.tiers[k] as? IntervalTier ?: return
        val gap = settings.edit.minIntervalMs / 1000.0
        val lo = t.bounds[inside.first() - 1] + gap
        val hi = t.bounds[inside.last() + 1] - gap
        val dt = seconds.coerceIn(lo - t.bounds[inside.first()], hi - t.bounds[inside.last()])
        val nb = t.bounds.toMutableList()
        for (b in inside) nb[b] = nb[b] + dt
        dragDoc = d.replace(k, t.copy(bounds = nb))
        range = groupRange?.let { (a, b) -> a + dt to b + dt }
        // no docVersion here: the timeline follows dragDoc, the panels wait for the commit at the end
    }

    fun endGroupDrag() {
        val d = dragDoc
        groupDrag = null
        groupRange = null
        if (d != null) commit(d) else dragDoc = null
    }

    fun nudge(steps: Int) {
        if (selection == Selection.None && range != null && nudgeRange(steps * settings.edit.nudgeMs / 1000.0)) return
        val ref = (selection as? Selection.Bound)?.ref ?: return
        val t = tier(ref.tier) ?: return
        moveSelectedBound(t.bounds[ref.bound] + steps * settings.edit.nudgeMs / 1000.0)
    }

    /** Where edits at "the cursor" happen: the mouse position, else the playhead, else the middle of the view. */
    fun editTime(): Double = cursor ?: playhead ?: (viewStart + visibleDuration / 2)

    private fun noteTier(i: Int) = doc?.tiers?.getOrNull(i) as? mlabeler.core.model.NoteTier

    fun selectNote(tier: Int, index: Int) {
        selection = Selection.Note(tier, index)
        activeTier = tier
    }

    private var noteDragBase: LabelDoc? = null

    fun beginNoteDrag() { noteDragBase = committed }

    /** Drags the start or end border of note [i]. */
    fun noteDragTo(tier: Int, i: Int, start: Boolean, time: Double) {
        val base = noteDragBase ?: return
        val t = base.tiers[tier] as? mlabeler.core.model.NoteTier ?: return
        val nt = if (start) mlabeler.core.edit.NoteEdits.moveStart(t, i, time) else mlabeler.core.edit.NoteEdits.moveEnd(t, i, time)
        dragDoc = base.replace(tier, nt)
    }

    fun endNoteDrag() {
        val d = dragDoc
        noteDragBase = null
        if (d != null) commit(d) else dragDoc = null
    }

    fun changeNote(transform: (mlabeler.core.model.NoteTier, Int) -> mlabeler.core.model.NoteTier) {
        val s = selection as? Selection.Note ?: return
        val t = noteTier(s.tier) ?: return
        if (s.index >= t.notes.size) return
        updateDoc { it.replace(s.tier, transform(t, s.index)) }
    }

    fun nudgePitch(semitones: Double) = changeNote { t, i ->
        mlabeler.core.edit.NoteEdits.setPitch(t, i, t.notes[i].pitch?.let { it + semitones } ?: 60.0)
    }

    /** Pitch of the selected note, or of every note when [all], from the analysed f0. */
    fun notePitchFromAudio(all: Boolean, round: Boolean = true) {
        val f0 = pitchCurve ?: return app.message(S.pitchNotReady())
        val s = selection as? Selection.Note
        val k = s?.tier ?: doc?.tiers?.indexOfFirst { it is mlabeler.core.model.NoteTier } ?: -1
        val t = noteTier(k) ?: return
        updateDoc { it.replace(k, mlabeler.core.edit.NoteEdits.pitchFromCurve(t, f0, round, if (all) null else setOfNotNull(s?.index))) }
    }

    /** Note [i] gets its pitch from the analysed f0 again (rounded to a semitone). */
    fun restoreNotePitch(tier: Int, i: Int) {
        val f0 = pitchCurve ?: return app.message(S.pitchNotReady())
        val t = noteTier(tier) ?: return
        updateDoc { it.replace(tier, mlabeler.core.edit.NoteEdits.pitchFromCurve(t, f0, true, setOf(i))) }
        selectNote(tier, i)
    }

    /**
     * Cuts note [i] at [time]; the right part is sung on the same syllable (a slur). Both parts get the pitch sung in
     * them, when the pitch is known.
     */
    fun splitNoteAt(tier: Int, time: Double) {
        val t = noteTier(tier) ?: return
        val (nt, k) = mlabeler.core.edit.NoteEdits.split(t, time) ?: return
        val right = nt.notes.getOrNull(k)
        val withSlur = if (right != null && k > 0) mlabeler.core.edit.NoteEdits.setSlur(nt, k, true) else nt
        val f0 = pitchCurve
        val sung = if (f0 != null && k > 0 && nt.notes[k - 1].pitch != null) mlabeler.core.edit.NoteEdits.pitchFromCurve(withSlur, f0, true, setOf(k - 1, k)) else withSlur
        updateDoc { it.replace(tier, sung) }
        selectNote(tier, k)
    }

    /** Joins note [i] with the next one. */
    fun mergeNotes(tier: Int, i: Int) {
        val t = noteTier(tier) ?: return
        if (i !in 0 until t.notes.size - 1) return
        updateDoc { it.replace(tier, mlabeler.core.edit.NoteEdits.mergeNext(t, i)) }
        selectNote(tier, i)
    }

    /**
     * The major key that fits the notes of this file best (by sung time per pitch class): 0 = C … 11 = B, or null
     * without notes. Its minor relative has the same notes.
     */
    fun detectedKey(): Int? {
        val t = doc?.tiers?.filterIsInstance<mlabeler.core.model.NoteTier>()?.firstOrNull() ?: return null
        val weight = DoubleArray(12)
        for (n in t.notes) n.pitch?.let { p -> weight[((kotlin.math.round(p).toInt() % 12) + 12) % 12] += n.end - n.start }
        if (weight.sum() <= 0) return null
        val major = intArrayOf(0, 2, 4, 5, 7, 9, 11)
        return (0 until 12).maxByOrNull { k -> major.sumOf { weight[(k + it) % 12] } }
    }

    /** [midi] moved to the nearest note of [key] (major; same notes as its minor relative). */
    fun snapToKey(midi: Double, key: Int): Double {
        val major = setOf(0, 2, 4, 5, 7, 9, 11)
        val base = kotlin.math.round(midi).toInt()
        val cands = (base - 2..base + 2).filter { ((it - key) % 12 + 12) % 12 in major }
        return (cands.minByOrNull { kotlin.math.abs(it - midi) } ?: base).toDouble()
    }

    /**
     * Renames labels of the tier named [tierName] in every file of the folder. The open file and files edited in this
     * session change in their undo history (saved as usual); the others are read, changed and written at once (the
     * previous file goes to .mlabeler/backup). Returns files and labels changed.
     */
    fun renameEverywhere(tierName: String, rename: (String) -> String): Pair<Int, Int> {
        var files = 0
        var labels = 0
        for (it in items) {
            val h = histories[it.id]
            val doc = if (it.id == item?.id) committed else h?.current ?: runCatching { workspace.readLabels(it, 0.0) }.getOrNull()
            if (doc == null || it.labelPath == null && h == null && it.id != item?.id) continue
            val k = doc.tierIndex(tierName).takeIf { k -> doc.tiers.getOrNull(k) is IntervalTier } ?: continue
            val t = doc.tiers[k] as IntervalTier
            val n = t.texts.count { x -> rename(x) != x }
            if (n == 0) continue
            val nd = Edits.setTexts(doc, (0 until t.size).map { i -> IntervalRef(k, i) }, rename)
            when {
                it.id == item?.id -> commit(nd)
                // a file edited earlier in this session: the change goes into its history and is written right away
                h != null -> { h.push(nd); runCatching { workspace.writeLabels(it, nd, t.end); h.markSaved() } }
                else -> runCatching { workspace.writeLabels(it, nd, t.end) }.onFailure { e -> app.message(e.message ?: e.toString(), error = true); return files to labels }
            }
            files++
            labels += n
        }
        labelIndex = null
        docVersion++
        return files to labels
    }

    /** What [renameEverywhere] would change: file, old → new (read only). */
    fun previewEverywhere(tierName: String, rename: (String) -> String): List<Triple<String, String, String>> = items.flatMap { it ->
        val doc = if (it.id == item?.id) committed else histories[it.id]?.current ?: runCatching { workspace.readLabels(it, 0.0) }.getOrNull()
        val t = doc?.let { d -> d.tiers.getOrNull(d.tierIndex(tierName)) as? IntervalTier } ?: return@flatMap emptyList()
        t.texts.mapNotNull { x -> rename(x).takeIf { y -> y != x }?.let { y -> Triple(it.name, x, y) } }
    }

    /** Writes the notes tier to <name>.mid next to the recording. */
    fun exportMidi() {
        val it = item ?: return
        val t = doc?.tiers?.filterIsInstance<mlabeler.core.model.NoteTier>()?.firstOrNull() ?: return app.message(S.noNotes(), error = true)
        val path = Paths.withExt(it.audioPath, "mid")
        runCatching { workspace.fs.write(path, mlabeler.core.format.Midi.write(t)) }
            .onSuccess { app.message(S.saved.format(Paths.name(path))) }
            .onFailure { e -> app.message(S.cannotSave.format(e.message ?: ""), error = true) }
    }

    /** Reads <name>.mid (or .midi) next to the recording into the notes tier. */
    fun importMidi() {
        val it = item ?: return
        val path = listOf("mid", "midi", "MID").map { e -> Paths.withExt(it.audioPath, e) }.firstOrNull { p -> workspace.fs.exists(p) }
            ?: return app.message(S.noMidi.format(Paths.stem(it.audioPath) + ".mid"), error = true)
        val notes = runCatching { mlabeler.core.format.Midi.read(workspace.fs.read(path), duration) }.getOrElse { e -> return app.message(e.message ?: "", error = true) }
        updateDoc { d ->
            val k = d.tiers.indexOfFirst { t -> t is mlabeler.core.model.NoteTier }
            if (k >= 0) d.replace(k, notes) else d.copy(tiers = d.tiers + notes)
        }
    }

    /** With [EditSettings.snapToZero]: the nearest place within 3 ms where the waveform crosses zero. */
    fun snapToZero(time: Double): Double {
        if (!settings.edit.snapToZero) return time
        val a = audio ?: return time
        val x = a.samples
        val c = (time * a.sampleRate).toInt()
        val reach = (a.sampleRate * 0.003).toInt()
        for (d in 0..reach) for (i in intArrayOf(c - d, c + d)) {
            if (i <= 0 || i >= x.size) continue
            if ((x[i - 1] <= 0f && x[i] >= 0f) || (x[i - 1] >= 0f && x[i] <= 0f)) return i.toDouble() / a.sampleRate
        }
        return time
    }

    fun splitAt(time: Double = editTime(), tierIndex: Int? = null, askName: Boolean = !Platform.isMobile, playLeft: Boolean = false) {
        val d = committed ?: return
        if (tierIndex != null && tier(tierIndex) != null) activeTier = tierIndex
        noteTier(activeTier)?.let { t ->
            val r = mlabeler.core.edit.NoteEdits.split(t, time) ?: return
            commit(d.replace(activeTier, r.first))
            selectNote(activeTier, r.second)
            return
        }
        val k = if (tier(activeTier) != null) activeTier else d.phonemeTierIndex()
        // the new phoneme is the one the new boundary belongs to: before it ("end", default) or after it
        val newLeft = settings.edit.boundaryOwner == "end"
        val queued = phonemeQueue.firstOrNull()
        val r = Edits.split(d, k, snapToZero(time), queued ?: "", settings.edit.minIntervalMs / 1000.0, newOnLeft = newLeft) ?: return
        commit(r.first)
        val fresh = IntervalRef(k, if (newLeft) r.second.bound - 1 else r.second.bound)
        selectInterval(fresh, reveal = false)
        if (playLeft) tier(k)?.let { t -> val i = r.second.bound - 1; if (i >= 0) play(t.startOf(i), t.endOf(i), loop = false) }
        // with a keyboard, name the new part right away
        // phonemes typed in advance name the new parts one by one
        if (queued != null) { phonemeQueue = phonemeQueue.drop(1); return }
        if (askName) editingText = fresh
    }

    /** Phonemes typed in advance: each new boundary names its part with the next one. */
    var phonemeQueue by mutableStateOf<List<String>>(emptyList())

    fun setQueueText(text: String) {
        phonemeQueue = text.split(Regex("[\\s,]+")).filter { it.isNotEmpty() }
    }

    /** The queued phonemes spread evenly over the selected part (or the selected interval), replacing what was there. */
    fun fillWithQueue() {
        val d = committed ?: return
        val names = phonemeQueue.ifEmpty { return app.message(queueEmpty()) }
        val k = (selection as? Selection.Interval)?.ref?.tier?.takeIf { tier(it) != null }
            ?: activeTier.takeIf { tier(it) != null } ?: d.phonemeTierIndex()
        val t = tier(k) ?: return
        val (from, to) = range ?: selectedInterval()?.takeIf { it.tier == k }?.let { t.startOf(it.index) to t.endOf(it.index) }
            ?: return app.message(queueNoPlace())
        val step = (to - from) / names.size
        val part = IntervalTier(t.name, List(names.size + 1) { from + it * step }, names)
        commit(d.replace(k, mlabeler.core.edit.RangeEdits.replace(t, from, to, part)))
        phonemeQueue = emptyList()
        fixSelection()
    }

    private fun dictionary() = Dictionaries.byName(workspace.state.dictionary)

    /** Groups the phonemes into notes (the words tier), using the folder's dictionary. */
    fun groupPhonemes() {
        updateDoc { mlabeler.core.ds.Grouping.withGroups(it, dictionary()) }
        app.message(grouped())
    }

    /** One note per group, its pitch from the recording; replaces the notes tier. */
    fun notesFromGroups() {
        val a = audio ?: return
        val ready = pitchCurve
        scope.launch {
            val f0 = ready ?: withContext(Dispatchers.Default) { mlabeler.core.ds.Dataset.f0(a) }
            val d = committed ?: return@launch
            val withGroups = if (d.wordTierIndex() >= 0) d else mlabeler.core.ds.Grouping.withGroups(d, dictionary())
            val noNotes = withGroups.copy(tiers = withGroups.tiers.filter { it !is mlabeler.core.model.NoteTier })
            val notes = mlabeler.core.ds.Dataset.notesFor(noNotes, f0, 0.0, mlabeler.core.ds.DatasetOptions(dict = dictionary())).tiers.last()
            val k = withGroups.tiers.indexOfFirst { it is mlabeler.core.model.NoteTier }
            commit(if (k >= 0) withGroups.replace(k, notes) else withGroups.copy(tiers = withGroups.tiers + notes))
            fixSelection()
        }
    }

    fun mergeSelected() {
        val d = committed ?: return
        when (val s = selection) {
            is Selection.Note -> { noteTier(s.tier)?.let { commit(d.replace(s.tier, mlabeler.core.edit.NoteEdits.mergeNext(it, s.index))) }; return }
            is Selection.Interval -> commit(Edits.mergeWithNext(d, s.ref))
            is Selection.Bound -> {
                commit(Edits.removeBound(d, s.ref))
                selectInterval(IntervalRef(s.ref.tier, (s.ref.bound - 1).coerceAtLeast(0)), reveal = false)
            }
            Selection.None -> return
        }
        fixSelection()
    }

    fun deleteSelected() {
        val d = committed ?: return
        when (val s = selection) {
            is Selection.Bound -> {
                // the phoneme the boundary belongs to goes away (see EditSettings.boundaryOwner)
                commit(Edits.removeBound(d, s.ref, keepRight = settings.edit.boundaryOwner == "end"))
                selectInterval(IntervalRef(s.ref.tier, (s.ref.bound - 1).coerceAtLeast(0)), reveal = false)
            }
            // the selected phoneme goes away: joined to the one before it (or after it, for the first)
            is Selection.Interval -> if (s.ref.index > 0) {
                commit(Edits.removeBound(d, BoundRef(s.ref.tier, s.ref.index)))
                selectInterval(IntervalRef(s.ref.tier, s.ref.index - 1), reveal = false)
            } else if ((tier(s.ref.tier)?.size ?: 0) > 1) {
                commit(Edits.removeBound(d, BoundRef(s.ref.tier, 1), keepRight = true))
                selectInterval(IntervalRef(s.ref.tier, 0), reveal = false)
            }
            // a note is removed by joining it to the previous one
            is Selection.Note -> noteTier(s.tier)?.let { t ->
                if (s.index > 0) { commit(d.replace(s.tier, mlabeler.core.edit.NoteEdits.mergeNext(t, s.index - 1))); selectNote(s.tier, s.index - 1) }
            }
            Selection.None -> if (range != null) deleteInRange()
        }
        fixSelection()
    }

    /** Sets the left (or right) boundary of the interval at [time] in the active tier to [time]. */
    fun setBoundAtCursor(left: Boolean, time: Double = editTime()) {
        val d = committed ?: return
        val k = if (tier(activeTier) != null) activeTier else d.phonemeTierIndex()
        val t = tier(k) ?: return
        val sel = selectedInterval()?.takeIf { it.tier == k }?.index
        val i = sel ?: t.indexAt(time).takeIf { it >= 0 } ?: return
        val b = if (left) i else i + 1
        commit(Edits.moveBound(d, BoundRef(k, b), time, duration, moveOptions()))
    }

    fun setText(ref: IntervalRef, text: String) {
        val d = committed ?: return
        commit(Edits.setText(d, ref, text))
    }

    fun updateDoc(transform: (LabelDoc) -> LabelDoc) {
        val d = committed ?: return
        commit(transform(d))
        fixSelection()
    }

    /** [updateDoc] for changes made for the user (autolabel, a plugin, refinement): what changed glows a moment. */
    fun updateDocShowingChanges(transform: (LabelDoc) -> LabelDoc) {
        val before = committed
        updateDoc(transform)
        showChanges(before, committed)
    }

    /** Spans of each interval tier (by index) that changed a moment ago; they glow while [changeGlow] fades. */
    var changedSpans by mutableStateOf<Map<Int, List<Pair<Double, Double>>>>(emptyMap())
        private set
    /** 1 when something has just changed, down to 0 over a second or so. */
    var changeGlow by mutableStateOf(0f)
        private set
    private var glowJob: Job? = null

    /** Lets the intervals that differ between [before] and [after] glow for a moment (Settings → Interface → Animations). */
    fun showChanges(before: LabelDoc?, after: LabelDoc?) {
        if (!settings.flashChanges || settings.animations == "off" || before == null || after == null || before === after) return
        val spans = changedSpansOf(before, after)
        if (spans.isEmpty()) return
        glowJob?.cancel()
        changedSpans = spans
        val ms = if (settings.animations == "reduced") 700 else 1400
        glowJob = scope.launch {
            val t0 = now()
            try {
                while (true) {
                    var f = 0.0
                    onFrame {
                        f = ((now() - t0).toDouble() / ms).coerceIn(0.0, 1.0)
                        // stays bright a little, then fades out
                        changeGlow = (1.0 - ((f - 0.25) / 0.75).coerceIn(0.0, 1.0)).let { it * it }.toFloat()
                    }
                    if (f >= 1.0) break
                }
            } finally {
                changeGlow = 0f
                changedSpans = emptyMap()
            }
        }
    }

    /** The boundary under the mouse pointer when it is to be highlighted (Settings → Interface → Animations). */
    var hoverBound by mutableStateOf<mlabeler.core.edit.BoundRef?>(null)

    // ---------- view ----------

    fun clampView() {
        // never wider than the whole recording: a short file after a long one (or a stored view) shows all of itself
        val d = duration
        if (d > 0 && viewWidthPx > 1f && pixelsPerSecond < viewWidthPx / d) { pixelsPerSecond = viewWidthPx / d; viewStart = 0.0 }
        val vis = visibleDuration
        val maxStart = max(0.0, duration - vis * 0.9)
        viewStart = viewStart.coerceIn(min(0.0, -vis * 0.05), maxStart)
    }

    fun fitAll() {
        val d = duration
        if (d <= 0 || viewWidthPx <= 1f) {
            needsFit = true
            fitLimit = Double.MAX_VALUE
            return
        }
        pixelsPerSecond = viewWidthPx / d
        viewStart = 0.0
    }

    /** First look at a file: all of it when short, otherwise its beginning ([FIRST_VIEW_SECONDS]); zooming out shows the rest. */
    private fun fitStart() {
        val d = duration
        if (d <= 0 || viewWidthPx <= 1f) {
            needsFit = true
            fitLimit = FIRST_VIEW_SECONDS
            return
        }
        pixelsPerSecond = viewWidthPx / min(d, FIRST_VIEW_SECONDS)
        viewStart = 0.0
    }
    private var fitLimit = Double.MAX_VALUE

    companion object {
        internal fun detectMode(workspace: Workspace): Mode = when (workspace.state.kind) {
            "oto" -> Mode.Oto
            "labels" -> Mode.Labels
            else -> if (workspace.items.none { it.labelPath != null } && workspace.items.any {
                workspace.fs.exists(Paths.join(Paths.parent(it.audioPath), "oto.ini"))
            }) Mode.Oto else Mode.Labels
        }

        /** For each interval tier of [after]: the spans of intervals that are not in the same tier of [before]. */
        fun changedSpansOf(before: LabelDoc, after: LabelDoc): Map<Int, List<Pair<Double, Double>>> {
            val out = mutableMapOf<Int, List<Pair<Double, Double>>>()
            for ((k, t) in after.tiers.withIndex()) {
                if (t !is IntervalTier) continue
                val old = (before.tiers.firstOrNull { it is IntervalTier && it.name == t.name } ?: before.tiers.getOrNull(k)) as? IntervalTier
                fun key(a: Double, b: Double, s: String) = Triple(kotlin.math.round(a * 10000), kotlin.math.round(b * 10000), s)
                val known = old?.let { o -> (0 until o.size).map { i -> key(o.startOf(i), o.endOf(i), o.texts[i]) }.toHashSet() } ?: hashSetOf()
                val spans = mutableListOf<Pair<Double, Double>>()
                for (i in 0 until t.size) {
                    if (key(t.startOf(i), t.endOf(i), t.texts[i]) in known) continue
                    val a = t.startOf(i)
                    val b = t.endOf(i)
                    // neighbours that both changed glow as one span
                    if (spans.isNotEmpty() && kotlin.math.abs(spans.last().second - a) < 1e-6) spans[spans.lastIndex] = spans.last().first to b
                    else spans += a to b
                }
                if (spans.isNotEmpty()) out[k] = spans
            }
            return out
        }

        /** How much of a long recording the first look shows, seconds. */
        const val FIRST_VIEW_SECONDS = 15.0
    }

    fun zoom(factor: Double, anchorTime: Double = viewStart + visibleDuration / 2) {
        val minPps = if (duration > 0) viewWidthPx / duration else 1.0
        val maxPps = 20000.0
        val newPps = (pixelsPerSecond * factor).coerceIn(minPps, maxPps.coerceAtLeast(minPps))
        val anchorX = (anchorTime - viewStart) * pixelsPerSecond
        viewGlide?.cancel()
        pixelsPerSecond = newPps
        viewStart = anchorTime - anchorX / newPps
        clampView()
    }

    fun scrollBy(px: Double) {
        viewGlide?.cancel()
        viewStart += px / pixelsPerSecond
        clampView()
    }

    /** Makes [from]..[to] visible, zooming out if needed. */
    fun reveal(from: Double, to: Double) {
        val vis = visibleDuration
        if (to - from > vis * 0.9) {
            zoomTo(from, to)
            return
        }
        val margin = vis * 0.1
        val start = viewGlideTarget?.first ?: viewStart
        val target = when {
            from < start + margin -> from - margin
            to > start + vis - margin -> to - vis + margin
            else -> return
        }
        glideTo(target, pixelsPerSecond)
    }

    fun zoomTo(from: Double, to: Double) {
        val len = max(to - from, 0.02)
        glideTo(from - len * 0.1, (viewWidthPx / (len * 1.2)).coerceIn(1.0, 20000.0.coerceAtLeast(viewWidthPx / duration)))
    }

    private var viewGlide: Job? = null
    /** Where the view is gliding to (start, pixels per second), while it is. */
    private var viewGlideTarget: Pair<Double, Double>? = null

    /**
     * Puts the view at [start] with [pps] (kept within the recording): it glides there when the interface may
     * move and smooth jumps are on (Settings → Interface → Animations), otherwise it is there at once. Scrolling
     * or zooming by hand stops a glide.
     */
    private fun glideTo(start: Double, pps: Double) {
        viewGlide?.cancel()
        viewGlideTarget = null
        val s0 = viewStart
        val p0 = pixelsPerSecond
        // the target as the view would have it
        viewStart = start; pixelsPerSecond = pps
        clampView()
        val s1 = viewStart
        val p1 = pixelsPerSecond
        val ms = if (!settings.smoothView) 0 else when (settings.animations) { "off" -> 0; "reduced" -> 90; else -> 180 }
        if (ms == 0 || viewWidthPx <= 1f || (kotlin.math.abs(s1 - s0) * p1 < 1.0 && kotlin.math.abs(p1 - p0) < 1e-6)) return
        viewStart = s0; pixelsPerSecond = p0
        viewGlideTarget = s1 to p1
        viewGlide = scope.launch {
            val t0 = now()
            try {
                while (true) {
                    var f = 0.0
                    onFrame {
                        f = ((now() - t0).toDouble() / ms).coerceIn(0.0, 1.0)
                        val e = 1 - (1 - f) * (1 - f) * (1 - f)
                        // the zoom changes evenly on a log scale; the middle of the view travels in a straight line
                        val pps = kotlin.math.exp(kotlin.math.ln(p0) + (kotlin.math.ln(p1) - kotlin.math.ln(p0)) * e)
                        val mid0 = s0 + viewWidthPx / p0 / 2
                        val mid1 = s1 + viewWidthPx / p1 / 2
                        pixelsPerSecond = pps
                        viewStart = mid0 + (mid1 - mid0) * e - viewWidthPx / pps / 2
                    }
                    if (f >= 1.0) break
                }
                viewStart = s1; pixelsPerSecond = p1
            } finally {
                viewGlideTarget = null
            }
        }
    }

    fun zoomSelection() {
        val r = range
        if (r != null) return zoomTo(r.first, r.second)
        val s = selectedInterval() ?: return
        val t = tier(s.tier) ?: return
        zoomTo(t.startOf(s.index), t.endOf(s.index))
    }

    // ---------- playback ----------

    /** Plays the selection range, else the selected interval, else from the cursor to the end of the view. */
    fun playOtoEntry() {
        val e = oto.current() ?: return
        val a = oto.absolute(e)
        play(a.left / 1000, a.right / 1000)
    }

    /** The interval a selected boundary belongs to (see EditSettings.boundaryOwner). */
    fun boundOwnerInterval(b: BoundRef): IntervalRef? {
        val t = tier(b.tier) ?: return null
        val i = if (settings.edit.boundaryOwner == "end") b.bound - 1 else b.bound
        return if (i in 0 until t.size) IntervalRef(b.tier, i) else null
    }

    fun togglePlay() {
        if (playing) {
            val lp = lastPlay
            if (settings.edit.spaceRestarts && lp != null) return play(lp.first, lp.second, lp.third)
            return stop()
        }
        if (mode == Mode.Oto && range == null && oto.current() != null) return playOtoEntry()
        val r = range
        val s = selectedInterval() ?: (selection as? Selection.Bound)?.let { boundOwnerInterval(it.ref) }
        val t = s?.let { tier(it.tier) }
        when {
            r != null -> play(r.first, r.second)
            s != null && t != null -> play(t.startOf(s.index), t.endOf(s.index))
            else -> play(cursor ?: viewStart, viewStart + visibleDuration)
        }
    }

    /**
     * Plays between the nearest boundaries around [time]: of every label lane (so a word boundary counts as well as
     * a phoneme one), or in oto mode between the nearest markers of the entry; outside them, the whole entry.
     */
    fun playSpanAt(time: Double) {
        if (mode == Mode.Oto) {
            val e = oto.current() ?: return
            val a = oto.absolute(e)
            val marks = listOf(a.left, a.overlap, a.preutterance, a.consonant, a.right).map { it / 1000 }
            val lo = marks.filter { it <= time }.maxOrNull()
            val hi = marks.filter { it > time }.minOrNull()
            return if (lo == null || hi == null) playOtoEntry() else play(lo, hi, loop = false)
        }
        val tiers = doc?.tiers?.filterIsInstance<IntervalTier>().orEmpty()
        var lo = 0.0
        var hi = duration
        for (t in tiers) for (b in t.bounds) {
            if (b <= time && b > lo) lo = b
            if (b > time && b < hi) hi = b
        }
        if (hi > lo) play(lo, hi, loop = false)
    }

    fun playFromCursor() {
        if (playing) stop()
        play(cursor ?: playhead ?: viewStart, duration)
    }

    /** What is playing now, so a change of speed or loop can take effect at once. */
    private var lastPlay: Triple<Double, Double, Boolean>? = null
    private var lastPlayFollowsSettings = false

    /** Speed or loop changed: restart what is playing with the new values (from where it is now). */
    fun playbackSettingsChanged() {
        val lp = lastPlay ?: return
        if (!playing || !lastPlayFollowsSettings) return
        val loop = settings.edit.loop
        val from = if (loop) lp.first else (playhead ?: lp.first)
        play(from, lp.second, loop, keepRange = lp.first)
    }

    /** Tests: told every part asked to play (seconds). */
    internal var onPlay: ((Double, Double) -> Unit)? = null

    fun play(
        from: Double, to: Double, loop: Boolean = settings.edit.loop, speed: Double = settings.edit.speed.toDouble(),
        keepRange: Double? = null,
    ) {
        val a = audio ?: return
        onPlay?.invoke(from, to)
        finishEditing()
        stop()
        previewing = false
        lastPlay = Triple(keepRange ?: from, to, loop)
        lastPlayFollowsSettings = speed == settings.edit.speed.toDouble()
        val sr = a.sampleRate
        val s = (max(0.0, from) * sr).toInt().coerceIn(0, a.samples.size)
        val e = (min(duration, to) * sr).toInt().coerceIn(s, a.samples.size)
        if (e - s < 16) return
        val slow = speed < 0.99 && e - s > 4096
        val vol = settings.edit.volume.coerceIn(0f, 1f)
        // a quieter or slowed copy of the part: positions map back to the recording
        val copy = slow || vol < 0.995f
        if (!copy) {
            try { player.play(a, s, e, loop) } catch (ex: Exception) {
                app.message(S.cannotPlay.format(ex.message ?: ex.toString()), error = true)
                return
            }
            playing = true
            playJob = scope.launch { followPlayback(s, e, sr, slow = false, copy = false, speed = speed) }
            return
        }
        // stretching (and even just copying) a long part takes a while: done off the UI thread, then played (UX spec A6)
        playJob = scope.launch {
            val part = withContext(Dispatchers.Default) {
                var p = if (slow) mlabeler.core.dsp.Stretch.wsola(a.samples.copyOfRange(s, e), sr, speed) else a.samples.copyOfRange(s, e)
                if (vol < 0.995f) { if (!slow) p = p.copyOf(); for (i in p.indices) p[i] *= vol }
                p
            }
            ensureActive()
            try { player.play(Audio(sr, part), 0, part.size, loop) } catch (ex: Exception) {
                app.message(S.cannotPlay.format(ex.message ?: ex.toString()), error = true)
                return@launch
            }
            playing = true
            followPlayback(s, e, sr, slow, copy = true, speed = speed)
        }
    }

    /** Moves the playhead with the sound, once per frame, until it ends. */
    private suspend fun followPlayback(s: Int, e: Int, sr: Int, slow: Boolean, copy: Boolean, speed: Double) {
        delay(30)
        // the sound card reports its position in buffer-sized steps: between steps the playhead runs on the clock,
        // so the picture moves evenly (needed when the view rides along with the playhead)
        var lastRaw = Double.NaN
        var lastAt = 0L
        val rate = if (slow) speed else 1.0
        val clock = kotlin.time.TimeSource.Monotonic.markNow()
        while (currentCoroutineContext().isActive && player.isPlaying) {
            onFrame {
                val p = runCatching { player.position() }.getOrDefault(-1)
                if (p >= 0) {
                    val raw = when {
                        slow -> (s + p * speed) / sr
                        copy -> (s + p).toDouble() / sr
                        else -> p.toDouble() / sr
                    }
                    val now = clock.elapsedNow().inWholeNanoseconds
                    if (raw != lastRaw) { lastRaw = raw; lastAt = now }
                    // the clock may run past the last report: the line never leaves the part being played
                    val t = (raw + (now - lastAt) / 1e9 * rate).coerceAtMost(raw + 0.25).coerceIn(s.toDouble() / sr, e.toDouble() / sr)
                    playhead = t
                    followPlayhead(t)
                }
            }
        }
        playing = false
        playhead = null
    }

    /**
     * The frame clock of the window showing this editor, set by the screen. Playback and glides move once per
     * frame on it instead of polling with a timer (UX spec A9/A10).
     */
    var frameClock: androidx.compose.runtime.MonotonicFrameClock? = null

    /**
     * Runs [body] in the next frame. Without a window (tests) or when no frame comes for a while (a minimised
     * window draws none), it runs after a short wait instead, so playback still ends and states settle.
     */
    private suspend fun onFrame(body: () -> Unit) {
        val clock = frameClock
        if (clock == null) { delay(16); body(); return }
        val ran = kotlinx.coroutines.withTimeoutOrNull(100) { clock.withFrameNanos { body() } }
        if (ran == null) body()
    }

    /** Keeps the playhead in view while playing (Settings → Editing → following the playback). */
    private fun followPlayhead(t: Double) {
        val mode = settings.edit.follow
        if (mode == "off") return
        val vis = visibleDuration
        if (vis <= 0 || vis >= duration) return
        if (mode == "keep") {
            viewStart = (t - vis * settings.edit.followAt.coerceIn(0f, 1f)).coerceIn(0.0, max(0.0, duration - vis))
        } else if (t > viewStart + vis * 0.98 || t < viewStart) {
            viewStart = (t - vis * 0.02).coerceIn(0.0, max(0.0, duration - vis))
        }
    }

    /** Cycles 1× → 0.75× → 0.5× → 0.25×. */
    fun cycleSpeed() {
        val next = when (settings.edit.speed) { 1f -> 0.75f; 0.75f -> 0.5f; 0.5f -> 0.25f; else -> 1f }
        app.update { it.copy(edit = it.edit.copy(speed = next)) }
    }

    private val previewMark = kotlin.time.TimeSource.Monotonic.markNow()
    /** Tests: the clock of the drag preview (ms), and what it plays (seconds) and when it stops. */
    internal var previewClock: () -> Long = { previewMark.elapsedNow().inWholeMilliseconds }
    internal var onPreview: ((Double, Double) -> Unit)? = null
    internal var onPreviewStop: (() -> Unit)? = null
    private var lastPreview = Long.MIN_VALUE / 2
    private var previewTime = Double.NaN
    /** A piece played by [previewAt] may still sound (nothing else was played since). */
    internal var previewing = false
        private set

    /**
     * While a boundary or marker is dragged (Settings: play while dragging): a short piece around [time] whenever
     * it has moved 2 ms or more, at most every 40 ms (UX spec B5). The line kept open by [AudioOut] replaces the
     * previous piece with a short fade, so pieces in a row neither click nor wait for a device; no playhead follows
     * them, so the drag still redraws only the timeline.
     */
    fun previewAt(time: Double) {
        if (!settings.edit.playOnDrag) return
        val a = audio ?: return
        if (!previewTime.isNaN() && kotlin.math.abs(time - previewTime) < PREVIEW_STEP) return
        val now = previewClock()
        if (now - lastPreview < PREVIEW_GAP_MS) return
        lastPreview = now
        previewTime = time
        if (playing) stop()
        val sr = a.sampleRate
        val s = ((time - PREVIEW_HALF) * sr).toInt().coerceIn(0, a.samples.size)
        val e = ((time + PREVIEW_HALF) * sr).toInt().coerceIn(s, a.samples.size)
        if (e - s < 16) return
        onPreview?.invoke(s.toDouble() / sr, e.toDouble() / sr)
        // a quieter copy of these few ms costs nothing on this thread (unlike a whole part, see [play])
        val vol = settings.edit.volume.coerceIn(0f, 1f)
        val ok = if (vol < 0.995f) runCatching { player.play(Audio(sr, FloatArray(e - s) { a.samples[s + it] * vol }), 0, e - s, false) }
            else runCatching { player.play(a, s, e, false) }
        if (ok.isSuccess) previewing = true
    }

    /** The drag is over: a piece still sounding stops, and the next drag is heard from its first move. */
    fun endPreview() {
        previewTime = Double.NaN
        lastPreview = Long.MIN_VALUE / 2
        if (!previewing) return
        previewing = false
        if (!playing) player.stop()
        onPreviewStop?.invoke()
    }

    fun stop() {
        playJob?.cancel()
        player.stop()
        playing = false
        playhead = null
    }
}

private val reviewNothing = L("Nothing to look at in this file", "В этом файле нечего проверять")

/** The drag preview: half its length (s), the least time between pieces (ms), the least move that is heard (s). */
private const val PREVIEW_HALF = 0.025
private const val PREVIEW_GAP_MS = 40L
private const val PREVIEW_STEP = 0.002
private val reviewEnd = L("That was the last of {0} places in this file; PgDn opens the next file", "Это было последнее из {0} мест в этом файле; PgDn — следующий файл")
private val reviewPos = L("Place {0} of {1}", "Место {0} из {1}")

private val renamedFileT = mlabeler.app.i18n.L("Renamed: {0} → {1}", "Переименовано: {0} → {1}")
private val trashedManyT = mlabeler.app.i18n.L("Files moved to the trash: {0} ({1})", "Перемещено в корзину файлов: {0} ({1})")
private val mergedT = mlabeler.app.i18n.L("Joined {0} recordings into {1}", "Склеено записей: {0}, в {1}")
private val mergeExistsT = mlabeler.app.i18n.L("{0} already exists", "{0} уже существует")
private val followedT = L("{0} was renamed or moved by another program: its unsaved labels went with it to {1}",
    "{0} переименован или перемещён другой программой: несохранённая разметка перешла к {1}")
private val recoveredT = L("{0} is no longer in the folder; its unsaved labels were saved to {1}",
    "{0} больше нет в папке; несохранённая разметка сохранена в {1}")
private val compareRemovedT = L("Comparison removed: {0}", "Сравнение убрано: {0}")
private val bringBackT = L("Bring back", "Вернуть")
private val tierRemovedT = L("Tier removed: {0}", "Слой удалён: {0}")
private val compareFileUnreadableT = L("Can't compare with {0}: {1}", "Не удалось сравнить с {0}: {1}")
private val badMergeNameT = mlabeler.app.i18n.L("the name is empty or has characters a file name can't have", "имя пустое или в нём есть недопустимые символы")
private val trashedT = mlabeler.app.i18n.L("{0} was moved to {1}", "{0} перемещён в {1}")
private val fileOpFailedT = mlabeler.app.i18n.L("The operation failed: {0}", "Не удалось выполнить: {0}")
