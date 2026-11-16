package mlabeler.app

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.*
import mlabeler.app.state.AppSettings
import mlabeler.app.state.AppState
import mlabeler.app.state.Environments
import mlabeler.app.ui.Recompositions
import mlabeler.core.audio.Audio
import mlabeler.core.audio.Wav
import mlabeler.core.model.IntervalTier
import mlabeler.core.model.LabelDoc
import java.nio.file.Files
import kotlin.test.*

/**
 * The time readout on the toolbar follows the mouse without composing the bar again (UX spec A3): the cursor is
 * read only while drawing, so moving it 100 times recomposes neither the readout nor the bar.
 */
class ToolbarReadoutTest {
    @Test fun movingTheCursorDoesNotRecomposeTheBar(): Unit = runBlocking {
        val root = Files.createTempDirectory("mlabeler-readout-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        try {
            root.resolve("a.wav").writeBytes(Wav.encode16(Audio(8000, FloatArray(8000 * 3))))
            root.resolve("a.lab").writeText(mlabeler.core.format.HtkLab.write(LabelDoc(listOf(IntervalTier("phones", listOf(0.0, 1.0, 2.0, 3.0), listOf("a", "b", "c"))))))
            val settings = Environments.apply(AppSettings(setupDone = true, seenHelp = true, tipsAtStart = false,
                updates = mlabeler.app.state.UpdateSettings(checkOnStart = false)), Environments.byId(AppSettings().environment)!!)
            val app = withContext(Dispatchers.Main) { AppState(scope).also { it.update { settings }; it.showTips = false; it.openFolder(root.path) } }
            withTimeout(20000) { while (withContext(Dispatchers.Main) { app.editor?.doc == null }) delay(10) }
            val ed = withContext(Dispatchers.Main) { app.editor!! }
            withTimeout(20000) { while (withContext(Dispatchers.Main) { ed.loading }) delay(10) }
            Recompositions.enabled = true
            Recompositions.reset()
            val scene = ImageComposeScene(1366, 768, Density(1f), coroutineContext = Dispatchers.Unconfined) { App(app) }
            try {
                repeat(5) { scene.render() }
                assertTrue(Recompositions.count("Toolbar.readout") >= 1, "the readout is on the bar")
                assertTrue(Recompositions.count("Toolbar") >= 1, "the bar was composed")
                Recompositions.reset()
                for (i in 1..100) {
                    withContext(Dispatchers.Main) { ed.cursor = 0.5 + i * 0.01 }
                    scene.render()
                }
                assertEquals(0, Recompositions.count("Toolbar.readout"), "the readout composed while the cursor moved")
                assertEquals(0, Recompositions.count("Toolbar"), "the bar composed while the cursor moved")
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
