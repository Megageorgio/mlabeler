package mlabeler.app

import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.*
import mlabeler.app.state.AppState
import mlabeler.app.state.EditorState
import mlabeler.app.ui.EntriesPanel
import mlabeler.app.ui.Inspector
import mlabeler.app.ui.Recompositions
import mlabeler.app.ui.StatusBar
import mlabeler.core.audio.Audio
import mlabeler.core.audio.Wav
import mlabeler.core.edit.BoundRef
import mlabeler.core.model.IntervalTier
import java.nio.file.Files
import kotlin.test.*

/**
 * A boundary drag must not recompose the side panels (UX spec A3): they read the committed labels, so a move
 * changes only the timeline, and the panels follow once when the boundary is let go.
 *
 * How it is counted: [Recompositions] adds one per composition of the body of Inspector, EntriesPanel and the
 * status bar. The panels are composed in an [ImageComposeScene]; every drag step is followed by a render, which
 * recomposes whatever the step invalidated. [DocReaderControl] is the "before" picture: it reads `ed.doc` the way
 * the panels did, so the same drag shows what the old readers cost.
 */
class PanelRecompositionTest {
    private fun tier(n: Int) = IntervalTier("phones", List(n + 1) { it * 0.01 }, List(n) { if (it % 2 == 0) "a" else "SP" })

    @Composable
    private fun DocReaderControl(ed: EditorState) {
        // the panels before this change: the labels being dragged, read in the body of a composable
        Recompositions.hit("control")
        val t = ed.doc?.tiers?.getOrNull(0) as? IntervalTier
        androidx.compose.material3.Text(t?.texts?.size?.toString() ?: "-")
    }

    @Test fun aBoundaryDragDoesNotRecomposeTheSidePanels() = runBlocking {
        val root = Files.createTempDirectory("mlabeler-recompose-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        try {
            root.resolve("a.wav").writeBytes(Wav.encode16(Audio(8000, FloatArray(8000 * 3))))
            // 400 phonemes: the list in the Entries panel is worth not building on every move
            root.resolve("a.lab").writeText(mlabeler.core.format.HtkLab.write(mlabeler.core.model.LabelDoc(listOf(tier(400)))))
            val app = withContext(Dispatchers.Main) { AppState(scope).also { it.openFolder(root.path) } }
            withTimeout(20000) { while (withContext(Dispatchers.Main) { app.editor?.doc == null }) delay(10) }
            val ed = withContext(Dispatchers.Main) { app.editor!! }
            withTimeout(20000) { while (withContext(Dispatchers.Main) { ed.loading }) delay(10) }
            withContext(Dispatchers.Main) { ed.setViewWidth(1200f) }

            Recompositions.enabled = true
            Recompositions.reset()
            val scene = ImageComposeScene(1200, 800, Density(1f), coroutineContext = Dispatchers.Unconfined) {
                androidx.compose.foundation.layout.Column {
                    Inspector(ed)
                    EntriesPanel(ed)
                    StatusBar(app, ed)
                    DocReaderControl(ed)
                }
            }
            try {
                scene.render()
                // the boundary is selected first: the panel then shows its time, which may follow the drag live
                withContext(Dispatchers.Main) { ed.selectBound(BoundRef(0, 5), reveal = false) }
                scene.render()
                Recompositions.reset()

                val steps = 100
                withContext(Dispatchers.Main) { ed.beginDrag(BoundRef(0, 5)) }
                for (i in 1..steps) {
                    withContext(Dispatchers.Main) { ed.dragTo(BoundRef(0, 5), 0.05 + i * 0.00002, false, false) }
                    scene.render()
                }
                val duringInspector = Recompositions.count("Inspector")
                val duringEntries = Recompositions.count("EntriesPanel")
                val duringStatus = Recompositions.count("StatusBar") + Recompositions.count("StatusBar.items")
                val duringControl = Recompositions.count("control")
                val duringBoundTime = Recompositions.count("Inspector.boundTime")

                Recompositions.reset()
                withContext(Dispatchers.Main) { ed.endDrag(BoundRef(0, 5)) }
                scene.render()
                val afterInspector = Recompositions.count("Inspector")
                val afterEntries = Recompositions.count("EntriesPanel")
                val afterStatus = Recompositions.count("StatusBar") + Recompositions.count("StatusBar.items")

                // during the drag: nothing outside the timeline, except the one line showing the boundary's time
                assertEquals(0, duringInspector, "Inspector composed during the drag")
                assertEquals(0, duringEntries, "EntriesPanel composed during the drag")
                assertEquals(0, duringStatus, "status bar composed during the drag")
                assertEquals(steps, duringBoundTime, "the boundary time line must follow the drag")
                // the control shows what a reader of ed.doc still costs: once per move
                assertEquals(steps, duringControl, "a reader of ed.doc is expected to recompose per move")
                // on release the panels catch up, once
                assertEquals(1, afterInspector, "Inspector after the drag")
                assertEquals(1, afterEntries, "EntriesPanel after the drag")
                assertTrue(afterStatus >= 1, "status bar after the drag")
            } finally {
                scene.close()
                Recompositions.enabled = false
                Recompositions.reset()
            }
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }
}
