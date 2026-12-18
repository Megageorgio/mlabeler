package mlabeler.app.state

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import mlabeler.app.i18n.L
import mlabeler.core.audio.Audio
import mlabeler.core.audio.Wav
import mlabeler.core.audio.WavEdit
import mlabeler.core.dsp.Repair
import mlabeler.core.io.Paths

@Serializable
data class CleanSettings(
    /** 1..10: higher finds weaker clicks. */
    val clickSensitivity: Float = 5f,
    /** Longer events are sound, not clicks. */
    val clickMaxMs: Float = 3f,
    val noiseReductionDb: Float = 12f,
    val noiseSensitivityDb: Float = 6f,
    val noiseSmoothing: Int = 3,
    /** Peak level after normalising, dB below full scale. */
    val normalizeDb: Float = -1f,
    /** Level change of the gain tool, dB (negative = quieter). */
    val gainDb: Float = 3f,
    /** Trimming silence at the ends: what counts as silence (dB below the loudest part) and how much of it stays. */
    val trimThresholdDb: Float = -45f,
    val trimPadMs: Float = 200f,
    /** The spectrogram brush: radius (dp), softness of its edge 0..1, how much the painted sound is lowered (dB). */
    val brushSize: Float = 20f,
    val brushSoftness: Float = 0.6f,
    val brushReductionDb: Float = 40f,
    /** Length of the silence put in by "Insert silence", ms. */
    val silenceMs: Float = 500f,
)

/**
 * Cleaning the open WAV recording: clicks repaired by interpolation (only their samples change), a selected short
 * part repaired the same way, or noise lowered with a spectral gate. The file keeps its sample rate, bit depth,
 * channels and every other chunk; untouched samples stay byte-for-byte. The first version of the file is kept in
 * .mlabeler/backup.
 */
class Cleanup(private val ed: EditorState, private val app: AppState) {
    /** Clicks found by the last search, in samples, shown on the timeline. */
    var found by mutableStateOf<List<IntRange>>(emptyList())
        private set
    var busy by mutableStateOf(false)
        private set
    /** Noise profile per channel, from a part with noise only. */
    var noiseProfile by mutableStateOf<List<DoubleArray>?>(null)
        private set
    var profileFrom by mutableStateOf<Pair<Double, Double>?>(null)
        private set
    /** Changes of the recording are undone like label changes (Ctrl+Z). */
    val canUndo: Boolean get() = ed.canUndoAudio

    private fun readEdit(): WavEdit? {
        val it = ed.item ?: return null
        val bytes = ed.workspace.fs.read(it.audioPath)
        if (!Wav.isWav(bytes)) throw IllegalStateException(onlyWav())
        return WavEdit(bytes)
    }

    fun clearFound() { found = emptyList() }

    /** Finds clicks in [range] (seconds) or the whole file. */
    fun findClicks(range: Pair<Double, Double>?) = run("find") {
        val a = ed.audio ?: return@run
        val s = app.settings.clean
        val (from, to) = samples(range, a)
        found = withContext(Dispatchers.Default) { Repair.findClicks(a.samples, a.sampleRate, s.clickSensitivity, s.clickMaxMs, from, to) }
        app.message(if (found.isEmpty()) noClicks() else clicksFound.format(found.size))
    }

    /** Repairs the clicks found before. */
    fun repairFound() = run("repair") {
        val list = found
        if (list.isEmpty()) return@run
        val n = modify { w, ch, x -> var c = 0; for (r in list) c += patch(w, ch, x, r.first, r.last + 1); c }
        found = emptyList()
        app.message(repaired.format(list.size, n))
    }

    /** Repairs a short selected part by interpolation from both sides. */
    fun repairRange(range: Pair<Double, Double>) = run("repair") {
        val a = ed.audio ?: return@run
        val (from, to) = samples(range, a)
        if (to - from > a.sampleRate / 10) { app.message(tooLong(), error = true); return@run }
        val n = modify { w, ch, x -> patch(w, ch, x, from, to) }
        app.message(repairedPart.format(n))
    }

