package mlabeler.app

import kotlinx.coroutines.*
import mlabeler.app.state.AppState
import mlabeler.app.state.EditorState
import mlabeler.core.audio.Audio
import mlabeler.core.audio.Wav
import mlabeler.core.io.*
import mlabeler.core.model.IntervalTier
import mlabeler.core.model.LabelDoc
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.test.*

/**
 * A recording renamed, moved or deleted by another program (Explorer) while it has unsaved labels: rescan follows
 * it to its new name when it can tell which one it is (same size and time), and otherwise writes the labels to
 * .mlabeler/recovered; saving everything (closing the folder) is never held up by "Recording is missing".
 */
class VanishedRecordingTest {
    private fun doc(text: String) = LabelDoc(listOf(IntervalTier("phones", listOf(0.0, 0.5, 1.0), listOf(text, "SP"))))

    private fun texts(ed: EditorState) = (ed.doc!!.tiers[0] as IntervalTier).texts

    /** A folder with a.wav, b.wav (and their .lab), open in an editor that keeps edits on switching. */
    private fun withFolder(names: List<String> = listOf("a", "b"), body: suspend (File, AppState, EditorState) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("mlabeler-vanish-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        var app: AppState? = null
        var was = true
        try {
            for ((k, name) in names.withIndex()) {
                // different lengths: each recording has its own size
                root.resolve("$name.wav").writeBytes(Wav.encode16(Audio(8000, FloatArray(8000 + 800 * k))))
                root.resolve("$name.lab").writeText(mlabeler.core.format.HtkLab.write(doc(name)))
            }
            val a = withContext(Dispatchers.Main) { AppState(scope) }
            app = a
            // changes stay in memory when another file is opened (the setting goes back when the test ends)
            withContext(Dispatchers.Main) {
                was = a.settings.edit.saveOnSwitch
                a.update { it.copy(edit = it.edit.copy(saveOnSwitch = false)) }
            }
            val ed = withContext(Dispatchers.Main) { EditorState(Workspace(root.path), a, scope).also { it.scan() } }
            withTimeout(20000) { while (withContext(Dispatchers.Main) { ed.loading || ed.doc == null }) delay(10) }
            body(root, a, ed)
        } finally {
            app?.let { a ->
                withContext(Dispatchers.Main) {
                    a.update { it.copy(edit = it.edit.copy(saveOnSwitch = was)) }
                    a.flushSettings()
                }
            }
            scope.cancel()
            root.deleteRecursively()
        }
    }

    private suspend fun openAndWait(ed: EditorState, id: String) {
        withContext(Dispatchers.Main) { ed.open(ed.items.indexOfFirst { it.id == id }) }
        withTimeout(20000) { while (withContext(Dispatchers.Main) { ed.loading || ed.item?.id != id || ed.doc == null }) delay(10) }
    }

    private fun move(from: File, to: File) {
        to.parentFile.mkdirs()
        // a rename keeps the size and the time, as Explorer does
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    @Test fun aClosedRecordingMovedToASubfolderTakesItsUnsavedLabelsAlong() = withFolder { root, _, ed ->
        withContext(Dispatchers.Main) { ed.updateDoc { doc("changed") } }
        openAndWait(ed, "b.wav")
        assertTrue(withContext(Dispatchers.Main) { ed.histories["a.wav"]?.dirty == true }, "a's change was not kept in memory")

        move(root.resolve("a.wav"), root.resolve("sub/a.wav"))
        withContext(Dispatchers.Main) {
            ed.rescan()
            assertEquals(null, ed.histories["a.wav"])
            assertTrue(ed.histories["sub/a.wav"]?.dirty == true, "the unsaved labels did not follow the recording")
            assertEquals("b.wav", ed.item?.id, "the open file changed")
            assertTrue(ed.savePendingChanges())
        }
        val written = root.resolve("sub").listFiles()!!.filter { it.name.startsWith("a.") && it.extension != "wav" }
        assertTrue(written.any { it.readText().contains("changed") }, "the labels were not written next to sub/a.wav: $written")
        assertFalse(root.resolve(".mlabeler/recovered").exists(), "nothing had to be recovered")
    }

    @Test fun theOpenRecordingRenamedStaysOpenUnderItsNewName() = withFolder { root, app, ed ->
        withContext(Dispatchers.Main) { ed.updateDoc { doc("changed") } }
        move(root.resolve("a.wav"), root.resolve("c.wav"))
        withContext(Dispatchers.Main) {
            ed.rescan()
            assertEquals("c.wav", ed.item?.id, "the renamed recording is not the open one")
            assertTrue(ed.labelsDirty, "the unsaved change of the open file was lost")
            assertEquals("changed", texts(ed)[0])
            assertTrue(ed.histories["c.wav"]?.dirty == true)
            assertNotNull(app.message, "nothing said that the labels followed the recording")
            assertTrue(ed.savePendingChanges())
        }
        val written = root.listFiles()!!.filter { it.name.startsWith("c.") && it.extension != "wav" }
        assertTrue(written.any { it.readText().contains("changed") }, "the labels were not written for c.wav: $written")
        // undo still works on the renamed file
        withContext(Dispatchers.Main) {
            ed.undo()
            assertEquals("a", texts(ed)[0])
        }
    }

    @Test fun aDeletedRecordingLeavesItsUnsavedLabelsInRecovered() = withFolder { root, app, ed ->
        withContext(Dispatchers.Main) { ed.updateDoc { doc("changed") } }
        openAndWait(ed, "b.wav")
        assertTrue(root.resolve("a.wav").delete())
        withContext(Dispatchers.Main) {
            app.dismissMessage()
            ed.rescan()
            assertEquals(null, ed.histories["a.wav"])
            assertTrue(app.message?.error == true, "nothing said where the labels went")
            assertTrue(app.message!!.text.contains("recovered"), app.message!!.text)
            assertTrue(ed.savePendingChanges())
        }
        val kept = root.resolve(".mlabeler/recovered/a.TextGrid")
        assertTrue(kept.isFile, "no recovered labels")
        assertTrue(kept.readText().contains("changed"))
    }

    @Test fun twoRecordingsThatCouldBeItAreNotGuessed() = withFolder { root, app, ed ->
        withContext(Dispatchers.Main) { ed.updateDoc { doc("changed") } }
        openAndWait(ed, "b.wav")
        val time = root.resolve("a.wav").lastModified()
        move(root.resolve("a.wav"), root.resolve("x/a.wav"))
        root.resolve("x/a.wav").copyTo(root.resolve("y/a.wav"))
        root.resolve("y/a.wav").setLastModified(time)
        withContext(Dispatchers.Main) {
            ed.rescan()
            assertEquals(null, ed.histories["x/a.wav"])
            assertEquals(null, ed.histories["y/a.wav"])
            assertTrue(app.message?.error == true)
            assertTrue(ed.savePendingChanges())
        }
        assertTrue(root.resolve(".mlabeler/recovered/a.TextGrid").readText().contains("changed"))
    }

    @Test fun savingEverythingIsNotHeldUpByARecordingThatIsGone() = withFolder { root, app, ed ->
        withContext(Dispatchers.Main) { ed.updateDoc { doc("changed") } }
        openAndWait(ed, "b.wav")
        // gone without a rescan (the folder closes before the watch saw it)
        assertTrue(root.resolve("a.wav").delete())
        withContext(Dispatchers.Main) {
            ed.items = ed.items.filter { it.id != "a.wav" }
            assertTrue(ed.savePendingChanges(), "closing was held up")
            assertTrue(ed.histories.values.none { it.dirty })
            assertTrue(app.message?.error == true)
        }
        assertTrue(root.resolve(".mlabeler/recovered/a.TextGrid").readText().contains("changed"))
    }

    @Test fun theOpenRecordingDeletedKeepsItsUnsavedLabels() = withFolder { root, _, ed ->
        withContext(Dispatchers.Main) { ed.updateDoc { doc("changed") } }
        assertTrue(root.resolve("a.wav").delete())
        withContext(Dispatchers.Main) { ed.rescan() }
        withTimeout(20000) { while (withContext(Dispatchers.Main) { ed.loading || ed.item?.id != "b.wav" }) delay(10) }
        withContext(Dispatchers.Main) { assertFalse(ed.labelsDirty) }
        assertTrue(root.resolve(".mlabeler/recovered/a.TextGrid").readText().contains("changed"))
    }
}
