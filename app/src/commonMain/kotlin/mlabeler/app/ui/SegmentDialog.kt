package mlabeler.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import mlabeler.app.i18n.L
import mlabeler.app.i18n.S
import mlabeler.app.state.AppState
import mlabeler.app.state.EditorState
import mlabeler.app.state.isNiaoFolder
import mlabeler.app.state.niaoShown
import mlabeler.app.theme.T
import mlabeler.core.audio.WavEdit
import mlabeler.core.ds.Dataset
import mlabeler.core.ds.SegmentOptions
import mlabeler.core.edit.Edits
import mlabeler.core.format.HtkLab
import mlabeler.core.format.LabelFormat
import mlabeler.core.format.TextGridFormat
import mlabeler.core.io.Paths
import mlabeler.core.model.IntervalTier
import mlabeler.core.model.LabelDoc

private val titleT = L("Cut into segments", "Нарезка на сегменты")
private val aboutT = L("Segments are the named parts of the \"segments\" lane. Fill it automatically, then move its boundaries, rename or remove segments as with any labels. Each named segment is saved as its own WAV (and labels) — the recording itself stays as it is.",
    "Сегменты — это подписанные части слоя «segments». Заполните его автоматически, затем сдвигайте границы, переименовывайте и удаляйте сегменты как обычную разметку. Каждый подписанный сегмент сохраняется отдельным WAV (с разметкой); сама запись не меняется.")
private val bySilenceT = L("Segments by silence", "Сегменты по тишине")
private val byPausesT = L("Segments by pauses of the labels", "Сегменты по паузам разметки")
private val fromRangeT = L("The selection becomes a segment", "Сегмент из выделения")
private val countT = L("Named segments: {0}", "Подписанных сегментов: {0}")
private val noneT = L("No \"segments\" lane yet", "Слоя «segments» пока нет")
private val folderT = L("Save to (folder next to the recording; a \"/\" in a segment's name makes a subfolder, e.g. power/001)",
    "Куда сохранить (папка рядом с записью; «/» в имени сегмента создаёт подпапку, например power/001)")
private val withLabelsT = L("With labels", "С разметкой")
private val saveT = L("Save the segments", "Сохранить сегменты")
private val savedT = L("Saved segments: {0} in {1}", "Сохранено сегментов: {0} в {1}")
private val namesT = L("Names from a list (separated by spaces or lines), in the order of the segments", "Имена по списку (через пробел или с новой строки), по порядку сегментов")
private val namesBtnT = L("Name the segments", "Назвать сегменты")
private val namesFileT = L("From a file…", "Из файла…")
private val namedT = L("Named {0} segments; {1} names left over", "Названо сегментов: {0}; лишних имён: {1}")
private val niaoT = L("NiaoNiao marks (.inf) for each part, placed from the loudness", "Метки NiaoNiao (.inf) для каждой части, по громкости")
private val sameT = L("unchanged: {0}", "без изменений: {0}")
private val keptT = L("left as they were: {0}", "оставлено прежними: {0}")
private val twiceT = L("Two segments are called \"{0}\"; rename one of them", "Два сегмента называются «{0}»; переименуйте один из них")
private val itselfT = L("The segment \"{0}\" would replace the recording itself; choose another name or folder", "Сегмент «{0}» заменил бы саму запись; выберите другое имя или папку")
private val replaceTitleT = L("Overwrite the segments saved before?", "Перезаписать сохранённые раньше сегменты?")
private val replaceAboutT = L("These files are already in the folder and differ from what would be saved now ({0}). Overwriting can't be undone.",
    "Эти файлы уже есть в папке и отличаются от того, что будет сохранено сейчас ({0}). Перезапись нельзя отменить.")
