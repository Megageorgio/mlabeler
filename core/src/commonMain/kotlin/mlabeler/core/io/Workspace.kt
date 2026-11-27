package mlabeler.core.io

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import mlabeler.core.edit.Edits
import mlabeler.core.format.AudacityLabels
import mlabeler.core.format.FormatException
import mlabeler.core.format.HtkLab
import mlabeler.core.format.LabelFormat
import mlabeler.core.format.TextGridFormat
import mlabeler.core.model.LabelDoc
import mlabeler.core.model.name

val ALL_AUDIO_EXTENSIONS = setOf("wav", "flac", "mp3", "ogg", "m4a", "aac", "opus", "aif", "aiff")

/** Audio files that are listed; WAV only unless the user turns the others on. */
object AudioFormats {
    var accepted: Set<String> = setOf("wav")
}

val AUDIO_EXTENSIONS: Set<String> get() = AudioFormats.accepted

@Serializable
data class ItemMarks(val done: Boolean = false, val star: Boolean = false, val tag: String = "")

@Serializable
data class ItemState(
    val marks: ItemMarks = ItemMarks(),
    /** Last view start and zoom. */
    val viewStart: Double = 0.0,
    val pixelsPerSecond: Double = 0.0,
    /** Time spent labelling this recording, ms: only while the user was doing something (see the app's WorkTimer). */
    val workMs: Long = 0,
    /** Labels files shown for comparison with this recording only (inside the folder: relative to it, with "/"). */
    val compareFiles: List<String> = emptyList(),
    /** Comparison folders taken out for this recording (their labels became its tiers); absolute, as in compareFolders. */
    val compareDropped: List<String> = emptyList(),
    /** Comparisons of this recording hidden from the picture (keys: "file:<path>", "snap:<file>"). */
    val compareHidden: List<String> = emptyList(),
    /** Labels kept in .mlabeler/compare for comparison: tiers moved there and results of models. */
    val snapshots: List<CompareSnapshot> = emptyList(),
    /** Names of this recording's tiers that are not drawn (the eye in the Tiers panel). */
    val hiddenTiers: List<String> = emptyList(),
    /**
     * Its labels file holds one tier (lab, Audacity txt) and the others are in .mlabeler/tiers: which of them is the
     * file's (by position); -1 = none kept there.
     */
    val tierInFile: Int = -1,
)

/**
 * Labels kept for comparison as .mlabeler/compare/<recording id without its extension>/[file] (a TextGrid):
 * a tier moved out of the labels ([model] false) or a model's result, for the part [start]..[end] when set.
 */
@Serializable
data class CompareSnapshot(val file: String, val name: String, val model: Boolean = false, val start: Double? = null, val end: Double? = null)

@Serializable
data class WorkspaceState(
    val items: Map<String, ItemState> = emptyMap(),
    val lastItem: String? = null,
    /** Format for files that have no labels yet. */
    val defaultFormat: LabelFormat = LabelFormat.Lab,
    /** Folders with labels relative to the workspace, searched in addition to the audio folder. */
    val labelFolders: List<String> = emptyList(),
    /** Folders (absolute) whose labels are shown next to these for comparison. */
    val compareFolders: List<String> = emptyList(),
    /** Comparison folders hidden from the picture (for every recording). */
    val compareHidden: List<String> = emptyList(),
    /** What is labelled in this folder: "labels" (lab/TextGrid tiers) or "oto"; null = detect. */
    val kind: String? = null,
    /** Phoneme dictionary used to group phonemes into notes ("" = guess from letters). */
    val dictionary: String = "",
    /** Last DiffSinger export folder. */
    val exportFolder: String = "",
    /** The file list grouped by subfolder (otherwise one flat list), and the folded subfolders. */
    val tree: Boolean = false,
    val folded: Set<String> = emptySet(),
    /** Time spent labelling in this folder, ms (all its recordings, those since removed included). */
    val workMs: Long = 0,
)

/** One audio file and where its labels are. [id] is the audio path relative to the workspace root. */
data class Item(val id: String, val audioPath: String, val labelPath: String?, val labelFormat: LabelFormat?) {
    val name: String get() = Paths.stem(audioPath)
}

class Workspace(val root: String, val fs: FileSystem = PlatformFs) {
    val metaDir = Paths.join(root, ".mlabeler")
    private val statePath = Paths.join(metaDir, "workspace.json")
    private val backedUp = mutableSetOf<String>()

    var state: WorkspaceState = loadState()
        private set

    var items: List<Item> = emptyList()
        private set

    private fun loadState(): WorkspaceState = try {
        if (fs.exists(statePath)) json.decodeFromString(WorkspaceState.serializer(), fs.read(statePath).decodeToString()) else WorkspaceState()
    } catch (e: Exception) {
        WorkspaceState()
    }

    fun updateState(transform: (WorkspaceState) -> WorkspaceState) {
        state = transform(state)
        try {
            fs.write(statePath, json.encodeToString(WorkspaceState.serializer(), state).encodeToByteArray())
        } catch (_: Exception) {
            // read-only folders still work, the state is just not kept
        }
    }

    fun updateItem(id: String, transform: (ItemState) -> ItemState) =
        updateState { it.copy(items = it.items + (id to transform(it.items[id] ?: ItemState()))) }

    fun itemState(id: String) = state.items[id] ?: ItemState()

