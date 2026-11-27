package mlabeler.app

import kotlinx.coroutines.*
import mlabeler.app.state.AppState
import mlabeler.app.state.EditorState
import mlabeler.app.state.EditorState.RefKind
import mlabeler.core.audio.Audio
import mlabeler.core.audio.Wav
import mlabeler.core.format.TextGridFormat
import mlabeler.core.io.Workspace
import mlabeler.core.model.IntervalTier
import mlabeler.core.model.LabelDoc
import mlabeler.core.model.name
import java.io.File
import java.nio.file.Files
import kotlin.test.*

/**
 * Tiers and comparisons (W-LAYERS-B): a labels file is compared with one recording only, a tier goes to the
 * comparison and back as undoable steps, everything is kept in .mlabeler (a new editor, a reopened folder and a
 * renamed recording find it), and a hidden tier stays hidden and is passed by.
 */
class LayersCompareTest {
    private fun doc() = LabelDoc(listOf(
        IntervalTier("phones", listOf(0.0, 0.5, 1.0), listOf("a", "SP")),
        IntervalTier("words", listOf(0.0, 1.0), listOf("w")),
        IntervalTier("notes", listOf(0.0, 0.3, 1.0), listOf("x", "y")),
    ))

    private fun other() = LabelDoc(listOf(IntervalTier("phones", listOf(0.0, 0.4, 1.0), listOf("o", "SP"))))

