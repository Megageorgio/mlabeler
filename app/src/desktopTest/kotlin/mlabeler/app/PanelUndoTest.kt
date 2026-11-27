package mlabeler.app

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.*
import mlabeler.app.state.AppState
import mlabeler.app.state.EditorState
import mlabeler.app.ui.Field
import mlabeler.app.ui.LocalFieldUndo
import mlabeler.app.ui.TextFocus
import mlabeler.app.ui.fieldUndoFor
import mlabeler.core.audio.Audio
import mlabeler.core.audio.Wav
import mlabeler.core.edit.Edits
import mlabeler.core.model.IntervalTier
import mlabeler.core.model.LabelDoc
import mlabeler.core.model.name
import java.io.File
import java.nio.file.Files
import kotlin.test.*

/**
 * Removing a tier (or a comparison) from the side panels can be taken back: Ctrl+Z undoes a removed tier even
 * when the keyboard was left in a text field of a panel, and a removed comparison comes back from its message.
 */
class PanelUndoTest {
    private fun doc() = LabelDoc(listOf(
        IntervalTier("phones", listOf(0.0, 0.5, 1.0), listOf("a", "SP")),
        IntervalTier("words", listOf(0.0, 1.0), listOf("w")),
    ))

    private fun withFolder(body: suspend (File, AppState, EditorState) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("mlabeler-panelundo-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        try {
            root.resolve("a.wav").writeBytes(Wav.encode16(Audio(8000, FloatArray(8000))))
            root.resolve("a.TextGrid").writeText(mlabeler.core.format.TextGridFormat.write(doc(), 1.0))
            val app = withContext(Dispatchers.Main) { AppState(scope) }
            val ed = withContext(Dispatchers.Main) { EditorState(mlabeler.core.io.Workspace(root.path), app, scope).also { it.scan() } }
            withTimeout(20000) { while (withContext(Dispatchers.Main) { ed.loading || ed.doc == null }) delay(10) }
            body(root, app, ed)
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    private fun tierNames(ed: EditorState) = ed.doc!!.tiers.map { it.name }

    @Test fun aRemovedTierComesBackWithUndo() = withFolder { _, _, ed ->
        withContext(Dispatchers.Main) {
            assertEquals(listOf("phones", "words"), tierNames(ed))
            // what the bin of a tier row does
            ed.updateDoc { Edits.removeTier(it, 0) }
            assertEquals(listOf("words"), tierNames(ed))
            ed.undo()
            assertEquals(listOf("phones", "words"), tierNames(ed))
            ed.redo()
            assertEquals(listOf("words"), tierNames(ed))
        }
    }

    @Test fun aRemovedCompareFolderComesBackFromItsMessage() = withFolder { root, app, ed ->
        val other = root.resolve("other").also { it.mkdirs() }
        val second = root.resolve("second").also { it.mkdirs() }
        other.resolve("a.TextGrid").writeText(mlabeler.core.format.TextGridFormat.write(doc(), 1.0))
        withContext(Dispatchers.Main) {
            ed.addCompareFolder(other.path)
            ed.addCompareFolder(second.path)
            assertEquals(1, ed.references.size)
            ed.removeCompareFolder(other.path)
            assertEquals(listOf(second.path), ed.workspace.state.compareFolders)
            assertTrue(ed.references.isEmpty())
            assertNotNull(app.message?.action, "no button to bring it back")
            app.messageAction()
            assertEquals(listOf(other.path, second.path), ed.workspace.state.compareFolders, "it came back to another place")
            assertEquals(1, ed.references.size)
            assertNull(app.message)
        }
    }

    @Test fun aRemovedModelResultComesBackFromItsMessage() = withFolder { _, app, ed ->
        withContext(Dispatchers.Main) {
            val id = ed.item!!.id
            val r1 = EditorState.Reference("model 1", "", doc(), 0.0 to 0.5)
            val r2 = EditorState.Reference("model 2", "", doc())
            ed.modelResults[id] = listOf(r1, r2)
            ed.loadReferences()
            // the results are kept in .mlabeler as snapshots: compared by name and part
            fun shown() = ed.modelReferences.map { it.name to it.range }
            assertEquals(listOf(r1.name to r1.range, r2.name to r2.range), shown())
            ed.dropModelResult(ed.modelReferences.first(), offerBack = true)
            assertEquals(listOf(r2.name to r2.range), shown())
            app.messageAction()
            assertEquals(listOf(r1.name to r1.range, r2.name to r2.range), shown(), "the model result (with its part) did not come back in its place")
            // taking a result into the labels removes it without offering it back
            app.dismissMessage()
            ed.acceptModelResult(ed.modelReferences.last())
            assertEquals(listOf(r1.name to r1.range), shown())
            assertNull(app.message?.action)
        }
    }

    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    private fun ctrl(key: Key, shift: Boolean = false) =
        KeyEvent(key = key, type = KeyEventType.KeyDown, codePoint = 0, isCtrlPressed = true, isShiftPressed = shift)

    /**
     * With the keyboard in an untouched text field of a panel (e.g. the name of a tier), Ctrl+Z undoes the removed
     * tier; once the text in the field was changed, Ctrl+Z is the field's own again.
     */
    @Test fun ctrlZInAnUntouchedFieldUndoesTheLabels() = withFolder { _, app, ed ->
        var text by mutableStateOf("words")
        val focus = FocusRequester()
        val scene = withContext(Dispatchers.Main) {
            ImageComposeScene(600, 200, Density(1f), coroutineContext = Dispatchers.Unconfined) {
                CompositionLocalProvider(LocalFieldUndo provides fieldUndoFor(app, ed)) {
                    Column { Field(text, { text = it }, Modifier.focusRequester(focus)) }
                }
            }
        }
        try {
            withContext(Dispatchers.Main) {
                scene.render()
                focus.requestFocus()
                scene.render()
                assertTrue(TextFocus.active, "the field did not get the keyboard")

                ed.updateDoc { Edits.removeTier(it, 0) }
                assertEquals(listOf("words"), tierNames(ed))
                assertTrue(scene.sendKeyEvent(ctrl(Key.Z)), "Ctrl+Z stayed in the field")
                scene.render()
                assertEquals(listOf("phones", "words"), tierNames(ed), "Ctrl+Z in the field did not bring the tier back")
                assertTrue(scene.sendKeyEvent(ctrl(Key.Y)))
                scene.render()
                assertEquals(listOf("words"), tierNames(ed), "Ctrl+Y in the field did not redo")
                ed.undo()
                assertEquals(listOf("phones", "words"), tierNames(ed))

                // typed in: Ctrl+Z belongs to the field, the labels stay
                ed.updateDoc { Edits.removeTier(it, 0) }
                text = "words2"
                scene.render()
                scene.sendKeyEvent(ctrl(Key.Z))
                scene.render()
                assertEquals(listOf("words"), tierNames(ed), "Ctrl+Z undid the labels while the field had its own change")
            }
        } finally {
            withContext(Dispatchers.Main) { scene.close() }
        }
    }
}