    /** Scans the folder (three levels deep, skipping hidden folders). */
    fun scan(): List<Item> {
        val audio = listAudio()
        loadCsvs()
        items = audio.map { path ->
            val (label, fmt) = findLabels(path)
            Item(relative(path), path, label, fmt)
        }.sortedWith(compareBy(naturalOrder()) { it.id.lowercase() })
        return items
    }

    /** True when audio files were added, removed or renamed since the last [scan] (only lists folders). */
    fun audioChanged(): Boolean {
        val now = listAudio().mapTo(HashSet()) { relative(it) }
        return now.size != items.size || items.any { it.id !in now }
    }

    /** Audio files of the folder, three levels deep, hidden folders skipped. */
    fun listAudio(): List<String> {
        val audio = mutableListOf<String>()
        fun walk(dir: String, depth: Int) {
            val children = try { fs.list(dir) } catch (_: Exception) { emptyList() }
            for (c in children.sorted()) {
                val n = Paths.name(c)
                if (n.startsWith(".")) continue
                if (fs.isDirectory(c)) {
                    if (depth < 3) walk(c, depth + 1)
                } else if (Paths.ext(c) in AUDIO_EXTENSIONS) {
                    audio += c
                }
            }
        }
        walk(root, 0)
        return audio
    }

    fun relative(path: String): String = path.removePrefix(root).trimStart('/', '\\').replace('\\', '/')

    private fun candidates(audioPath: String): List<String> {
        val dir = Paths.parent(audioPath)
        val stem = Paths.stem(audioPath)
        val dirs = mutableListOf(dir)
        // common layouts: wav/ + lab/ (or TextGrid/) side by side
        val parent = Paths.parent(dir)
        if (Paths.name(dir).lowercase() in setOf("wav", "wavs", "audio")) {
            for (n in listOf("lab", "labs", "label", "labels", "TextGrid", "textgrid", "textgrids")) dirs += Paths.join(parent, n)
        }
        for (f in state.labelFolders) dirs += Paths.join(root, f)
        return dirs.flatMap { d -> listOf("TextGrid", "textgrid", "lab", "ds", "seg", "inf", "txt").map { Paths.join(d, "$stem.$it") } }
    }

    /** transcriptions.csv files of the folder (root and three levels down), parsed. */
    private val csvRows = mutableMapOf<String, MutableList<mlabeler.core.format.DsCsv.Row>>()
    /** The same files as read, cell by cell, so writing one row leaves every other row and column untouched. */
    private val csvLines = mutableMapOf<String, List<List<String>>>()

    private fun loadCsvs() {
        csvRows.clear()
        csvLines.clear()
        fun walk(dir: String, depth: Int) {
            val children = try { fs.list(dir) } catch (_: Exception) { emptyList() }
            for (c in children) {
                if (Paths.name(c).startsWith(".")) continue
                if (fs.isDirectory(c)) { if (depth < 3) walk(c, depth + 1) }
                else if (Paths.name(c).equals("transcriptions.csv", ignoreCase = true)) {
                    runCatching {
                        val text = decodeGuess(fs.read(c), "UTF-8").first
                        csvRows[c] = mlabeler.core.format.DsCsv.read(text).toMutableList()
                        csvLines[c] = mlabeler.core.format.Csv.parse(text)
                    }
                }
            }
        }
        walk(root, 0)
    }

    /** The csv whose folder (or the folder above the audio's) lists [stem]. */
    private fun csvFor(audioPath: String, stem: String): String? {
        val dir = Paths.parent(audioPath)
        return csvRows.entries.firstOrNull { (path, rows) ->
            val d = Paths.parent(path)
            (d == dir || d == Paths.parent(dir)) && rows.any { it.name == stem }
        }?.key
    }

    private fun findLabels(audioPath: String): Pair<String?, LabelFormat?> {
        for (c in candidates(audioPath)) {
            if (!fs.exists(c)) continue
            when (Paths.ext(c)) {
                "textgrid" -> return c to LabelFormat.TextGrid
                "ds" -> return c to LabelFormat.Ds
                "lab" -> {
                    val text = try { decodeGuess(fs.read(c), "UTF-8").first } catch (_: Exception) { "" }
                    if (text.isBlank() || HtkLab.isTimed(text)) return c to LabelFormat.Lab
                }
                "txt" -> {
                    val text = try { decodeGuess(fs.read(c), "UTF-8").first } catch (_: Exception) { "" }
                    if (AudacityLabels.looksLike(text)) return c to LabelFormat.Audacity
                }
                "seg" -> {
                    val text = try { decodeGuess(fs.read(c), "UTF-8").first } catch (_: Exception) { "" }
                    if (mlabeler.core.format.SegFile.looksLike(text)) return c to LabelFormat.Seg
                }
                "inf" -> {
                    val text = try { decodeGuess(fs.read(c), "UTF-8").first } catch (_: Exception) { "" }
                    if (mlabeler.core.format.NiaoNiao.looksLike(text)) return c to LabelFormat.Inf
                }
            }
        }
        csvFor(audioPath, Paths.stem(audioPath))?.let { return it to LabelFormat.DsCsv }
        return null to null
    }

    /** Reads labels of [item]; files without labels get one empty phoneme tier. */
    fun readLabels(item: Item, duration: Double): LabelDoc {
        val path = item.labelPath ?: return LabelDoc.empty(duration)
        val fmt = item.labelFormat ?: throw FormatException("Unknown label format")
        val doc = if (fmt == LabelFormat.DsCsv) csvRows[path]?.firstOrNull { it.name == item.name }?.doc ?: LabelDoc.empty(duration)
            else decode(fmt, path, decodeGuess(fs.read(path), "UTF-8").first, duration, item.audioPath, item.name)
        return Edits.fitToDuration(withKeptTiers(item.id, fmt, doc), duration)
    }

