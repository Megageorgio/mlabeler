package mlabeler.app

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import mlabeler.app.theme.AppTheme
import mlabeler.app.theme.Themes
import mlabeler.app.ui.EntriesPanel
import mlabeler.core.edit.BoundRef
import mlabeler.core.edit.Edits
import mlabeler.core.edit.IntervalRef
import kotlin.test.*

/** Issue 2: the list of all files kept phonemes that were deleted since, and a click on one of them crashed. */
class EntriesAllFilesTest {
    @Test fun theListOfAllFilesFollowsDeletedPhonemes() = timelineUi({ it.copy(language = "en") }) {
        val panel = main {
            ImageComposeScene(300, 500, Density(1f), coroutineContext = Dispatchers.Main).also { s ->
                s.setContent { AppTheme(Themes.byId(app.settings.theme)) { EntriesPanel(ed) } }
            }
        }
        var now = 0L
        suspend fun settle() = repeat(20) { now += 16; main { panel.render(now * 1_000_000) }; delay(10) }
        suspend fun click(x: Float, y: Float) {
            now += 1000
            main { panel.sendPointerEvent(PointerEventType.Move, Offset(x, y), timeMillis = now) }
            main { panel.sendPointerEvent(PointerEventType.Press, Offset(x, y), timeMillis = now + 8, buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary) }
            main { panel.sendPointerEvent(PointerEventType.Release, Offset(x, y), timeMillis = now + 16, buttons = PointerButtons(), button = PointerButton.Primary) }
            settle()
        }
        suspend fun row(n: Int) = click(60f, 96f + 26f * (n - 1))
        try {
            settle()
            click(106f, 61f) // "All files"
            row(10)
            assertEquals(IntervalRef(0, 9), main { ed.selectedInterval() }, "the last of ten phonemes")
            main { ed.updateDoc { Edits.removeBound(it, BoundRef(0, 3)) } }
            settle()
            row(9)
            assertEquals(IntervalRef(0, 8), main { ed.selectedInterval() })
            row(10) // nothing is there any more
            assertEquals(IntervalRef(0, 8), main { ed.selectedInterval() }, "a deleted phoneme was still in the list")
        } finally { main { panel.close() } }
    }

    @Test fun openingAPhonemeThatIsGoneDoesNothing() = timelineUi {
        main { ed.openInterval(ed.index, "phones", 2) }
        main { ed.openInterval(ed.index, "phones", 10) }
        assertEquals(IntervalRef(0, 2), main { ed.selectedInterval() })
    }
}