    /** A folder with a.wav and b.wav (a with three tiers in a.TextGrid) and other.TextGrid; [body] gets a new editor of it. */
    private fun withFolder(body: suspend (File, AppState, suspend () -> EditorState) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("mlabeler-layers-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        try {
            root.resolve("a.wav").writeBytes(Wav.encode16(Audio(8000, FloatArray(8000))))
            root.resolve("b.wav").writeBytes(Wav.encode16(Audio(8000, FloatArray(8800))))
            root.resolve("a.TextGrid").writeText(TextGridFormat.write(doc(), 1.0))
            root.resolve("other.TextGrid").writeText(TextGridFormat.write(other(), 1.0))
            val app = withContext(Dispatchers.Main) { AppState(scope) }
            val open: suspend () -> EditorState = {
                val ed = withContext(Dispatchers.Main) { EditorState(Workspace(root.path), app, scope).also { it.scan() } }
                withTimeout(20000) { while (withContext(Dispatchers.Main) { ed.loading || ed.doc == null }) delay(10) }
                openAndWait(ed, "a.wav")
                ed
            }
            body(root, app, open)
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    private suspend fun openAndWait(ed: EditorState, id: String) {
        withContext(Dispatchers.Main) { ed.open(ed.items.indexOfFirst { it.id == id }) }
        withTimeout(20000) { while (withContext(Dispatchers.Main) { ed.loading || ed.item?.id != id || ed.doc == null }) delay(10) }
    }

    private suspend fun waitLoaded(ed: EditorState) =
        withTimeout(20000) { while (withContext(Dispatchers.Main) { ed.loading || ed.doc == null }) delay(10) }

    private fun tierNames(ed: EditorState) = ed.doc!!.tiers.map { it.name }
    private fun refs(ed: EditorState) = ed.references.map { it.kind to it.name }

    @Test fun aLabelsFileIsComparedWithTheOpenRecordingOnly() = withFolder { root, _, open ->
        val ed = open()
        withContext(Dispatchers.Main) {
            assertTrue(ed.addCompareFile(root.resolve("other.TextGrid").path))
            assertEquals(listOf(RefKind.File to "other.TextGrid"), refs(ed))
            assertEquals(listOf("other.TextGrid"), ed.workspace.itemState("a.wav").compareFiles, "kept inside the folder by a relative path")
            assertTrue(ed.workspace.itemState("b.wav").compareFiles.isEmpty())
        }
        openAndWait(ed, "b.wav")
        withContext(Dispatchers.Main) { assertTrue(ed.references.isEmpty(), "the file was compared with another recording too") }
        openAndWait(ed, "a.wav")
        withContext(Dispatchers.Main) {
            assertEquals(listOf(RefKind.File to "other.TextGrid"), refs(ed))
            // a file that is not labels is refused with a message
            root.resolve("junk.txt").writeText("not labels at all")
            assertFalse(ed.addCompareFile(root.resolve("junk.txt").path))
            assertEquals(1, ed.references.size)
        }
    }

    @Test fun aTierGoesToTheComparisonAndBackWithUndoAndRedo() = withFolder { root, _, open ->
        val ed = open()
        withContext(Dispatchers.Main) {
            ed.activeTier = 1
            assertTrue(ed.tierToReference(1))
            assertEquals(listOf("phones", "notes"), tierNames(ed))
            assertEquals(listOf(RefKind.Snapshot to "words"), refs(ed))
            assertTrue(root.resolve(".mlabeler/compare/a.wav/words.TextGrid").isFile, "the snapshot is not kept in .mlabeler")
            assertTrue(ed.canUndo)

            assertTrue(ed.referenceToTier(ed.references.single()))
            assertEquals(listOf("phones", "notes", "words"), tierNames(ed))
            assertEquals(2, ed.activeTier, "the new tier is not the active one")
            assertTrue(ed.references.isEmpty(), "the snapshot stayed in the comparison")
            assertFalse(root.resolve(".mlabeler/compare/a.wav/words.TextGrid").exists())

            ed.undo()
            assertEquals(listOf("phones", "notes"), tierNames(ed))
            assertEquals(listOf(RefKind.Snapshot to "words"), refs(ed))
            assertTrue(root.resolve(".mlabeler/compare/a.wav/words.TextGrid").isFile, "undo did not bring the snapshot file back")
            ed.undo()
            assertEquals(listOf("phones", "words", "notes"), tierNames(ed))
            assertTrue(ed.references.isEmpty())
            ed.redo()
            assertEquals(listOf("phones", "notes"), tierNames(ed))
            assertEquals(listOf(RefKind.Snapshot to "words"), refs(ed))
            ed.redo()
            assertEquals(listOf("phones", "notes", "words"), tierNames(ed))
            assertTrue(ed.references.isEmpty())

            // a label edit after it: Ctrl+Z takes it back first, then the move
            ed.updateDoc { d -> d.copy(tiers = d.tiers.dropLast(1)) }
            ed.undo()
            assertEquals(listOf("phones", "notes", "words"), tierNames(ed))
            ed.undo()
            assertEquals(listOf("phones", "notes"), tierNames(ed))
            assertEquals(listOf(RefKind.Snapshot to "words"), refs(ed))

            // a file made a tier: named after the file when the name is taken, and no longer compared
            assertTrue(ed.addCompareFile(root.resolve("other.TextGrid").path))
            val file = ed.references.first { it.kind == RefKind.File }
            assertTrue(ed.referenceToTier(file))
            assertEquals("phones (other.TextGrid)", tierNames(ed).last())
            assertTrue(ed.workspace.itemState("a.wav").compareFiles.isEmpty())
            ed.undo()
            assertEquals(listOf("other.TextGrid"), ed.workspace.itemState("a.wav").compareFiles)
            assertEquals(listOf("phones", "notes"), tierNames(ed))
            ed.undo()
            assertTrue(ed.workspace.itemState("a.wav").compareFiles.isEmpty(), "adding the file was not an undo step")
        }
    }

    @Test fun aFolderMadeATierLeavesTheComparisonOfThisRecordingOnly() = withFolder { root, _, open ->
        val ed = open()
        val dir = root.resolve("cmp").also { it.mkdirs() }
        dir.resolve("a.TextGrid").writeText(TextGridFormat.write(other(), 1.0))
        dir.resolve("b.TextGrid").writeText(TextGridFormat.write(other(), 1.1))
        withContext(Dispatchers.Main) {
            ed.addCompareFolder(dir.path)
            val r = ed.references.single()
            assertEquals(RefKind.Folder, r.kind)
            assertTrue(ed.referenceToTier(r))
            assertEquals("phones (cmp)", tierNames(ed).last())
            assertTrue(ed.references.isEmpty())
            assertEquals(listOf(dir.path), ed.workspace.state.compareFolders, "the folder left every recording")
        }
        openAndWait(ed, "b.wav")
        withContext(Dispatchers.Main) { assertEquals(listOf(RefKind.Folder to "cmp"), refs(ed), "b no longer sees the folder") }
    }

    @Test fun theComparisonAndHiddenThingsOutliveTheEditorAndTheFolder() = withFolder { root, _, open ->
        val ed = open()
        withContext(Dispatchers.Main) {
            assertTrue(ed.addCompareFile(root.resolve("other.TextGrid").path))
            assertTrue(ed.tierToReference(2))
            val conf = LabelDoc(listOf(IntervalTier("phones", listOf(0.0, 0.2, 0.6, 1.0), listOf("a", "b", "c"), listOf(0.9f, 0.5f, 0.1f))))
            ed.addModelResult("a.wav", EditorState.Reference("model X", "", conf, 0.2 to 0.6))
            ed.setHidden(ed.references.first { it.kind == RefKind.File }, true)
            ed.setTierHidden(1, true)
            assertTrue(ed.save())
        }
        // a new editor of the same folder, as after a restart
        val again = open()
        withContext(Dispatchers.Main) {
            assertEquals(listOf("phones", "words"), tierNames(again))
            assertEquals(listOf(RefKind.File to "other.TextGrid", RefKind.Snapshot to "notes", RefKind.Model to "model X"), refs(again))
            val m = again.references.last()
            assertEquals(0.2 to 0.6, m.range, "the part of the model's result was lost")
            assertTrue(again.isHidden(again.references.first()), "the hidden file is shown again")
            assertFalse(again.isHidden(again.references[1]))
            assertEquals(setOf("words"), again.hiddenTiers)
            assertEquals(listOf(1), again.hiddenTierIndices)
        }
        // the folder itself is kept: .mlabeler/workspace.json
        val state = root.resolve(".mlabeler").listFiles()!!.map { it.name }
        assertTrue("compare" in state, "no compare folder in .mlabeler: $state")
    }

    @Test fun aLabFileKeepsOneTierAndTheOthersComeBackFromMlabeler() = withFolder { root, _, open ->
        root.resolve("a.TextGrid").delete()
        root.resolve("a.lab").writeText(mlabeler.core.format.HtkLab.write(LabelDoc(listOf(doc().tiers[0]))))
        val ed = open()
        withContext(Dispatchers.Main) {
            assertEquals(1, ed.doc!!.tiers.size)
            assertTrue(ed.addCompareFile(root.resolve("other.TextGrid").path))
            assertTrue(ed.referenceToTier(ed.references.single()))
            assertEquals(2, ed.doc!!.tiers.size)
            assertTrue(ed.save())
        }
        assertTrue(root.resolve("a.lab").isFile)
        assertFalse(root.resolve("a.TextGrid").exists(), "the .lab was turned into a TextGrid")
        assertTrue(root.resolve(".mlabeler/tiers/a.wav.TextGrid").isFile, "the other tier is not kept in .mlabeler")
        val again = open()
        withContext(Dispatchers.Main) {
            assertEquals(2, again.doc!!.tiers.size, "the kept tier did not come back")
            assertEquals("phones (other.TextGrid)", again.doc!!.tiers[1].name)
        }
    }

    @Test fun renamingTheRecordingTakesItsComparisonsAlong() = withFolder { root, _, open ->
        val ed = open()
        withContext(Dispatchers.Main) {
            assertTrue(ed.addCompareFile(root.resolve("other.TextGrid").path))
            assertTrue(ed.tierToReference(2))
            ed.setTierHidden(1, true)
            ed.setHidden(ed.references.first { it.kind == RefKind.Snapshot }, true)
            ed.renameFile(ed.index, "c")
        }
        waitLoaded(ed)
        withContext(Dispatchers.Main) {
            assertEquals("c.wav", ed.item!!.id)
            assertEquals(listOf(RefKind.File to "other.TextGrid", RefKind.Snapshot to "notes"), refs(ed))
            assertTrue(ed.isHidden(ed.references[1]), "the hidden mark stayed with the old name")
            assertEquals(setOf("words"), ed.hiddenTiers)
            assertTrue(root.resolve(".mlabeler/compare/c.wav/notes.TextGrid").isFile)
            assertFalse(root.resolve(".mlabeler/compare/a.wav").exists(), "the old snapshots stayed behind")
            assertNull(ed.workspace.state.items["a.wav"]?.compareFiles?.takeIf { it.isNotEmpty() })
        }
    }

    @Test fun aHiddenTierStaysHiddenAndIsPassedBy() = withFolder { _, _, open ->
        val ed = open()
        withContext(Dispatchers.Main) {
            ed.activeTier = 0
            ed.setTierHidden(1, true)
            assertEquals(listOf(1), ed.hiddenTierIndices)
            ed.stepTier(1)
            assertEquals(2, ed.activeTier, "moving down did not pass the hidden tier by")
            ed.stepTier(-1)
            assertEquals(0, ed.activeTier, "moving up did not pass the hidden tier by")
            // hiding the active tier moves it to a shown one
            ed.activeTier = 2
            ed.setTierHidden(2, true)
            assertEquals(0, ed.activeTier)
            // the last shown tier can't be hidden
            ed.setTierHidden(0, true)
            assertEquals(listOf(1, 2), ed.hiddenTierIndices)
            assertFalse(ed.isTierHidden(0))
            // a renamed tier stays hidden
            ed.updateDoc { d -> d.replace(1, (d.tiers[1] as IntervalTier).copy(name = "words2")) }
            ed.renameHiddenTier("words", "words2")
            assertEquals(listOf(1, 2), ed.hiddenTierIndices)
            ed.setTierHidden(2, false)
            assertTrue(ed.save())
        }
        val again = open()
        withContext(Dispatchers.Main) {
            assertEquals(setOf("words2"), again.hiddenTiers)
            assertEquals(listOf(1), again.hiddenTierIndices)
            assertNotEquals(1, again.activeTier)
        }
    }

    @Test fun aRemovedTierComesBackFromItsMessage() = withFolder { _, app, open ->
        val ed = open()
        withContext(Dispatchers.Main) {
            ed.removeTier(1)
            assertEquals(listOf("phones", "notes"), tierNames(ed))
            assertNotNull(app.message?.action, "no button to bring it back")
            app.messageAction()
            assertEquals(listOf("phones", "words", "notes"), tierNames(ed))
            ed.removeTier(1)
            ed.undo()
            assertEquals(listOf("phones", "words", "notes"), tierNames(ed))
        }
    }
}