    /**
     * Labels in the file [path], in any format [readLabels] knows, told by its extension (a .lab must have times, a
     * .txt must be Audacity labels; of a transcriptions.csv the row [name], else its only row).
     */
    fun readLabelsFile(path: String, duration: Double, name: String = Paths.stem(path)): LabelDoc {
        val fmt = LabelFormat.byExtension(Paths.ext(path)) ?: throw FormatException("Not a labels file: " + Paths.name(path))
        val text = decodeGuess(fs.read(path), "UTF-8").first
        val known = text.isBlank() || when (fmt) {
            LabelFormat.Lab -> HtkLab.isTimed(text)
            LabelFormat.Audacity -> AudacityLabels.looksLike(text)
            LabelFormat.Seg -> mlabeler.core.format.SegFile.looksLike(text)
            LabelFormat.Inf -> mlabeler.core.format.NiaoNiao.looksLike(text)
            else -> true
        }
        if (!known) throw FormatException("Not ${fmt.title}: " + Paths.name(path))
        if (text.isBlank() && fmt != LabelFormat.TextGrid && fmt != LabelFormat.Ds) return LabelDoc.empty(duration)
        return Edits.fitToDuration(decode(fmt, path, text, duration, Paths.withExt(path, "wav"), name), duration)
    }

    private fun decode(fmt: LabelFormat, path: String, text: String, duration: Double, audioPath: String, name: String): LabelDoc = when (fmt) {
        LabelFormat.TextGrid -> TextGridFormat.read(text)
        LabelFormat.Lab -> if (text.isBlank()) LabelDoc.empty(duration) else HtkLab.read(text, duration = duration)
        LabelFormat.Audacity -> AudacityLabels.read(text, "phones", duration)
        LabelFormat.Ds -> mlabeler.core.format.DsFile.read(text, duration)
        LabelFormat.DsCsv -> mlabeler.core.format.DsCsv.read(text).let { rows -> rows.firstOrNull { it.name == name } ?: rows.singleOrNull() }?.doc
            ?: throw FormatException("No row \"$name\" in " + Paths.name(path))
        LabelFormat.Seg -> segWithUnits(path, mlabeler.core.format.SegFile.read(text, duration))
        LabelFormat.Inf -> mlabeler.core.format.NiaoNiao.toDoc(mlabeler.core.format.NiaoNiao.read(text), wavRate(audioPath) ?: mlabeler.core.format.NiaoNiao.SAMPLE_RATE,
            duration.takeIf { it > 0 })
    }

    // ---------- what .mlabeler keeps for a recording ----------

    /** Formats whose files hold one tier: the other tiers of the labels are kept in [tiersPath]. */
    private fun oneTier(fmt: LabelFormat?) = fmt == LabelFormat.Lab || fmt == LabelFormat.Audacity

    /** .mlabeler/[folder]/<recording [id], with its extension>, folder by folder. */
    private fun metaPath(folder: String, id: String): String =
        id.split('/', '\\').filter { it.isNotEmpty() }.fold(Paths.join(metaDir, folder)) { dir, part -> Paths.join(dir, part) }

    /**
     * .mlabeler/tiers/<recording id>.TextGrid: all tiers of a recording whose labels file holds one (lab, Audacity
     * txt), in their order; [ItemState.tierInFile] tells which one is the file's.
     */
    fun tiersPath(id: String) = metaPath("tiers", id) + ".TextGrid"

    /** .mlabeler/compare/<recording id>/: its snapshots ([CompareSnapshot]). */
    fun compareDir(id: String) = metaPath("compare", id)

    /** The labels of a one-tier file with the other tiers kept beside it put back: the file's own from the file. */
    private fun withKeptTiers(id: String, fmt: LabelFormat, doc: LabelDoc): LabelDoc {
        if (!oneTier(fmt)) return doc
        val path = tiersPath(id)
        if (!fs.exists(path)) return doc
        val kept = runCatching { TextGridFormat.read(decodeGuess(fs.read(path), "UTF-8").first) }.getOrNull() ?: return doc
        val k = itemState(id).tierInFile.takeIf { it in kept.tiers.indices } ?: kept.phonemeTierIndex()
        val own = doc.tiers.singleOrNull() ?: return doc
        if (k !in kept.tiers.indices || kept.tiers.size < 2) return doc
        return LabelDoc(kept.tiers.toMutableList().also { it[k] = own.renamed(kept.tiers[k].name) })
    }

    /** After writing [doc] in [fmt]: tiers its file can't hold are kept in [tiersPath] (and that goes when none are). */
    private fun keepTiers(id: String, fmt: LabelFormat, doc: LabelDoc, duration: Double) {
        val path = tiersPath(id)
        val k = doc.phonemeTierIndex()
        if (oneTier(fmt) && doc.tiers.size > 1 && k >= 0) {
            fs.mkdirs(Paths.parent(path))
            fs.write(path, TextGridFormat.write(doc, duration).encodeToByteArray())
            if (itemState(id).tierInFile != k) updateItem(id) { it.copy(tierInFile = k) }
        } else {
            if (fs.exists(path)) fs.delete(path)
            if (itemState(id).tierInFile >= 0) updateItem(id) { it.copy(tierInFile = -1) }
        }
    }