private val replaceSureT = L("Yes, I'm sure: overwrite them", "Да, я точно уверен(а): перезаписать их")
private val replaceBtnT = L("Overwrite", "Перезаписать")
private val onlyNewT = L("Save only the new ones", "Сохранить только новые")
private val soundModeT = L("Sound editing is on: every change of the sound is already in the file, so the segments are cut from the changed sound. The lane can be filled and named here; to move its boundaries by hand, leave sound editing or turn on editing the labels in its panel.",
    "Включена правка звука: все изменения звука уже записаны в файл, поэтому сегменты режутся из изменённого звука. Слой можно заполнить и назвать здесь; чтобы двигать его границы вручную, выйдите из правки звука или включите в её панели редактирование меток.")
private val brushPendingT = L("What the brush painted isn't removed yet and won't be in the segments.", "Закрашенное кистью ещё не убрано и в сегменты не попадёт.")
private val brushApplyT = L("Remove the painted now", "Убрать закрашенное сейчас")

/** Puts [parts] on the segments lane of the open file (made when missing), named [names] or <file>_01, _02 … */
internal fun fillSegments(ed: EditorState, parts: List<Pair<Double, Double>>, names: List<String>? = null) {
    val item = ed.item ?: return
    val stem = Paths.stem(item.audioPath)
    val lane = IntervalTier.fromIntervals("segments", parts.mapIndexed { k, (a, b) -> Triple(a, b, names?.getOrNull(k) ?: segmentName(stem, k + 1)) }, ed.duration)
    // the lane only plans the cutting, so it may change in sound editing too
    ed.updateSegmentsLane { d ->
        val k = d.tiers.indexOfFirst { it is IntervalTier && it.name.lowercase() in Dataset.SEGMENT_TIER_NAMES }
        if (k >= 0) d.replace(k, lane) else LabelDoc(listOf(lane) + d.tiers)
    }
    ed.activeTier = 0
}

private fun segmentName(stem: String, n: Int) = "${stem}_${n.toString().padStart(2, '0')}"

/**
 * Makes [a]..[b] (s) a segment. The other segments keep their names and places; those it overlaps go, and when it is
 * just one the new piece takes its name (the same segment, selected more exactly).
 */
internal fun addSegment(ed: EditorState, a: Double, b: Double) {
    val stem = Paths.stem(ed.item?.audioPath ?: return)
    val seg = ed.doc?.tiers?.firstOrNull { it is IntervalTier && it.name.lowercase() in Dataset.SEGMENT_TIER_NAMES } as? IntervalTier
    val old = seg?.let { t -> (0 until t.size).filter { t.texts[it].isNotBlank() }.map { Triple(t.startOf(it), t.endOf(it), t.texts[it]) } } ?: emptyList()
    val (kept, gone) = old.partition { it.second <= a || it.first >= b }
    val used = old.mapNotNull { it.third.takeIf { n -> n.startsWith(stem + "_") }?.removePrefix(stem + "_")?.toIntOrNull() }
    val name = gone.singleOrNull()?.third ?: segmentName(stem, (used.maxOrNull() ?: 0) + 1)
    val all = (kept + Triple(a, b, name)).sortedBy { it.first }
    fillSegments(ed, all.map { it.first to it.second }, all.map { it.third })
}

/** What to do with files already there that differ from the segments being saved. */
internal enum class ExistingSegments { Ask, Keep, Replace }

/** [written] segments went to [base]; [same] were there already just like that; [different]: names of those that differ. */
internal data class SegmentsSaved(val written: Int, val base: String, val same: Int = 0, val different: List<String> = emptyList())

/** [p] without "." and "..", to tell whether two paths are the same file. */
private fun plainPath(p: String): String {
    val out = ArrayList<String>()
    for (s in p.replace('\\', '/').split('/')) when (s) {
        ".", "" -> Unit
        ".." -> if (out.isNotEmpty()) out.removeAt(out.size - 1)
        else -> out += s.lowercase()
    }
    return out.joinToString("/")
}

