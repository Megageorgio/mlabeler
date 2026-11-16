package mlabeler.app

import mlabeler.app.state.MouseActions
import mlabeler.app.state.MouseSettings
import mlabeler.app.ui.HelpGuide
import kotlin.test.*

/** The short guide of the first open (UX spec C5): five lines, and they say what the mouse is really set to do. */
class HelpGuideTest {
    @Test fun fiveLinesFollowTheMouseSettings() {
        val lines = HelpGuide.lines(MouseSettings(), touch = false)
        assertEquals(5, lines.size)
        assertTrue(lines.none { it.isBlank() })
        // the keys of the commands, not names of keys written by hand
        assertTrue(lines.any { "Space" in it }, lines.toString())

        val changed = HelpGuide.lines(MouseSettings(tierClick = MouseActions.SELECT, audioRight = MouseActions.SPLIT, wheel = "phonemes"), touch = false)
        assertEquals(5, changed.size)
        assertNotEquals(lines[0], changed[0])
        assertNotEquals(lines[1], changed[1])
        assertNotEquals(lines[4], changed[4])
    }

    @Test fun touchGetsItsOwnFive() {
        val lines = HelpGuide.lines(MouseSettings(), touch = true)
        assertEquals(5, lines.size)
        assertTrue(lines.none { it.isBlank() })
        assertTrue(lines.none { "Ctrl" in it }, lines.toString())
    }
}