    /**
     * Writes [doc] as a snapshot of recording [id] called [name] (a file of its own in [compareDir]) and returns its
     * entry; listing it in [ItemState.snapshots] is the caller's.
     */
    fun writeSnapshot(id: String, name: String, doc: LabelDoc, model: Boolean = false, range: Pair<Double, Double>? = null): CompareSnapshot {
        val dir = compareDir(id)
        val base = name.map { if (it in "/\\:*?\"<>|" || it < ' ') '_' else it }.joinToString("").trim().trimStart('.').take(60).ifEmpty { "labels" }
        val taken = itemState(id).snapshots.mapTo(HashSet()) { it.file.lowercase() }
        var file = "$base.TextGrid"
        var n = 2
        while (file.lowercase() in taken || fs.exists(Paths.join(dir, file))) file = "$base (${n++}).TextGrid"
        fs.mkdirs(dir)
        fs.write(Paths.join(dir, file), TextGridFormat.write(doc).encodeToByteArray())
        return CompareSnapshot(file, name, model, range?.first, range?.second)
    }

    fun snapshotPath(id: String, s: CompareSnapshot) = Paths.join(compareDir(id), s.file)

    /** The labels of snapshot [s] of recording [id] as they were kept, or null when its file is gone or broken. */
    fun readSnapshot(id: String, s: CompareSnapshot): LabelDoc? =
        runCatching { TextGridFormat.read(decodeGuess(fs.read(snapshotPath(id, s)), "UTF-8").first) }.getOrNull()

    /** How [path], a labels file shown for comparison, is kept in [ItemState.compareFiles]: relative inside the folder. */
    fun storedPath(path: String): String {
        val p = path.replace('\\', '/')
        val r = root.replace('\\', '/').trimEnd('/') + "/"
        return if (p.startsWith(r)) p.removePrefix(r) else path
    }

    /** The file of a path kept in [ItemState.compareFiles]. */
    fun resolvePath(stored: String): String =
        if (stored.startsWith("/") || stored.startsWith("\\") || stored.getOrNull(1) == ':') stored
        else stored.split('/').filter { it.isNotEmpty() }.fold(root) { dir, part -> Paths.join(dir, part) }

    /**
     * What .mlabeler keeps by the name of recording [oldId] (its snapshots, its kept tiers) now belongs to [newId]
     * (it was renamed or moved); its entry in the state is the caller's.
     */
    fun moveItemFiles(oldId: String, newId: String) {
        if (oldId == newId) return
        val from = compareDir(oldId)
        val to = compareDir(newId)
        val files = runCatching { fs.list(from) }.getOrDefault(emptyList()).filter { !fs.isDirectory(it) }
        if (files.isNotEmpty()) fs.mkdirs(to)
        for (f in files) runCatching { move(f, Paths.join(to, Paths.name(f))) }
        dropIfEmpty(from)
        val tiers = tiersPath(oldId)
        if (fs.exists(tiers)) runCatching { fs.mkdirs(Paths.parent(tiersPath(newId))); move(tiers, tiersPath(newId)) }
    }

    /** Removes folder [dir] of .mlabeler when nothing is left in it. */
    private fun dropIfEmpty(dir: String) {
        runCatching { if (fs.isDirectory(dir) && fs.list(dir).isEmpty()) fs.delete(dir) }
    }

    /** The files .mlabeler keeps by the name of recording [id] ([moveItemFiles]). */
    private fun itemFiles(id: String): List<String> =
        runCatching { fs.list(compareDir(id)) }.getOrDefault(emptyList()).filter { !fs.isDirectory(it) } +
            listOf(tiersPath(id)).filter { fs.exists(it) }

    /**
     * A .seg's labels with the transitions of its .trans as a lane ([mlabeler.core.format.SegUnits.TIER]): the k-th
     * where its articulation file (.as<k>) has it, a little around its changes of phoneme when there is none.
     */
    private fun segWithUnits(segPath: String, doc: LabelDoc): LabelDoc {
        val ph = doc.tiers.getOrNull(doc.phonemeTierIndex()) as? mlabeler.core.model.IntervalTier ?: return doc
        val transPath = Paths.withExt(segPath, "trans")
        val trans = if (fs.exists(transPath)) runCatching { decodeGuess(fs.read(transPath), "UTF-8").first }.getOrNull() else null
        val units = trans?.let { mlabeler.core.format.TransFile.units(it) } ?: return doc
        val rate = wavRate(Paths.withExt(segPath, "wav")) ?: 44100
        val blocks = articulations(segPath, units.size)
        val known = units.mapIndexed { k, u -> u to blocks.getOrNull(k)?.takeIf { it.phonemes == u }?.times(rate) }
        return doc.copy(tiers = doc.tiers + mlabeler.core.format.SegUnits.lane(ph, known))
    }

    /**
     * The articulation of each of [count] transitions: .as<k> for the k-th (or the k-th block of a .as0 that has
     * them all, as written by earlier versions).
     */
    private fun articulations(segPath: String, count: Int): List<mlabeler.core.format.ArticulationFile.Block?> {
        fun read(k: Int) = Paths.withExt(segPath, "as$k").takeIf { fs.exists(it) }?.let { p ->
            runCatching { mlabeler.core.format.ArticulationFile.read(decodeGuess(fs.read(p), "UTF-8").first) }.getOrNull()
        }
        val first = read(0).orEmpty()
        return (0 until count).map { k -> if (k == 0) first.firstOrNull() else read(k)?.firstOrNull() ?: first.getOrNull(k)?.takeIf { first.size > 1 } }
    }

