package mlabeler.app.state

import kotlinx.serialization.Serializable
import mlabeler.core.check.Problem
import mlabeler.core.io.FileSystem
import mlabeler.core.io.Paths
import mlabeler.core.io.Workspace
import mlabeler.core.model.IntervalTier
import mlabeler.core.model.LabelDoc
import mlabeler.core.model.name

/** Problems the user skipped ("Skip this check"), per recording (its id in the folder): keys of [ProblemSkips.key]. */
@Serializable
data class SkippedProblems(val items: Map<String, Set<String>> = emptyMap())

/**
 * Skipped problems of one folder, kept in .mlabeler/skipped-checks.json, so they stay skipped after a restart and
 * travel with the folder. A problem is known by its kind, the lane's name, the start time and text of its interval
 * (and the message of an own check): not by the interval's number, which changes when a boundary is added or
 * removed before it. When the interval itself changes (moved start, new name) the problem comes back.
 */
class ProblemSkips(private val fs: FileSystem, metaDir: String) {
    private val path = Paths.join(metaDir, FILE)
    private val dir = metaDir

    var data: SkippedProblems = load()
        private set

    private fun load(): SkippedProblems = try {
        if (fs.exists(path)) Workspace.json.decodeFromString(SkippedProblems.serializer(), fs.read(path).decodeToString()) else SkippedProblems()
    } catch (_: Exception) {
        SkippedProblems()
    }

    private fun save() {
        try {
            if (data.items.isEmpty()) { if (fs.exists(path)) fs.delete(path); return }
            fs.mkdirs(dir)
            fs.write(path, Workspace.json.encodeToString(SkippedProblems.serializer(), data).encodeToByteArray())
        } catch (_: Exception) {
            // a read-only folder: skipped for this session only
        }
    }

    fun of(item: String): Set<String> = data.items[item].orEmpty()

    /** How many problems are skipped in the whole folder. */
    fun count(): Int = data.items.values.sumOf { it.size }

    fun add(item: String, key: String) {
        data = data.copy(items = data.items + (item to (of(item) + key)))
        save()
    }

    /** Brings back the skipped problems of [item]; null = of every recording. */
    fun clear(item: String?) {
        data = if (item == null) SkippedProblems() else data.copy(items = data.items - item)
        save()
    }

    companion object {
        const val FILE = "skipped-checks.json"

        /** What identifies [p] in [doc] (null when its interval is gone). */
        fun key(doc: LabelDoc, p: Problem): String? {
            val t = doc.tiers.getOrNull(p.ref.tier) as? IntervalTier ?: return null
            val i = p.ref.index
            if (i !in 0 until t.size) return null
            val ms = kotlin.math.round(t.startOf(i) * 1000).toLong()
            // the detail of a built-in check is a measure (length, confidence) that moves with the boundaries; an own
            // check's is its message, which tells two checks on one interval apart
            val detail = if (p.kind == Problem.Kind.Script) p.detail else ""
            return listOf(p.kind.name, t.name, ms.toString(), t.texts[i], detail).joinToString("\u001f")
        }
    }
}