    /**
     * Replaces [range] with silence; 5 ms fades toward the sound that stays so no click is left. At the start or
     * the end of the file there is nothing to fade to: it is silent right to the first or the last sample.
     */
    fun silence(range: Pair<Double, Double>) = run("silence") {
        val n = modify { w, ch, _ -> silenceChannel(w, ch, range) }
        if (n > 0) app.message(silenced.format(formatSeconds(range.second - range.first)))
    }

    private fun formatSeconds(s: Double) = "${kotlin.math.round(s * 1000).toInt()} ms"

    /** Raises or lowers [range] (or the whole file) so its loudest sample is at [CleanSettings.normalizeDb]. */
    fun normalize(range: Pair<Double, Double>?) = run("normalize") {
        val target = 10.0.pow(app.settings.clean.normalizeDb / 20.0).toFloat()
        var gainShown = 0.0
        val n = modify { w, ch, x ->
            val (from, to) = frames(range, w)
            // one gain for all channels, so their balance stays
            var peak = 0f
            for (c in 0 until w.channels) for (i in from until to) peak = maxOf(peak, kotlin.math.abs(w.get(i, c)))
            if (peak <= 1e-6f) return@modify 0
            val g = target / peak
            gainShown = 20 * kotlin.math.log10(g.toDouble())
            var changed = 0
            for (i in from until to) if (w.set(i, ch, x[i] * g)) changed++
            changed
        }
        if (n > 0) app.message(normalized.format(((gainShown * 10).roundToInt() / 10.0).toString()))
    }

    /** Makes [range] (or the whole file) louder or quieter by [db]; what would go past full scale is clipped (said). */
    fun gain(range: Pair<Double, Double>?, db: Float) = run("gain") {
        if (db == 0f) return@run
        val g = 10.0.pow(db / 20.0).toFloat()
        var clipped = 0
        val n = modify { w, ch, x ->
            val (from, to) = frames(range, w)
            var changed = 0
            for (i in from until to) {
                val v = x[i] * g
                if (kotlin.math.abs(v) > 1f) clipped++
                if (w.set(i, ch, v.coerceIn(-1f, 1f))) changed++
            }
            changed
        }
        if (n > 0) app.message(gained.format(((db * 10).roundToInt() / 10.0).toString()) + if (clipped > 0) "\n" + clippedT.format(clipped) else "")
    }

    /** The drawn loudness change at sample [i]: dB per frame of [hop] s, smooth between frames (NaN = none). */
    private fun gainAt(edits: FloatArray, hop: Double, i: Int, rate: Int): Float {
        val pos = i.toDouble() / rate / hop
        val k = pos.toInt()
        // (the sound goes on a little past the last frame: it gets the change of that frame)
        fun at(j: Int) = edits.getOrNull(minOf(j, edits.size - 1))?.takeIf { !it.isNaN() } ?: 0f
        val f = (pos - k).toFloat()
        return at(k) * (1 - f) + at(k + 1) * f
    }

    /** Writes the loudness drawn in the loudness lane into the recording (undone with Ctrl+Z); the drawing goes. */
    fun applyDrawnLoudness() = run("dynamics") {
        val edits = ed.gainEdits ?: return@run
        val hop = ed.power?.hop ?: return@run
        var clipped = 0
        val n = modify { w, ch, x ->
            var changed = 0
            for (i in 0 until w.frames) {
                val db = gainAt(edits, hop, i, w.sampleRate)
                if (db == 0f) continue
                val v = x[i] * 10.0.pow(db / 20.0).toFloat()
                if (kotlin.math.abs(v) > 1f) clipped++
                if (w.set(i, ch, v.coerceIn(-1f, 1f))) changed++
            }
            changed
        }
        ed.gainApplied()
        if (n > 0) app.message(loudnessApplied() + if (clipped > 0) "\n" + clippedT.format(clipped) else "")
    }