    /** The sample rate in a WAV header, or null. */
    private fun wavRate(path: String): Int? = runCatching {
        val b = fs.read(path)
        if (b.size < 28 || b.decodeToString(0, 4) != "RIFF") return null
        var p = 12
        while (p + 8 <= b.size) {
            val id = b.decodeToString(p, p + 4)
            val len = (b[p + 4].toInt() and 0xFF) or ((b[p + 5].toInt() and 0xFF) shl 8) or ((b[p + 6].toInt() and 0xFF) shl 16) or ((b[p + 7].toInt() and 0xFF) shl 24)
            if (id == "fmt ") return (b[p + 12].toInt() and 0xFF) or ((b[p + 13].toInt() and 0xFF) shl 8) or ((b[p + 14].toInt() and 0xFF) shl 16) or ((b[p + 15].toInt() and 0xFF) shl 24)
            p += 8 + len + (len and 1)
        }
        null
    }.getOrNull()

    /** Labels for [stem] in [dir] (any format [readLabelsFile] reads but a csv), or null. */
    fun readLabelsIn(dir: String, stem: String, duration: Double): LabelDoc? {
        for (ext in listOf("TextGrid", "textgrid", "lab", "txt", "ds", "seg", "inf")) {
            val p = Paths.join(dir, "$stem.$ext")
            if (!fs.exists(p)) continue
            val text = runCatching { decodeGuess(fs.read(p), "UTF-8").first }.getOrNull() ?: continue
            if (text.isBlank()) continue
            return runCatching { readLabelsFile(p, duration, stem) }.getOrNull() ?: continue
        }
        return null
    }

    /**
     * Writes [doc] with all its tiers as .mlabeler/recovered/<[id] without its extension>.TextGrid (a free name:
     * " (2)", " (3)"… when taken) and returns the path: the unsaved labels of a recording that is no longer there.
     */
    fun writeRecovered(id: String, doc: LabelDoc): String {
        val parts = id.split('/', '\\').filter { it.isNotEmpty() }
        val rel = parts.dropLast(1) + Paths.stem(parts.lastOrNull() ?: "recording")
        val base = rel.fold(Paths.join(metaDir, "recovered")) { dir, part -> Paths.join(dir, part) }
        var path = "$base.TextGrid"
        var n = 2
        while (fs.exists(path)) path = "$base (${n++}).TextGrid"
        fs.mkdirs(Paths.parent(path))
        fs.write(path, TextGridFormat.write(doc, doc.end).encodeToByteArray())
        return path
    }

    /**
     * Writes labels in the item's format (or [format]) and returns the updated item.
     * The previous file is copied to .mlabeler/backup once per session.
     */
    fun writeLabels(item: Item, doc: LabelDoc, duration: Double, format: LabelFormat? = null, f0: ((Double) -> Float?)? = null): Item {
        val fmt = (format ?: item.labelFormat ?: state.defaultFormat).let { f ->
            if (f == LabelFormat.DsCsv && item.labelFormat != LabelFormat.DsCsv) LabelFormat.Lab else f
        }
        val path = if (item.labelPath != null && fmt == item.labelFormat) item.labelPath else Paths.withExt(item.audioPath, fmt.extension)
        if (fs.exists(path) && path !in backedUp) {
            val stamp = timestamp()
            val name = item.id.replace('/', '_').substringBeforeLast('.') + ".$stamp." + Paths.ext(path)
            try {
                fs.copy(path, Paths.join(Paths.join(metaDir, "backup"), name))
                backedUp += path
            } catch (_: Exception) {
            }
        }
        val old = if (fs.exists(path)) runCatching { fs.read(path).decodeToString() }.getOrNull() else null
        val text = when (fmt) {
            LabelFormat.Seg -> {
                // the transcription next to it follows the phonemes (left as it was while they are the same)
                val transPath = Paths.withExt(path, "trans")
                val oldTrans = if (fs.exists(transPath)) runCatching { fs.read(transPath).decodeToString() }.getOrNull() else null
                val unitsTier = doc.tiers.filterIsInstance<mlabeler.core.model.IntervalTier>().firstOrNull { t -> t.name == mlabeler.core.format.SegUnits.TIER }
                val ph = doc.tiers.getOrNull(doc.phonemeTierIndex()) as? mlabeler.core.model.IntervalTier
                val parsed = if (unitsTier != null && ph != null) mlabeler.core.format.SegUnits.parse(unitsTier, ph) else null
                val trans = mlabeler.core.format.TransFile.write(mlabeler.core.format.SegFile.phonemes(doc), oldTrans,
                    units = parsed?.map { it.phonemes })
                writeBeside(transPath, oldTrans, trans)
                // each transition's articulation file follows the lane
                if (parsed != null && ph != null) runCatching { writeArticulations(item, path, parsed, ph) }
                mlabeler.core.format.SegFile.write(doc, old)
            }
            LabelFormat.Lab -> HtkLab.write(doc)
            LabelFormat.Inf -> {
                // the pitch and the levels stay as they were until they are measured again
                val previous = old?.takeIf { mlabeler.core.format.NiaoNiao.looksLike(it) }?.let { mlabeler.core.format.NiaoNiao.read(it) }
                val inf = mlabeler.core.format.NiaoNiao.fromDoc(doc, wavRate(item.audioPath) ?: mlabeler.core.format.NiaoNiao.SAMPLE_RATE, previous)
                    ?: throw FormatException("No sound marked for the .inf")
                inf.write()
            }
            LabelFormat.TextGrid -> TextGridFormat.write(doc, duration)
            LabelFormat.Audacity -> AudacityLabels.write(doc)
            LabelFormat.Ds -> mlabeler.core.format.DsFile.write(doc, if (fs.exists(path)) runCatching { fs.read(path).decodeToString() }.getOrNull() else null, f0)
            LabelFormat.DsCsv -> {
                // replace this recording's row, keep the others as they were
                val rows = csvRows.getOrPut(path) { mutableListOf() }
                val k = rows.indexOfFirst { it.name == item.name }
                val row = mlabeler.core.format.DsCsv.Row(item.name, doc)
                if (k >= 0) rows[k] = row else rows += row
                val lines = mlabeler.core.format.DsCsv.update(csvLines[path] ?: emptyList(), item.name, doc)
                csvLines[path] = lines
                mlabeler.core.format.Csv.write(lines)
            }
        }
        fs.write(path, text.encodeToByteArray())
        runCatching { keepTiers(item.id, fmt, doc, duration) }
        val updated = item.copy(labelPath = path, labelFormat = fmt)
        items = items.map { if (it.id == item.id) updated else it }
        return updated
    }

