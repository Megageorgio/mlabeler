package mlabeler.core

import mlabeler.core.format.DsCsv
import mlabeler.core.format.DsFile
import mlabeler.core.format.HtkLab
import mlabeler.core.format.LabelFormat
import mlabeler.core.format.SegFile
import mlabeler.core.format.TextGridFormat
import mlabeler.core.io.CompareSnapshot
import mlabeler.core.io.FileSystem
import mlabeler.core.io.Workspace
import mlabeler.core.io.WorkspaceState
import mlabeler.core.model.IntervalTier
import mlabeler.core.model.LabelDoc
import mlabeler.core.model.name
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A folder tree in memory. */
private class LayersFs : FileSystem {
    val files = mutableMapOf<String, ByteArray>()
    override fun exists(path: String) = path in files || isDirectory(path)
    override fun isDirectory(path: String) = files.keys.any { it.startsWith("$path/") }
    override fun list(path: String) = files.keys.filter { it.startsWith("$path/") }
        .map { path + "/" + it.removePrefix("$path/").substringBefore('/') }.distinct()
    override fun read(path: String) = files[path] ?: throw IllegalStateException(path)
    override fun write(path: String, bytes: ByteArray) { files[path] = bytes }
    override fun mkdirs(path: String) {}
    override fun size(path: String) = (files[path]?.size ?: 0).toLong()
    override fun lastModified(path: String) = 0L
    override fun delete(path: String) = files.remove(path) != null
    fun put(path: String, text: String) = write(path, text.encodeToByteArray())
    fun text(path: String) = files.getValue(path).decodeToString()
}

class LayersStoreTest {
    private fun tier(name: String, vararg parts: Pair<Double, String>, end: Double = 1.0): IntervalTier =
        IntervalTier(name, parts.map { it.first } + end, parts.map { it.second })

    private val doc = LabelDoc(listOf(tier("phones", 0.0 to "a", 0.5 to "b")))

    private fun phones(d: LabelDoc) = (d.tiers[d.phonemeTierIndex()] as IntervalTier).texts.filter { it.isNotEmpty() }

    @Test
    fun readsLabelsFilesOfEveryFormat() {
        val fs = LayersFs()
        val ws = Workspace("/p", fs)
        fs.put("/x/a.TextGrid", TextGridFormat.write(doc, 1.0))
        fs.put("/x/a.lab", HtkLab.write(doc))
        fs.put("/x/a.txt", "0\t0.5\ta\n0.5\t1\tb\n")
        fs.put("/x/a.ds", DsFile.write(doc))
        fs.put("/x/a.seg", SegFile.write(doc))
        fs.put("/x/a.inf", "4410 44100 8820 30000 220.0 100 200")
        fs.put("/x/transcriptions.csv", DsCsv.write(listOf(DsCsv.Row("z", LabelDoc(listOf(tier("phones", 0.0 to "z")))), DsCsv.Row("a", doc))))
        for (ext in listOf("TextGrid", "lab", "txt", "ds", "seg")) {
            assertEquals(listOf("a", "b"), phones(ws.readLabelsFile("/x/a.$ext", 1.0)), ext)
        }
        assertEquals(listOf("a", "b"), phones(ws.readLabelsFile("/x/transcriptions.csv", 1.0, "a")), "csv row by name")
        val inf = ws.readLabelsFile("/x/a.inf", 1.0)
        assertEquals(listOf("consonant", "vowel", "decay"), (inf.tiers.single() as IntervalTier).texts.filter { it.isNotEmpty() })
        // every tier ends with the recording
        assertTrue(ws.readLabelsFile("/x/a.txt", 2.0).intervalTiers.all { it.end == 2.0 })
        // not labels at all
        fs.put("/x/b.txt", "just some words\n")
        fs.put("/x/b.lab", "a\nb\n")
        assertFailsWith<Exception> { ws.readLabelsFile("/x/b.txt", 1.0) }
        assertFailsWith<Exception> { ws.readLabelsFile("/x/b.lab", 1.0) }
        assertFailsWith<Exception> { ws.readLabelsFile("/x/a.wav", 1.0) }
        // a comparison folder now finds these formats too
        fs.files.remove("/x/a.TextGrid"); fs.files.remove("/x/a.lab"); fs.files.remove("/x/a.txt")
        assertEquals(listOf("a", "b"), phones(ws.readLabelsIn("/x", "a", 1.0)!!))
        assertNull(ws.readLabelsIn("/x", "b", 1.0))
    }

    @Test
    fun oldStateFileIsRead() {
        val fs = LayersFs()
        fs.put("/p/.mlabeler/workspace.json", """{"items":{"a.wav":{"marks":{"done":true},"workMs":5}},"lastItem":"a.wav","compareFolders":["/other"],"somethingNew":1}""")
        val ws = Workspace("/p", fs)
        assertEquals(listOf("/other"), ws.state.compareFolders)
        assertTrue(ws.itemState("a.wav").marks.done)
        assertTrue(ws.itemState("a.wav").compareFiles.isEmpty() && ws.itemState("a.wav").snapshots.isEmpty() && ws.itemState("a.wav").tierInFile == -1)
        ws.updateItem("a.wav") { it.copy(compareFiles = listOf("x/a.TextGrid"), hiddenTiers = listOf("words")) }
        val text = fs.text("/p/.mlabeler/workspace.json")
        // what earlier versions read is still written as it was
        assertTrue("\"compareFolders\"" in text && "\"/other\"" in text)
        val again = Json.decode(text)
        assertEquals(listOf("x/a.TextGrid"), again.items.getValue("a.wav").compareFiles)
        assertEquals(listOf("words"), Workspace("/p", fs).itemState("a.wav").hiddenTiers)
    }