    /** Puts [wav] in place of the recording (undone with Ctrl+Z; the first version is kept in .mlabeler/backup). */
    suspend fun replaceSound(wav: ByteArray) {
        val it = ed.item ?: return
        val before = withContext(Dispatchers.Default) { ed.workspace.fs.read(it.audioPath) }
        keepOriginal(it.audioPath, before)
        ed.applyAudioEdit(it.audioPath, before, wav, null)
    }

    /** Plays [range] (or what is on screen) with the drawn loudness, without changing the file. */
    fun previewDrawnLoudness(range: Pair<Double, Double>) = run("preview") {
        val a = ed.audio ?: return@run
        val edits = ed.gainEdits ?: return@run
        val hop = ed.power?.hop ?: return@run
        val (from, to) = samples(range, a)
        val out = withContext(Dispatchers.Default) {
            FloatArray(to - from) { k -> (a.samples[from + k] * 10.0.pow(gainAt(edits, hop, from + k, a.sampleRate) / 20.0).toFloat()).coerceIn(-1f, 1f) }
        }
        ed.playBuffer(Audio(a.sampleRate, out))
    }

    /** Fades [range] in (from silence) or out (to silence) along a smooth curve. */
    fun fade(range: Pair<Double, Double>, fadeIn: Boolean) = run("fade") {
        modify { w, ch, x ->
            val (from, to) = frames(range, w)
            val len = (to - from).coerceAtLeast(1)
            var changed = 0
            for (i in from until to) {
                val p = (i - from + 0.5) / len
                val g = kotlin.math.sin((if (fadeIn) p else 1 - p) * kotlin.math.PI / 2).let { it * it }.toFloat()
                if (w.set(i, ch, x[i] * g)) changed++
            }
            changed
        }
    }

    /**
     * Cuts silence off both ends of the file, keeping [CleanSettings.trimPadMs] of it; labels move with the sound.
     */
    fun trimSilence() = run("trim") {
        val it = ed.item ?: return@run
        if (ed.mode == Mode.Oto) { app.message(cutOto(), error = true); return@run }
        val w = withContext(Dispatchers.Default) { readEdit() } ?: return@run
        val s = app.settings.clean
        val (first, last) = withContext(Dispatchers.Default) {
            // loudness per 10 ms against the loudest part
            val hop = (w.sampleRate / 100).coerceAtLeast(1)
            val n = w.frames / hop
            val level = DoubleArray(n) { k ->
                var sum = 0.0
                for (i in k * hop until (k + 1) * hop) for (c in 0 until w.channels) { val v = w.get(i, c); sum += v * v }
                kotlin.math.sqrt(sum / (hop * w.channels))
            }
            val top = level.maxOrNull() ?: 0.0
            val limit = top * 10.0.pow(s.trimThresholdDb / 20.0)
            val a = level.indexOfFirst { it > limit }
            val b = level.indexOfLast { it > limit }
            if (a < 0) -1 to -1 else a * hop to minOf(w.frames, (b + 1) * hop)
        }
        if (first < 0) { app.message(trimNothing()); return@run }
        val pad = (s.trimPadMs / 1000 * w.sampleRate).toInt()
        val cutStart = (first - pad).coerceAtLeast(0)
        val cutEnd = (last + pad).coerceAtMost(w.frames)
        if (cutStart == 0 && cutEnd == w.frames) { app.message(trimNothing()); return@run }
        val before = w.bytes.copyOf()
        val sr = w.sampleRate.toDouble()
        val after = withContext(Dispatchers.Default) {
            val tail = if (cutEnd < w.frames) w.withoutFrames(cutEnd, w.frames, 0) else w.bytes.copyOf()
            if (cutStart > 0) WavEdit(tail).withoutFrames(0, cutStart, 0) else tail
        }
        val newDuration = (cutEnd - cutStart) / sr
        val labels = ed.doc?.let { d ->
            var x = d
            if (cutEnd < w.frames) x = mlabeler.core.edit.Edits.removeTime(x, cutEnd / sr, w.frames / sr)
            if (cutStart > 0) x = mlabeler.core.edit.Edits.removeTime(x, 0.0, cutStart / sr)
            mlabeler.core.edit.Edits.fitToDuration(x, newDuration)
        }
        keepOriginal(it.audioPath, before)
        ed.range = null
        ed.selection = Selection.None
        ed.applyAudioEdit(it.audioPath, before, after, labels)
        app.message(trimmed.format(formatSeconds(cutStart / sr), formatSeconds((w.frames - cutEnd) / sr)))
    }

