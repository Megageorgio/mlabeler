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

        // each one away from its default (since UX B1 a click on a label selects, so here it renames)
        val changed = HelpGuide.lines(MouseSettings(tierClick = MouseActions.RENAME, audioRight = MouseActions.SPLIT, wheel = "phonemes"), touch = false)
        assertNotEquals(MouseSettings().tierClick, MouseActions.RENAME)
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

    /**
     * A tablet or a phone held sideways has the top bar and no row of buttons at the bottom: the guide on the
     * emulator (731 dp wide) said "the buttons at the bottom" while there were none.
     */
    @Test fun touchOnAWideScreenPointsAtTheTopBar() {
        // the words below are English: another test may have left the language on
        val was = mlabeler.app.i18n.Lang.current
        mlabeler.app.i18n.Lang.current = "en"
        try { wideScreenLines() } finally { mlabeler.app.i18n.Lang.current = was }
    }

    private fun wideScreenLines() {
        val phone = HelpGuide.lines(MouseSettings(), touch = true, compact = true)
        val wide = HelpGuide.lines(MouseSettings(), touch = true, compact = false)
        assertEquals(5, wide.size)
        assertTrue(wide.none { it.isBlank() || "Ctrl" in it }, wide.toString())
        assertTrue(phone.any { "bottom" in it }, "the compact editor keeps its tools at the bottom: $phone")
        assertTrue(wide.none { "bottom" in it }, "no bottom row on a wide screen: $wide")
        assertTrue(wide.any { "More" in it } && wide.any { "panel" in it }, wide.toString())
        assertEquals(phone.take(2), wide.take(2), "the gestures are the same")
        assertEquals(HelpGuide.lines(MouseSettings(), touch = false), HelpGuide.lines(MouseSettings(), touch = false, compact = false), "a mouse has no such lines")
    }

    @Test fun gesturesSetToTheSameActionShareOnePhrase() {
        // the mouse defaults before UX B1: a click and a double click on a label both rename
        val same = HelpGuide.lines(MouseSettings(tierClick = MouseActions.RENAME, tierDouble = MouseActions.RENAME), touch = false)[0]
        assertEquals(1, Regex(Regex.escape(mlabeler.app.ui.MouseTitles.action(MouseActions.RENAME).lowercase())).findAll(same).count(), same)
        assertTrue(" — " in same, same)

        val differ = HelpGuide.lines(MouseSettings(tierClick = MouseActions.SELECT, tierDouble = MouseActions.RENAME), touch = false)[0]
        assertTrue(" · " in differ, differ)
    }

    @Test fun aGestureSetToNothingIsLeftOut() {
        val line = HelpGuide.lines(MouseSettings(tierClick = MouseActions.SELECT, tierDouble = MouseActions.NONE), touch = false)[0]
        assertFalse(" · " in line, line)
        assertFalse(mlabeler.app.ui.MouseTitles.action(MouseActions.NONE).lowercase() in line, line)
        // every gesture of a place set to nothing: the line says so instead of being empty
        val none = HelpGuide.lines(MouseSettings(tierClick = MouseActions.NONE, tierDouble = MouseActions.NONE), touch = false)[0]
        assertTrue(mlabeler.app.ui.MouseTitles.action(MouseActions.NONE).lowercase() in none, none)
    }

    /** "play-span" arrives with the interaction worker (UX B1): the guide must word it in both languages. */
    @Test fun playingBetweenTheNearestBoundariesIsWordedInBothLanguages() {
        val was = mlabeler.app.i18n.Lang.current
        try {
            for ((code, word) in listOf("en" to "boundaries", "ru" to "границами")) {
                mlabeler.app.i18n.Lang.current = code
                val line = HelpGuide.lines(MouseSettings(audioRight = "play-span"), touch = false)[1]
                assertTrue(word in line, "$code: $line")
                assertFalse("play-span" in line, "$code: $line")
            }
        } finally {
            mlabeler.app.i18n.Lang.current = was
        }
    }
}