    /** Writes [text] to [path] when it differs from [old], copying the old file to the backup folder first. */
    private fun writeBeside(path: String, old: String?, text: String) {
        if (text == old) return
        if (old != null && path !in backedUp) runCatching {
            fs.copy(path, Paths.join(Paths.join(metaDir, "backup"), Paths.stem(path) + ".${timestamp()}." + Paths.ext(path)))
            backedUp += path
        }
        fs.write(path, text.encodeToByteArray())
    }

    /**
     * Writes .as<k> for the k-th transition of [units] (of two or more phonemes) where it changed; a file left
     * without a transition (it was taken away) goes to the backup folder.
     */
    private fun writeArticulations(item: Item, segPath: String, units: List<mlabeler.core.format.SegUnits.Unit>, ph: mlabeler.core.model.IntervalTier) {
        val old = articulations(segPath, maxOf(units.size, 1))
        val legacy = Paths.withExt(segPath, "as0").let { p -> fs.exists(p) && runCatching { mlabeler.core.format.ArticulationFile.read(decodeGuess(fs.read(p), "UTF-8").first).size > 1 }.getOrDefault(false) }
        val audio by lazy { fs.open(item.audioPath).use { s -> mlabeler.core.audio.Wav.decode(s) } }
        val pitch by lazy { mlabeler.core.dsp.Pitch.yin(audio.samples, audio.sampleRate, 0.005) }
        fun voiced(a: Double, b: Double): Boolean {
            val v = pitch.values
            val i0 = (a / 0.005).toInt().coerceIn(0, v.size); val i1 = maxOf(i0 + 1, (b / 0.005).toInt()).coerceIn(i0, v.size)
            if (i1 <= i0) return false
            return (i0 until i1).count { v[it] > 0f } * 2 >= (i1 - i0)
        }
        val rate = wavRate(item.audioPath) ?: 44100
        for ((k, u) in units.withIndex()) {
            val path = Paths.withExt(segPath, "as$k")
            if (u.phonemes.size < 2) { retire(path); continue }
            val prev = old.getOrNull(k)
            val block = mlabeler.core.format.SegUnits.block(u, ph, prev, rate, { audio.samples.size }, ::voiced)
            if (block == prev && !(k == 0 && legacy)) continue
            val oldText = if (fs.exists(path)) runCatching { decodeGuess(fs.read(path), "UTF-8").first }.getOrNull() else null
            writeBeside(path, oldText, mlabeler.core.format.ArticulationFile.write(listOf(block)))
        }
        // files of transitions taken away
        var k = units.size
        while (fs.exists(Paths.withExt(segPath, "as$k"))) { retire(Paths.withExt(segPath, "as$k")); k++ }
    }

    /** Moves a file no longer used to the backup folder. */
    private fun retire(path: String) {
        if (!fs.exists(path)) return
        runCatching {
            fs.copy(path, Paths.join(Paths.join(metaDir, "backup"), Paths.stem(path) + ".${timestamp()}." + Paths.ext(path)))
            fs.delete(path)
        }
    }

    /**
     * Files that belong to a recording besides itself: everything named after it next to it and in the label
     * folders (labels of any format, .trans, MIDI, UTAU caches such as "name_wav.frq").
     */
    fun companions(item: Item): List<String> {
        val stem = Paths.stem(item.audioPath)
        val dirs = (listOf(Paths.parent(item.audioPath)) + candidates(item.audioPath).map { Paths.parent(it) }).distinct()
        val out = mutableListOf<String>()
        for (d in dirs) {
            val children = try { fs.list(d) } catch (_: Exception) { emptyList() }
            for (c in children) {
                if (c == item.audioPath || fs.isDirectory(c)) continue
                val n = Paths.name(c)
                val rest = when {
                    n.startsWith("$stem.") -> n.removePrefix("$stem.")
                    n.startsWith(stem + "_wav.") -> n.removePrefix(stem + "_wav.")
                    else -> continue
                }
                // "a.b.wav" is another recording, not a file of "a"
                if ('.' in rest || rest.lowercase() in ALL_AUDIO_EXTENSIONS) continue
                out += c
            }
        }
        return out.distinct()
    }

    /** What renaming or removing a recording touches. [problems] not empty: it can't be done as asked. */
    data class FilePlan(val files: List<Pair<String, String>>, val otoEntries: Int, val csvRows: Int, val problems: List<String>)