    fun takeNoiseProfile(range: Pair<Double, Double>) = run("profile") {
        val w = withContext(Dispatchers.Default) { readEdit() } ?: return@run
        val from = (range.first * w.sampleRate).toInt().coerceIn(0, w.frames)
        val to = (range.second * w.sampleRate).toInt().coerceIn(from, w.frames)
        if (to - from < w.sampleRate / 20) { app.message(profileShort(), error = true); return@run }
        noiseProfile = withContext(Dispatchers.Default) { (0 until w.channels).map { Repair.noiseProfile(w.channel(it, from, to)) } }
        profileFrom = range
        app.message(profileTaken())
    }

    fun reduceNoise(range: Pair<Double, Double>?) = run("noise") {
        val prof = noiseProfile ?: return@run
        val s = app.settings.clean
        val n = modify { w, ch, _ ->
            val (from, to) = frames(range, w)
            val src = w.channel(ch, from, to)
            val out = Repair.reduceNoise(src, prof[ch.coerceAtMost(prof.size - 1)], s.noiseReductionDb, s.noiseSensitivityDb, s.noiseSmoothing)
            var c = 0
            for (i in out.indices) if (w.set(from + i, ch, out[i])) c++
            c
        }
        app.message(noiseDone.format(n))
    }

    /** Plays [range] as it would sound after noise reduction, without changing anything. */
    fun previewNoise(range: Pair<Double, Double>) = run("preview") {
        val prof = noiseProfile ?: return@run
        val a = ed.audio ?: return@run
        val s = app.settings.clean
        val (from, to) = samples(range, a)
        val out = withContext(Dispatchers.Default) {
            Repair.reduceNoise(a.samples.copyOfRange(from, to), prof[0], s.noiseReductionDb, s.noiseSensitivityDb, s.noiseSmoothing)
        }
        ed.playBuffer(Audio(a.sampleRate, out))
    }

    /**
     * Removes the sound painted with the brush: the painted frequencies are lowered by brushReductionDb at the
     * painted times, the soft edge of the brush less. Ctrl+Z undoes it.
     */
    fun erasePainted() = run("brush") {
        val mask = ed.spectralMask
        if (ed.maskItem != ed.item?.id) { ed.clearMask(); return@run }
        val span = mask.span() ?: return@run
        val snapshot = mlabeler.core.dsp.SpectralMask().also { m -> mask.dabs.forEach { m.add(it) } }
        val db = app.settings.clean.brushReductionDb
        val changed = modify { w, ch, x ->
            val pad = (0.1 * w.sampleRate).toInt()
            val from = ((span.first * w.sampleRate).toInt() - pad).coerceIn(0, w.frames)
            val to = ((span.second * w.sampleRate).toInt() + pad).coerceIn(from, w.frames)
            if (to - from < 2) 0 else {
                val y = Repair.attenuate(x.copyOfRange(from, to), w.sampleRate, from.toDouble() / w.sampleRate, snapshot, db)
                var c = 0
                for (i in y.indices) if (w.set(from + i, ch, y[i])) c++
                c
            }
        }
        ed.clearMask()
        app.message(if (changed > 0) brushDone() else brushNothing())
    }

    fun undo() = run("undo") {
        if (ed.undoAudio()) app.message(undone())
    }

