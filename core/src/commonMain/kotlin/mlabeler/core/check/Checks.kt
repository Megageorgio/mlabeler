package mlabeler.core.check

import kotlinx.serialization.Serializable
import mlabeler.core.edit.IntervalRef
import mlabeler.core.model.IntervalTier
import mlabeler.core.model.LabelDoc

enum class Severity { Warning, Error }

data class Problem(val kind: Kind, val ref: IntervalRef, val severity: Severity = Severity.Warning, val detail: String = "") {
    enum class Kind { Short, Empty, UnknownPhoneme, LowConfidence, NoPauseAtEdge, Long, LongPause, LongPhrase, Script, ZeroLength, SpaceInPhoneme, TwoPauses, BelowFrame, NotesLength }
}

@Serializable
data class CheckSettings(
    val minDurationMs: Double = 5.0,
    val pauses: Set<String> = setOf("SP", "AP", "pau", "sil", "Sil", "br", "cl", "R", "-"),
    /** Allowed phonemes; empty = not checked. */
    val phonemeSet: Set<String> = emptySet(),
    val confidenceBelow: Float = 0.5f,
    /** The phoneme tier must start and end with a pause (an error otherwise). */
    val pauseAtEdges: Boolean = false,
    /** Which pause it must be (DiffSinger: SP); empty = any of [pauses]. */
    val edgePause: String = "SP",
    /** A phoneme (not a pause) longer than this is a warning; 0 = not checked. */
    val maxDurationMs: Double = 0.0,
    /** A pause or an unnamed gap longer than this is an error; 0 = not checked. */
    val maxPauseSeconds: Double = 0.0,
    /** Singing without a pause (at least [phrasePauseMs] long) for longer than this is an error; 0 = not checked. */
    val maxPhraseSeconds: Double = 0.0,
    val phrasePauseMs: Double = 200.0,
    /**
     * Checks for DiffSinger datasets, only where there's no doubt: a phoneme shorter than one frame, a label with
     * a space inside (DiffSinger splits on spaces), two same pauses in a row, an interval of zero length.
     */
    val diffsinger: Boolean = true,
    /** One frame of DiffSinger, ms (hop 512 at 44.1 kHz). */
    val frameMs: Double = 11.6,
    /** Own checks: JavaScript files run on every change (see the settings page). */
    val scripts: Boolean = true,
    /**
     * Kinds of problems turned off ([Problem.Kind] names, "All such checks off" on a problem): not looked for and
     * not shown. Names, so a kind that is renamed or removed later is just ignored.
     */
    val disabled: Set<String> = emptySet(),
) {
    fun enabled(kind: Problem.Kind) = kind.name !in disabled

    /** The turned-off kinds this program knows, in the order of [Problem.Kind]. */
    fun disabledKinds(): List<Problem.Kind> = Problem.Kind.entries.filter { !enabled(it) }

    fun disable(kind: Problem.Kind) = copy(disabled = disabled + kind.name)

    /** Turns [kind] back on; null = every kind. */
    fun enable(kind: Problem.Kind?) = copy(disabled = if (kind == null) emptySet() else disabled - kind.name)
}

object Checks {
    private fun sec(v: Double) = "${kotlin.math.round(v * 10) / 10} s"

    /**
     * DiffSinger needs the notes of a sentence to last exactly as long as its phonemes (sum of note_dur = sum of
     * ph_dur). A sentence is a run of named phonemes (an unnamed gap separates .ds sentences); the notes in it must
     * start and end with it and leave no holes. Reported on the first phoneme of the sentence.
     */
    fun notesLength(doc: LabelDoc, t: IntervalTier, k: Int, tolerance: Double = 0.002): List<Problem> {
        val notes = doc.tiers.filterIsInstance<mlabeler.core.model.NoteTier>().firstOrNull()?.notes ?: return emptyList()
        if (notes.isEmpty()) return emptyList()
        val out = mutableListOf<Problem>()
        var i = 0
        while (i < t.size) {
            if (t.texts[i].isEmpty()) { i++; continue }
            var j = i
            while (j + 1 < t.size && t.texts[j + 1].isNotEmpty()) j++
            val a = t.startOf(i)
            val b = t.endOf(j)
            val inside = notes.filter { it.end > a + tolerance && it.start < b - tolerance }.sortedBy { it.start }
            val ok = inside.isNotEmpty() &&
                kotlin.math.abs(inside.first().start - a) <= tolerance && kotlin.math.abs(inside.last().end - b) <= tolerance &&
                inside.zipWithNext().all { (x, y) -> kotlin.math.abs(y.start - x.end) <= tolerance }
            if (!ok) {
                val noteLen = inside.sumOf { it.end - it.start }
                out += Problem(Problem.Kind.NotesLength, IntervalRef(k, i), Severity.Error,
                    "${kotlin.math.round((noteLen - (b - a)) * 1000).toInt()} ms")
            }
            i = j + 1
        }
        return out
    }