    private fun otoOf(item: Item): String? = Paths.join(Paths.parent(item.audioPath), "oto.ini").takeIf { fs.exists(it) }

    private fun otoLines(path: String): Pair<List<String>, String> {
        val (text, charset) = decodeGuess(fs.read(path), "Shift_JIS")
        return text.split("\n") to charset
    }

    private fun otoSample(line: String) = line.substringBefore('=', "").trim()

    /** Renaming [item] to [newStem]: every file named after it gets the new name; oto.ini and transcriptions.csv follow. */
    fun planRename(item: Item, newStem: String): FilePlan {
        val stem = Paths.stem(item.audioPath)
        val problems = mutableListOf<String>()
        if (newStem.isBlank() || newStem.any { it in "/\\:*?\"<>|" }) problems += "name"
        val ext = Paths.ext(item.audioPath)
        val files = (listOf(item.audioPath) + companions(item)).map { f ->
            val n = Paths.name(f)
            f to Paths.join(Paths.parent(f), newStem + n.removePrefix(stem).let { if (f == item.audioPath) ".$ext" else it })
        }
        for ((_, to) in files) if (fs.exists(to)) problems += Paths.name(to)
        val wav = Paths.name(item.audioPath)
        val oto = otoOf(item)
        var otoN = 0
        if (oto != null) {
            val (lines, charset) = otoLines(oto)
            otoN = lines.count { otoSample(it).equals(wav, ignoreCase = true) }
            // a name the file's encoding can't hold would be broken there
            val newWav = newStem + "." + ext
            if (otoN > 0 && decodeText(encodeText(newWav, charset), charset) != newWav) problems += "oto.ini ($charset)"
        }
        val csvN = csvRows.entries.filter { (path, rows) -> Paths.parent(path).let { d -> d == Paths.parent(item.audioPath) || d == Paths.parent(Paths.parent(item.audioPath)) } }
            .sumOf { (_, rows) -> rows.count { it.name == stem } }
        return FilePlan(files, otoN, csvN, problems)
    }

    /** Renames as [planRename] says; returns the renamed item (after a [scan]). */
    fun rename(item: Item, newStem: String): Item? {
        val plan = planRename(item, newStem)
        if (plan.problems.isNotEmpty()) throw IllegalStateException(plan.problems.joinToString(", "))
        val stem = Paths.stem(item.audioPath)
        for ((from, to) in plan.files) move(from, to)
        val oldWav = Paths.name(item.audioPath)
        val newWav = newStem + "." + Paths.ext(item.audioPath)
        otoOf(item)?.let { path -> editOto(path) { line -> if (otoSample(line).equals(oldWav, ignoreCase = true)) newWav + line.substring(line.indexOf('=')) else line } }
        editCsvs(item) { row -> if (row == stem) newStem else row }
        val newId = relative(plan.files.first().second)
        moveItemFiles(item.id, newId)
        // labels files shown for comparison that were among the renamed ones are found under their new names
        val moved = plan.files.associate { (from, to) -> storedPath(from) to storedPath(to) }
        updateState { s ->
            val st = s.items[item.id]
            val items = if (st == null) s.items else s.items - item.id + (newId to st)
            s.copy(items = items.mapValues { (_, x) -> if (x.compareFiles.none { it in moved }) x else x.copy(compareFiles = x.compareFiles.map { moved[it] ?: it }) },
                lastItem = if (s.lastItem == item.id) newId else s.lastItem)
        }
        return scan().firstOrNull { it.id == newId }
    }

    /**
     * Moves [item] and its files into .mlabeler/trash/<time>/ (as they lay in the folder) and takes its entries out
     * of oto.ini and transcriptions.csv (whose previous versions go there too). Returns the trash folder.
     */
    fun trash(item: Item): String {
        val dest = Paths.join(Paths.join(metaDir, "trash"), timestamp())
        fun keep(path: String) = Paths.join(dest, relative(path))
        val stem = Paths.stem(item.audioPath)
        val oldWav = Paths.name(item.audioPath)
        otoOf(item)?.let { path ->
            val (lines, _) = otoLines(path)
            if (lines.any { otoSample(it).equals(oldWav, ignoreCase = true) }) {
                copyTo(path, keep(path))
                editOto(path) { line -> if (otoSample(line).equals(oldWav, ignoreCase = true)) null else line }
            }
        }
        editCsvs(item, backup = { copyTo(it, keep(it)) }) { row -> if (row == stem) null else row }
        for (f in listOf(item.audioPath) + companions(item)) {
            copyTo(f, keep(f))
            if (!fs.delete(f)) throw IllegalStateException(Paths.name(f))
        }
        // its snapshots and kept tiers go along (they lay in .mlabeler, so they do there too)
        for (f in itemFiles(item.id)) runCatching { copyTo(f, keep(f)); fs.delete(f) }
        dropIfEmpty(compareDir(item.id))
        updateState { s -> s.copy(items = s.items - item.id) }
        scan()
        return dest
    }

    private fun copyTo(from: String, to: String) { fs.mkdirs(Paths.parent(to)); fs.copy(from, to) }