    /**
     * Removes [range] from the recording: the file gets shorter, labels after it move back, labels inside go.
     * The join is crossfaded over 5 ms.
     */
    fun cut(range: Pair<Double, Double>) = run("cut") {
        val it = ed.item ?: return@run
        if (ed.mode == Mode.Oto) { app.message(cutOto(), error = true); return@run }
        val w = withContext(Dispatchers.Default) { readEdit() } ?: return@run
        val (from, to) = cutSpan(range, w)
        if (to - from < 1) return@run
        if (to - from >= w.frames) { app.message(cutAll(), error = true); return@run }
        val before = w.bytes.copyOf()
        val after = withContext(Dispatchers.Default) { w.withoutFrames(from, to, cutFade(w, from, to)) }
        val newDuration = (w.frames - (to - from)).toDouble() / w.sampleRate
        val labels = ed.doc?.let { d ->
            mlabeler.core.edit.Edits.fitToDuration(mlabeler.core.edit.Edits.removeTime(d, from.toDouble() / w.sampleRate, to.toDouble() / w.sampleRate), newDuration)
        }
        keepOriginal(it.audioPath, before)
        ed.range = null
        ed.selection = Selection.None
        ed.applyAudioEdit(it.audioPath, before, after, labels)
        app.message(cutDone.format(formatSeconds((to - from).toDouble() / w.sampleRate)))
    }

    /**
     * Puts [seconds] of silence into the recording at [at] (seconds): the file gets longer, labels after the place move
     * later, the label that contains it gets longer. Ctrl+Z undoes it; the first version of the file is kept.
     */
    fun insertSilence(at: Double, seconds: Double) = run("insert") {
        val it = ed.item ?: return@run
        if (ed.mode == Mode.Oto) { app.message(insertOto(), error = true); return@run }
        val w = withContext(Dispatchers.Default) { readEdit() } ?: return@run
        val count = (seconds * w.sampleRate).roundToInt()
        if (count < 1) return@run
        val frame = (at * w.sampleRate).roundToInt().coerceIn(0, w.frames)
        val before = w.bytes.copyOf()
        val after = withContext(Dispatchers.Default) { w.withInsertedSilence(frame, count) }
        val sr = w.sampleRate.toDouble()
        val labels = ed.doc?.let { d ->
            mlabeler.core.edit.Edits.fitToDuration(mlabeler.core.edit.Edits.insertTime(d, frame / sr, count / sr), (w.frames + count) / sr)
        }
        keepOriginal(it.audioPath, before)
        ed.applyAudioEdit(it.audioPath, before, after, labels)
        app.message(silenceInserted.format(formatSeconds(count / sr)))
    }

    private suspend fun keepOriginal(path: String, bytes: ByteArray) = withContext(Dispatchers.Default) {
        val b = backupPath(path)
        if (!ed.workspace.fs.exists(b)) {
            ed.workspace.fs.mkdirs(Paths.parent(b))
            ed.workspace.fs.write(b, bytes)
        }
    }

    /** Puts back the file as it was before the first cleaning. */
    fun restoreOriginal() = run("restore") {
        val it = ed.item ?: return@run
        val b = backupPath(it.audioPath)
        if (!ed.workspace.fs.exists(b)) { app.message(noOriginal(), error = true); return@run }
        val now = withContext(Dispatchers.Default) { ed.workspace.fs.read(it.audioPath) }
        val orig = withContext(Dispatchers.Default) { ed.workspace.fs.read(b) }
        ed.applyAudioEdit(it.audioPath, now, orig, null)
        app.message(restored())
    }

    fun hasOriginal(): Boolean = ed.item?.let { ed.workspace.fs.exists(backupPath(it.audioPath)) } == true

    private fun backupPath(audioPath: String) =
        Paths.join(Paths.join(ed.workspace.metaDir, "backup"), Paths.stem(audioPath) + ".original." + Paths.ext(audioPath))

    private fun samples(range: Pair<Double, Double>?, a: Audio): Pair<Int, Int> {
        if (range == null) return 0 to a.samples.size
        val from = (range.first * a.sampleRate).toInt().coerceIn(0, a.samples.size)
        return from to (range.second * a.sampleRate).toInt().coerceIn(from, a.samples.size)
    }