    /** Problems of [doc]; kinds turned off in [s] ([CheckSettings.disabled]) are not looked for. */
    fun run(doc: LabelDoc, s: CheckSettings = CheckSettings()): List<Problem> {
        val out = mutableListOf<Problem>()
        val ph = doc.phonemeTierIndex()
        val short = s.enabled(Problem.Kind.Short)
        val empty = s.enabled(Problem.Kind.Empty)
        val unknown = s.enabled(Problem.Kind.UnknownPhoneme)
        val unsure = s.enabled(Problem.Kind.LowConfidence)
        val long = s.enabled(Problem.Kind.Long)
        val longPause = s.enabled(Problem.Kind.LongPause)
        val zero = s.enabled(Problem.Kind.ZeroLength)
        val frame = s.enabled(Problem.Kind.BelowFrame)
        val space = s.enabled(Problem.Kind.SpaceInPhoneme)
        val twoPauses = s.enabled(Problem.Kind.TwoPauses)
        for ((k, t) in doc.tiers.withIndex()) {
            if (t !is IntervalTier) continue
            for (i in 0 until t.size) {
                val ref = IntervalRef(k, i)
                val text = t.texts[i]
                if (empty && k == ph && text.isEmpty()) out += Problem(Problem.Kind.Empty, ref)
                if (short && text.isNotEmpty() && t.durationOf(i) * 1000 < s.minDurationMs && text !in s.pauses) {
                    out += Problem(Problem.Kind.Short, ref, detail = "${(t.durationOf(i) * 1000).toInt()} ms")
                }
                if (unknown && k == ph && s.phonemeSet.isNotEmpty() && text.isNotEmpty() && text !in s.phonemeSet && text !in s.pauses) {
                    out += Problem(Problem.Kind.UnknownPhoneme, ref, Severity.Error, text)
                }
                val c = if (unsure) t.confidenceOf(i) else null
                if (c != null && c < s.confidenceBelow) out += Problem(Problem.Kind.LowConfidence, ref, detail = "${(c * 100).toInt()}%")
            }
            if (k == ph) {
                for (i in 0 until t.size) {
                    val text = t.texts[i]
                    val pause = text.isEmpty() || text in s.pauses
                    val d = t.durationOf(i)
                    if (long && !pause && s.maxDurationMs > 0 && d * 1000 > s.maxDurationMs) out += Problem(Problem.Kind.Long, IntervalRef(k, i), detail = "${(d * 1000).toInt()} ms")
                    if (longPause && pause && s.maxPauseSeconds > 0 && d > s.maxPauseSeconds) out += Problem(Problem.Kind.LongPause, IntervalRef(k, i), Severity.Error, sec(d))
                }
                if (s.maxPhraseSeconds > 0 && s.enabled(Problem.Kind.LongPhrase)) {
                    // stretches of singing between pauses long enough to cut at
                    var i = 0
                    while (i < t.size) {
                        fun cut(j: Int) = (t.texts[j].isEmpty() || t.texts[j] in s.pauses) && t.durationOf(j) * 1000 >= s.phrasePauseMs
                        if (cut(i)) { i++; continue }
                        var j = i
                        while (j + 1 < t.size && !cut(j + 1)) j++
                        val len = t.endOf(j) - t.startOf(i)
                        if (len > s.maxPhraseSeconds) out += Problem(Problem.Kind.LongPhrase, IntervalRef(k, i), Severity.Error, sec(len))
                        i = j + 1
                    }
                }
            }
            if (k == ph && s.diffsinger) {
                for (i in 0 until t.size) {
                    val text = t.texts[i]
                    val d = t.durationOf(i)
                    val ref = IntervalRef(k, i)
                    if (d <= 1e-6) { if (zero) out += Problem(Problem.Kind.ZeroLength, ref, Severity.Error) }
                    else if (frame && text.isNotEmpty() && text !in s.pauses && d * 1000 < s.frameMs) {
                        out += Problem(Problem.Kind.BelowFrame, ref, Severity.Error, "${(d * 1000).toInt()} ms")
                    }
                    if (space && text.trim().any { it.isWhitespace() }) out += Problem(Problem.Kind.SpaceInPhoneme, ref, Severity.Error, text)
                    if (twoPauses && i > 0 && text.isNotEmpty() && text in s.pauses && t.texts[i - 1] == text) out += Problem(Problem.Kind.TwoPauses, ref, detail = text)
                }
            }
            if (k == ph && s.diffsinger && s.enabled(Problem.Kind.NotesLength)) out += notesLength(doc, t, k)
            if (k == ph && s.pauseAtEdges && s.enabled(Problem.Kind.NoPauseAtEdge) && t.size > 0) {
                val want = s.edgePause.trim()
                fun ok(text: String) = if (want.isEmpty()) text in s.pauses else text == want
                if (!ok(t.texts.first())) out += Problem(Problem.Kind.NoPauseAtEdge, IntervalRef(k, 0), Severity.Error, want)
                if (t.size > 1 && !ok(t.texts.last())) out += Problem(Problem.Kind.NoPauseAtEdge, IntervalRef(k, t.size - 1), Severity.Error, want)
            }
        }
        return out
    }
}