    /**
     * Files and folders under the root whose names are not in Unicode form C (decomposed, as macOS writes them:
     * "か" + "゛" instead of "が"), deepest first; and the oto.ini files whose text is not.
     */
    fun decomposedNames(): Pair<List<String>, List<String>> {
        val names = mutableListOf<String>()
        val otos = mutableListOf<String>()
        fun walk(dir: String, depth: Int) {
            val children = try { fs.list(dir) } catch (_: Exception) { emptyList() }
            for (c in children) {
                val name = Paths.name(c)
                if (name.startsWith(".")) continue
                if (fs.isDirectory(c)) { if (depth < 6) walk(c, depth + 1) }
                else if (name.equals("oto.ini", ignoreCase = true) || nfc(name).equals("oto.ini", ignoreCase = true)) {
                    val text = runCatching { decodeGuess(fs.read(c), "Shift_JIS").first }.getOrNull()
                    if (text != null && nfc(text) != text) otos += c
                }
                if (nfc(name) != name) names += c
            }
        }
        walk(root, 0)
        return names.sortedByDescending { it.count { ch -> ch == '/' || ch == '\\' } } to otos
    }

    /**
     * Renames the files and folders of [decomposedNames] to form C and writes the oto.ini files in form C (their
     * previous versions go to .mlabeler/backup); marks follow the renamed recordings. Returns the renamed count and
     * the names that could not be renamed.
     */
    fun normalizeNames(): Pair<Int, List<String>> {
        val (names, otos) = decomposedNames()
        val stamp = timestamp()
        for (p in otos) {
            runCatching {
                val (text, cs) = decodeGuess(fs.read(p), "Shift_JIS")
                copyTo(p, Paths.join(Paths.join(Paths.join(metaDir, "backup"), "nfc-$stamp"), relative(p)))
                fs.write(p, encodeText(nfc(text), cs))
            }
        }
        var done = 0
        val failed = mutableListOf<String>()
        for (p in names) {
            val to = Paths.join(Paths.parent(p), nfc(Paths.name(p)))
            // through a temporary name: a file system that ignores the form would see the same name
            val tmp = "$p.nfc-$stamp"
            if (fs.rename(p, tmp) && fs.rename(tmp, to)) done++ else { fs.rename(tmp, p); failed += relative(p) }
        }
        for (k in state.items.keys) if (nfc(k) != k) runCatching { moveItemFiles(k, nfc(k)) }
        updateState { s -> s.copy(items = s.items.mapKeys { (k, _) -> nfc(k) }, lastItem = s.lastItem?.let { nfc(it) }) }
        scan()
        return (done + otos.size) to failed
    }

    /** Moves [path] out of the folder into .mlabeler/backup/[folder]/ (as it lay there); returns where it went. */
    fun moveToBackup(path: String, folder: String): String {
        val to = Paths.join(Paths.join(Paths.join(metaDir, "backup"), folder), relative(path))
        fs.mkdirs(Paths.parent(to))
        move(path, to)
        return to
    }

    /** Copies [path] into .mlabeler/backup/<time>/ (as it lay in the folder) before something overwrites it. */
    fun backupCopy(path: String) {
        runCatching { copyTo(path, Paths.join(Paths.join(Paths.join(metaDir, "backup"), timestamp()), relative(path))) }
    }

    /** A name for a backup folder made now. */
    fun stamp(): String = timestamp()

    private fun move(from: String, to: String) {
        fs.copy(from, to)
        if (!fs.delete(from)) { fs.delete(to); throw IllegalStateException(Paths.name(from)) }
    }

    /** Rewrites oto.ini line by line in its own encoding and line endings; null drops a line. */
    private fun editOto(path: String, change: (String) -> String?) {
        val (lines, charset) = otoLines(path)
        val out = lines.mapNotNull { raw ->
            val cr = raw.endsWith("\r")
            change(raw.removeSuffix("\r"))?.let { if (cr) it + "\r" else it }
        }
        fs.write(path, encodeText(out.joinToString("\n"), charset))
    }

    /** Changes (null: removes) the rows of [item] in the transcriptions.csv files that list it. */
    private fun editCsvs(item: Item, backup: (String) -> Unit = {}, change: (String) -> String?) {
        val dir = Paths.parent(item.audioPath)
        for ((path, lines) in csvLines.toMap()) {
            val d = Paths.parent(path)
            if (d != dir && d != Paths.parent(dir)) continue
            val col = lines.firstOrNull()?.indexOf("name") ?: continue
            if (col < 0) continue
            val stem = Paths.stem(item.audioPath)
            if (lines.drop(1).none { it.getOrNull(col) == stem }) continue
            backup(path)
            val out = listOf(lines.first()) + lines.drop(1).mapNotNull { row ->
                val v = row.getOrNull(col) ?: return@mapNotNull row
                change(v)?.let { nv -> row.toMutableList().also { it[col] = nv } }
            }
            fs.write(path, mlabeler.core.format.Csv.write(out).encodeToByteArray())
        }
    }

    companion object {
        val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = false }
        var timestamp: () -> String = { kotlin.time.Clock.System.now().toEpochMilliseconds().toString() }
    }
}

/** Natural order: "a2" < "a10". */
fun naturalOrder(): Comparator<String> = Comparator { a, b ->
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        val ca = a[i]
        val cb = b[j]
        if (ca.isDigit() && cb.isDigit()) {
            val si = i
            val sj = j
            while (i < a.length && a[i].isDigit()) i++
            while (j < b.length && b[j].isDigit()) j++
            val na = a.substring(si, i).trimStart('0')
            val nb = b.substring(sj, j).trimStart('0')
            if (na.length != nb.length) return@Comparator na.length - nb.length
            val c = na.compareTo(nb)
            if (c != 0) return@Comparator c
        } else {
            if (ca != cb) return@Comparator ca.compareTo(cb)
            i++
            j++
        }
    }
    (a.length - i) - (b.length - j)
}