    private fun frames(range: Pair<Double, Double>?, w: WavEdit): Pair<Int, Int> {
        if (range == null) return 0 to w.frames
        val from = (range.first * w.sampleRate).toInt().coerceIn(0, w.frames)
        return from to (range.second * w.sampleRate).toInt().coerceIn(from, w.frames)
    }

    /** Interpolates [from, to) of channel [ch]; returns how many stored samples changed. */
    private fun patch(w: WavEdit, ch: Int, x: FloatArray, from: Int, to: Int): Int {
        val v = Repair.interpolate(x, from, to)
        var c = 0
        for (i in v.indices) if (w.set(from + i, ch, v[i])) c++
        return c
    }

    /** Reads the file, runs [f] per channel, writes the file if something changed (keeping the original once). */
    private suspend fun modify(f: (WavEdit, Int, FloatArray) -> Int): Int {
        val it = ed.item ?: return 0
        val w = withContext(Dispatchers.Default) { readEdit() } ?: return 0
        val before = w.bytes.copyOf()
        val changed = withContext(Dispatchers.Default) { (0 until w.channels).sumOf { ch -> f(w, ch, w.channel(ch)) } }
        if (changed == 0) return 0
        keepOriginal(it.audioPath, before)
        ed.applyAudioEdit(it.audioPath, before, w.bytes, null)
        return changed
    }

    private fun run(what: String, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        val start = ed.now()
        ed.workScope.launch {
            try {
                block()
                app.workFinished(start)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                app.message(e.message ?: e.toString(), error = true)
            } finally {
                busy = false
                // the button that was clicked is off while the tool works and loses the keyboard with that: without
                // this, Ctrl+Z right after a cut went nowhere. Dialogs and text fields keep the keyboard.
                if (!app.showCleanup && !app.showSegments && ed.editingText == null && !mlabeler.app.ui.TextFocus.active) ed.requestFocus()
            }
        }
    }