/**
 * Writes each named segment of the open file into [folder] (next to the recording) as its own WAV, with its labels
 * or NiaoNiao marks. The sound is read from the file, so changes made in sound editing are in the segments.
 *
 * Segments saved before are left alone when nothing changed in them. When some differ, [existing] decides: Ask writes
 * nothing and returns their names, Keep writes only the new ones, Replace overwrites them. Throws when nothing can be
 * written (not a WAV, two segments with one name).
 */
internal suspend fun saveSegments(
    ed: EditorState, folder: String, withLabels: Boolean, niao: Boolean, existing: ExistingSegments = ExistingSegments.Ask,
): SegmentsSaved {
    val item = ed.item ?: error(noneT())
    val d = ed.doc ?: error(noneT())
    val duration = ed.duration
    val segIndex = d.tiers.indexOfFirst { it is IntervalTier && it.name.lowercase() in Dataset.SEGMENT_TIER_NAMES }
    val t = d.tiers.getOrNull(segIndex) as? IntervalTier ?: error(noneT())
    val named = (0 until t.size).filter { t.texts[it].isNotBlank() }
    val fs = ed.workspace.fs
    val base = Paths.join(Paths.parent(item.audioPath), folder.trim().trim('/', '\\'))
    val fmt = ed.workspace.state.defaultFormat.takeIf { it == LabelFormat.TextGrid } ?: LabelFormat.Lab
    return withContext(Dispatchers.Default) {
        val bytes = fs.read(item.audioPath)
        if (!mlabeler.core.audio.Wav.isWav(bytes)) error(S.unsupportedAudio())
        val w = WavEdit(bytes)
        val labels = d.copy(tiers = d.tiers.filterIndexed { k, _ -> k != segIndex })
        val names = named.map { i -> t.texts[i].trim().replace('\\', '/') }
        // (names that differ only in case are one file on Windows and macOS)
        names.groupBy { it.lowercase() }.values.firstOrNull { it.size > 1 }?.let { error(twiceT.format(it.first())) }
        val targets = names.map { Paths.join(base, "$it.wav") }
        val source = plainPath(item.audioPath)
        targets.indexOfFirst { plainPath(it) == source }.let { if (it >= 0) error(itselfT.format(names[it])) }

        /** The files of one segment: path to content. */
        fun filesOf(n: Int): List<Pair<String, ByteArray>> {
            val a = t.startOf(named[n])
            val b = t.endOf(named[n])
            val path = targets[n]
            val from = (a * w.sampleRate).roundToInt().coerceIn(0, w.frames)
            val to = (b * w.sampleRate).roundToInt().coerceIn(from, w.frames)
            val wav = w.slice(from, to)
            val out = mutableListOf(path to wav)
            if (niao) {
                val part = mlabeler.core.audio.Wav.decode(wav)
                mlabeler.core.format.NiaoNiao.auto(part.samples, part.sampleRate)
                    ?.let { mlabeler.core.format.NiaoNiao.measure(it, part.samples, part.sampleRate) }
                    ?.let { out += Paths.withExt(path, "inf") to it.write().encodeToByteArray() }
            } else if (withLabels) {
                // the labels end exactly where the samples do: no sliver of an empty label after the last phoneme
                val length = (to - from).toDouble() / w.sampleRate
                val part = Edits.fitToDuration(Edits.crop(labels, a, b, duration), length)
                val text = if (fmt == LabelFormat.TextGrid) TextGridFormat.write(part, length) else HtkLab.write(part)
                out += Paths.withExt(path, fmt.extension) to text.encodeToByteArray()
            }
            return out
        }
        fun same(f: Pair<String, ByteArray>) = fs.exists(f.first) && fs.read(f.first).contentEquals(f.second)
        fun differs(files: List<Pair<String, ByteArray>>) = files.any { fs.exists(it.first) && !same(it) }

        // (made one at a time, so a long recording isn't held in memory twice)
        val different = names.indices.filter { differs(filesOf(it)) }
        val unchanged = names.indices.filter { it !in different && filesOf(it).all(::same) }
        if (different.isNotEmpty() && existing == ExistingSegments.Ask) return@withContext SegmentsSaved(0, base, unchanged.size, different.map { names[it] })
        var written = 0
        for (n in names.indices) {
            if (n in unchanged || (n in different && existing == ExistingSegments.Keep)) continue
            for (f in filesOf(n)) if (!same(f)) {
                fs.mkdirs(Paths.parent(f.first))
                fs.write(f.first, f.second)
            }
            written++
        }
        SegmentsSaved(written, base, unchanged.size, if (existing == ExistingSegments.Keep) different.map { names[it] } else emptyList())
    }
}