    private object Json {
        fun decode(text: String) = Workspace.json.decodeFromString(WorkspaceState.serializer(), text)
    }

    @Test
    fun labHoldsOneTierAndTheOthersAreKeptInMlabeler() {
        val fs = LayersFs()
        fs.put("/p/a.wav", "RIFF")
        fs.put("/p/a.lab", HtkLab.write(doc))
        val ws = Workspace("/p", fs)
        val a = ws.scan().single()
        assertEquals(LabelFormat.Lab, a.labelFormat)
        val words = tier("words", 0.0 to "ab")
        val two = LabelDoc(listOf(words, tier("phones", 0.0 to "a", 0.4 to "c")))
        ws.writeLabels(a, two, 1.0)
        // the .lab is as it always was: the phonemes alone
        assertEquals(HtkLab.write(two), fs.text("/p/a.lab"))
        assertTrue("/p/.mlabeler/tiers/a.wav.TextGrid" in fs.files)
        assertEquals(1, ws.itemState("a.wav").tierInFile)
        val back = Workspace("/p", fs).let { w -> w.readLabels(w.scan().single(), 1.0) }
        assertEquals(listOf("words", "phones"), back.tiers.map { it.name })
        assertEquals("ab", (back.tiers[0] as IntervalTier).texts[0])
        assertEquals(listOf("a", "c"), phones(back))
        // the .lab changed by another program: its tier comes from it, the others from .mlabeler
        fs.put("/p/a.lab", HtkLab.write(LabelDoc(listOf(tier("phones", 0.0 to "x", 0.7 to "y")))))
        val outside = ws.readLabels(a, 1.0)
        assertEquals(listOf("words", "phones"), outside.tiers.map { it.name })
        assertEquals(listOf("x", "y"), phones(outside))
        // down to one tier: nothing is kept any more
        ws.writeLabels(a, LabelDoc(listOf(two.tiers[1])), 1.0)
        assertFalse("/p/.mlabeler/tiers/a.wav.TextGrid" in fs.files)
        assertEquals(listOf("phones"), ws.readLabels(a, 1.0).tiers.map { it.name })
        // a TextGrid holds them all itself
        ws.writeLabels(a, two, 1.0, LabelFormat.TextGrid)
        assertFalse("/p/.mlabeler/tiers/a.wav.TextGrid" in fs.files)
    }

    @Test
    fun snapshotsAndKeptTiersFollowTheRecording() {
        val fs = LayersFs()
        fs.put("/p/a.wav", "RIFF")
        fs.put("/p/a.lab", HtkLab.write(doc))
        fs.put("/p/ref/a.TextGrid", TextGridFormat.write(doc, 1.0))
        val ws = Workspace("/p", fs)
        val a = ws.scan().single()
        ws.writeLabels(a, LabelDoc(listOf(tier("words", 0.0 to "ab"), doc.tiers[0])), 1.0)
        val s = ws.writeSnapshot("a.wav", "words", LabelDoc(listOf(tier("words", 0.0 to "ab"))))
        assertEquals(CompareSnapshot("words.TextGrid", "words"), s)
        assertEquals("words (2).TextGrid", ws.writeSnapshot("a.wav", "words", doc).file, "a free name")
        fs.files.remove("/p/.mlabeler/compare/a.wav/words (2).TextGrid")
        assertEquals("ref/a.TextGrid", ws.storedPath("/p/ref/a.TextGrid"))
        assertEquals("/p/ref/a.TextGrid", ws.resolvePath("ref/a.TextGrid"))
        assertEquals("/elsewhere/a.lab", ws.storedPath("/elsewhere/a.lab"))
        ws.updateItem("a.wav") { it.copy(snapshots = listOf(s), compareFiles = listOf("ref/a.TextGrid", "a.lab")) }
        val b = ws.rename(a, "b")!!
        assertEquals("b.wav", b.id)
        val st = ws.itemState("b.wav")
        assertEquals(listOf(s), st.snapshots)
        assertEquals(listOf("ref/a.TextGrid", "b.lab"), st.compareFiles, "a file renamed along is found under its new name")
        assertEquals(listOf("ab"), (ws.readSnapshot("b.wav", s)!!.tiers.single() as IntervalTier).texts.filter { it.isNotEmpty() })
        assertNull(ws.readSnapshot("a.wav", s))
        assertTrue("/p/.mlabeler/tiers/b.wav.TextGrid" in fs.files && "/p/.mlabeler/tiers/a.wav.TextGrid" !in fs.files)
        assertEquals(listOf("words", "phones"), ws.readLabels(b, 1.0).tiers.map { it.name })
        // into the trash, all of it
        Workspace.timestamp = { "T" }
        ws.trash(b)
        assertTrue(fs.files.keys.none { it.startsWith("/p/.mlabeler/compare/") || it.startsWith("/p/.mlabeler/tiers/") })
        assertNotNull(fs.files["/p/.mlabeler/trash/T/.mlabeler/compare/b.wav/words.TextGrid"])
    }
}