    companion object {
        /**
         * [range] (seconds) in frames of [w] for silencing: an end within 1 ms of the file's start or end is taken
         * to it, so no sliver of sound is left at the edge.
         */
        internal fun silenceSpan(range: Pair<Double, Double>, w: WavEdit): Pair<Int, Int> {
            val near = (w.sampleRate / 1000).coerceAtLeast(1)
            var from = (range.first * w.sampleRate).roundToInt().coerceIn(0, w.frames)
            var to = (range.second * w.sampleRate).roundToInt().coerceIn(from, w.frames)
            if (from <= near) from = 0
            if (to >= w.frames - near) to = w.frames
            return from to to
        }

        /** Silences [range] of channel [ch] (see [silence]); returns how many stored samples changed. */
        internal fun silenceChannel(w: WavEdit, ch: Int, range: Pair<Double, Double>): Int {
            val (from, to) = silenceSpan(range, w)
            val fade = minOf((w.sampleRate * 0.005).toInt(), (to - from) / 2).coerceAtLeast(1)
            var c = 0
            for (i in from until to) {
                // fades only where sound stays next to the part; the file's own start and end get none
                val edge = minOf(if (from == 0) Int.MAX_VALUE else i - from, if (to == w.frames) Int.MAX_VALUE else to - 1 - i)
                val v = if (edge < fade) w.get(i, ch) * (1f - (edge + 1).toFloat() / (fade + 1)) else 0f
                if (w.set(i, ch, v)) c++
            }
            return c
        }

        /**
         * [range] (seconds) in frames of [w] for cutting out: an end within 1 ms of the file's start or end is taken to
         * it, so a cut at the edge leaves nothing of the cut sound there.
         */
        internal fun cutSpan(range: Pair<Double, Double>, w: WavEdit): Pair<Int, Int> {
            val near = (w.sampleRate / 1000).coerceAtLeast(1)
            var from = (range.first * w.sampleRate).toInt().coerceIn(0, w.frames)
            var to = (range.second * w.sampleRate).toInt().coerceIn(from, w.frames)
            if (from <= near) from = 0
            if (to >= w.frames - near) to = w.frames
            return from to to
        }

        /** Crossfade of a cut, in frames: 5 ms inside the file, none at its start or end (there is nothing to join). */
        internal fun cutFade(w: WavEdit, from: Int, to: Int): Int =
            if (from == 0 || to == w.frames) 0 else (w.sampleRate * 0.005).toInt()

        val silenceInserted = L("Silence put into the recording: {0}. Ctrl+Z undoes this.", "Вставлено тишины: {0}. Отмена — Ctrl+Z.")
        val insertOto = L("Inserting silence would move every oto marker after it; it works with labels only", "Вставка тишины сдвинула бы все метки oto после неё; она работает только с разметкой")
        val brushDone = L("The painted sound is removed. Ctrl+Z undoes it.", "Закрашенный звук убран. Отмена — Ctrl+Z.")
        val brushNothing = L("Nothing changed: the painted part is silent already", "Ничего не изменилось: закрашенное и так тихое")
        val onlyWav = L("Only WAV recordings can be cleaned", "Очистка доступна только для WAV-записей")
        val noClicks = L("No clicks found", "Щелчков не найдено")
        val clicksFound = L("Clicks found: {0}. They are marked in red above the waveform.", "Найдено щелчков: {0}. Они отмечены красным над волной.")
        val repaired = L("Repaired {0} clicks ({1} samples changed, the rest is untouched)", "Исправлено щелчков: {0} (изменено сэмплов: {1}, остальное без изменений)")
        val repairedPart = L("Part repaired ({0} samples changed)", "Фрагмент исправлен (изменено сэмплов: {0})")
        val tooLong = L("Select a short part (up to 100 ms) to repair", "Для исправления выделите короткий фрагмент (до 100 мс)")
        val profileShort = L("Select at least 50 ms of noise only", "Выделите хотя бы 50 мс, где только шум")
        val profileTaken = L("Noise profile taken", "Профиль шума получен")
        val noiseDone = L("Noise lowered ({0} samples changed)", "Шум снижен (изменено сэмплов: {0})")
        val loudnessApplied = L("The drawn loudness is in the recording now. Ctrl+Z undoes this.", "Нарисованная громкость записана в звук. Отмена — Ctrl+Z.")
        val gained = L("Level changed by {0} dB. Ctrl+Z undoes this.", "Громкость изменена на {0} дБ. Отмена — Ctrl+Z.")
        val clippedT = L("{0} samples went past full scale and were clipped", "Сэмплов вышло за максимум и обрезано: {0}")
        val normalized = L("Level changed by {0} dB. Ctrl+Z undoes this.", "Громкость изменена на {0} дБ. Отмена — Ctrl+Z.")
        val trimNothing = L("No silence to trim at the ends", "По краям нет тишины для обрезки")
        val trimmed = L("Trimmed: {0} at the start, {1} at the end. Ctrl+Z undoes this.", "Обрезано: {0} в начале, {1} в конце. Отмена — Ctrl+Z.")
        val cutDone = L("Cut out of the recording: {0}. Ctrl+Z undoes this.", "Вырезано из записи: {0}. Отмена — Ctrl+Z.")
        val cutOto = L("Cutting would move every oto marker after the cut; it works with labels only", "Вырезание сдвинуло бы все метки oto после него; оно работает только с разметкой")
        val cutAll = L("The whole recording can't be cut out", "Нельзя вырезать всю запись")
        val silenced = L("Silenced in the recording: {0}. Ctrl+Z undoes this.", "Заглушено в записи: {0}. Отмена — Ctrl+Z.")
        val undone = L("The recording is back as it was before the last change", "Запись возвращена как до последнего изменения")
        val restored = L("The original recording is back", "Исходная запись возвращена")
        val noOriginal = L("This recording wasn't cleaned here", "Эта запись здесь не очищалась")
    }
}