/** Asks before segments saved earlier are overwritten; the button works only after the question is answered. */
@Composable
private fun ReplaceSegmentsDialog(names: List<String>, close: () -> Unit, onlyNew: () -> Unit, replace: () -> Unit) {
    val c = T.c
    var sure by remember { mutableStateOf(false) }
    Overlay(close, 520) {
        DialogContent(footer = {
            Btn(S.cancel()) { close() }
            Btn(onlyNewT()) { onlyNew() }
            Btn(replaceBtnT(), primary = true, enabled = sure) { replace() }
        }) {
            Text(replaceTitleT(), color = c.text, fontSize = 17.sp)
            Text(replaceAboutT.format(names.size), color = c.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp, bottom = 8.dp))
            Text(names.take(12).joinToString(", ") + if (names.size > 12) " …" else "", color = c.text, fontSize = 13.sp)
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Toggle(sure, { sure = it })
                Text(replaceSureT(), color = c.danger, fontSize = 13.sp, modifier = Modifier.padding(start = 8.dp))
            }
        }
    }
}

/** Marking pieces of a long recording on a "segments" lane and saving each as its own file. */
@Composable
fun SegmentDialog(app: AppState) {
    val ed = app.editor ?: return
    val c = T.c
    val item = ed.item ?: return
    val doc = ed.doc
    val duration = ed.duration
    val segIndex = doc?.tiers?.indexOfFirst { it is IntervalTier && it.name.lowercase() in Dataset.SEGMENT_TIER_NAMES } ?: -1
    val seg = doc?.tiers?.getOrNull(segIndex) as? IntervalTier
    val named = seg?.let { t -> (0 until t.size).filter { t.texts[it].isNotBlank() } } ?: emptyList()
    var folder by remember { mutableStateOf(Paths.stem(item.audioPath) + "_parts") }
    var withLabels by remember { mutableStateOf(true) }
    var names by remember { mutableStateOf("") }
    // NiaoNiao marks only where NiaoNiao is in use
    val niaoShown = ed.niaoShown()
    var niao by remember { mutableStateOf(ed.isNiaoFolder()) }
    val scope = rememberCoroutineScope()
    fun close() { app.showSegments = false; ed.requestFocus() }
    fun fill(parts: List<Pair<Double, Double>>) = fillSegments(ed, parts)
    // names of saved segments that differ: asked about before anything is written
    var clash by remember { mutableStateOf<List<String>>(emptyList()) }
    var saving by remember { mutableStateOf(false) }
    fun save(existing: ExistingSegments) {
        if (saving) return
        saving = true
        scope.launch {
            runCatching { saveSegments(ed, folder, withLabels, niao, existing) }
                .onSuccess { r ->
                    if (r.different.isNotEmpty() && existing == ExistingSegments.Ask) clash = r.different
                    else {
                        app.message(listOfNotNull(savedT.format(r.written, r.base), sameT.format(r.same).takeIf { r.same > 0 },
                            keptT.format(r.different.size).takeIf { r.different.isNotEmpty() }).joinToString(" · "))
                        ed.rescan(); close()
                    }
                }
                .onFailure { app.message(it.message ?: it.toString(), error = true) }
            saving = false
        }
    }

    Overlay({ if (clash.isNotEmpty()) clash = emptyList() else close() }, 560) {
        DialogContent(footer = {
            Btn(S.cancel()) { close() }
            Btn(saveT(), primary = true, enabled = seg != null && named.isNotEmpty() && folder.isNotBlank() && !ed.cleanup.busy && !saving) { save(ExistingSegments.Ask) }
        }) {
            Text(titleT(), color = c.text, fontSize = 17.sp)
            Text(aboutT(), color = c.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp, bottom = 10.dp))
            if (ed.soundMode) {
                Text(soundModeT(), color = c.text, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp))
                ed.maskVersion // shown again when the painting changes
                if (!ed.spectralMask.isEmpty() && ed.maskItem == item.id) Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(brushPendingT(), color = c.danger, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Btn(brushApplyT(), enabled = !ed.cleanup.busy) { ed.cleanup.erasePainted() }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Btn(bySilenceT()) {
                    val a = ed.audio ?: return@Btn
                    fill(mlabeler.core.ds.Silence.sounding(a.samples, a.sampleRate))
                }
                val ph = doc?.let { d -> d.tiers.getOrNull(d.phonemeTierIndex()) as? IntervalTier }
                if (ph != null && ph.texts.count { it.isNotBlank() } > 2) Btn(byPausesT()) {
                    val d = doc.copy(tiers = doc.tiers.filterNot { it is IntervalTier && it.name.lowercase() in Dataset.SEGMENT_TIER_NAMES })
                    fill(Dataset.cuts(d, duration, SegmentOptions(), mlabeler.app.state.Dictionaries.byName(ed.workspace.state.dictionary)))
                }
                Btn(fromRangeT(), enabled = ed.range != null) {
                    val (a, b) = ed.range ?: return@Btn
                    addSegment(ed, a, b)
                }
            }
            Text(if (seg == null) noneT() else countT.format(named.size), color = c.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
            if (seg != null && named.isNotEmpty()) {
                Text(namesT(), color = c.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp))
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Field(names, { names = it }, Modifier.weight(1f))
                    if (mlabeler.app.Platform.hasNativeFolderPicker) Btn(namesFileT()) {
                        scope.launch {
                            val f = withContext(Dispatchers.Default) { mlabeler.app.Platform.pickFileNative(namesFileT(), listOf("txt"), Paths.parent(item.audioPath)) }
                            if (f != null) names = runCatching { mlabeler.core.io.decodeGuess(ed.workspace.fs.read(f), "UTF-8").first }.getOrDefault("")
                                .split(Regex("[\\s,]+")).filter { it.isNotBlank() }.joinToString(" ")
                        }
                    }
                    Btn(namesBtnT(), enabled = names.isNotBlank()) {
                        val list = names.split(Regex("[\\s,]+")).filter { it.isNotBlank() }
                        val t = seg
                        ed.updateSegmentsLane { d -> d.replace(segIndex, IntervalTier(t.name, t.bounds, t.texts.mapIndexed { i, x -> named.indexOf(i).let { k -> if (k >= 0 && k < list.size) list[k] else x } }, t.confidence)) }
                        app.message(namedT.format(minOf(list.size, named.size), (list.size - named.size).coerceAtLeast(0)))
                    }
                }
            }
            Text(folderT(), color = c.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp))
            Field(folder, { folder = it }, Modifier.fillMaxWidth().padding(top = 4.dp))
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Toggle(withLabels, { withLabels = it })
                Text(withLabelsT(), color = c.text, fontSize = 13.sp, modifier = Modifier.padding(start = 8.dp))
            }
            if (niaoShown) Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Toggle(niao, { niao = it })
                Text(niaoT(), color = c.text, fontSize = 13.sp, modifier = Modifier.padding(start = 8.dp))
            }
        }
    }
    if (clash.isNotEmpty()) ReplaceSegmentsDialog(clash, { clash = emptyList() },
        onlyNew = { clash = emptyList(); save(ExistingSegments.Keep) }, replace = { clash = emptyList(); save(ExistingSegments.Replace) })
}
