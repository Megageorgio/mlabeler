package mlabeler.app

import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import mlabeler.app.state.AppState
import mlabeler.app.theme.Themes
import mlabeler.app.ui.CHECKS_SETTINGS_PAGE
import mlabeler.app.ui.contrastRatio
import mlabeler.app.ui.openCheckSettings
import mlabeler.app.ui.problemsAt
import mlabeler.app.ui.switchOffColors
import mlabeler.core.check.Problem
import mlabeler.core.edit.IntervalRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Interface fixes of the tester's notes of 4 December: off switches, brush mask edges, the problems list and its gear. */
class UiFixesTest {
    @Test fun premultiplyScalesTheColourByAlpha() {
        val p = premultiplyArgb(0x40FF8800)
        assertEquals(0x40, p ushr 24)
        assertEquals(64, (p shr 16) and 0xFF)
        assertEquals(34, (p shr 8) and 0xFF)
        assertEquals(0, p and 0xFF)
    }

    @Test fun opaqueStaysAndFullyClearIsZero() {
        val opaque = 0xFF8800 or (0xFF shl 24)
        assertEquals(opaque, premultiplyArgb(opaque))
        assertEquals(0, premultiplyArgb(0x00FF8800))
    }

    @Test fun premultipliedChannelsNeverExceedAlpha() {
        for (a in 0..255 step 5) for (v in 0..255 step 15) {
            val p = premultiplyArgb((a shl 24) or (v shl 16) or (v shl 8) or v)
            assertTrue(((p shr 16) and 0xFF) <= a && ((p shr 8) and 0xFF) <= a && (p and 0xFF) <= a, "a=$a v=$v")
        }
    }

    @Test fun offSwitchStandsOutOnEveryThemeWithSwitches() {
        val themes = Themes.builtIn.filter { !it.checkboxes && !it.crisp }
        assertTrue(themes.size >= 3, themes.map { it.id }.toString())
        for (t in themes) {
            val off = switchOffColors(t.panel, t.bg, t.muted, t.text)
            val ground = Color(t.panel.red, t.panel.green, t.panel.blue, 1f)
            assertTrue(contrastRatio(off.track, ground) >= 3f, "track on " + t.id)
            assertTrue(contrastRatio(off.thumb, off.track) >= 3f, "thumb on " + t.id)
        }
    }

    @Test fun problemOfTheSelectedPhonemeIsFound() {
        val a = Problem(Problem.Kind.Short, IntervalRef(0, 2))
        val b = Problem(Problem.Kind.TwoPauses, IntervalRef(0, 3))
        val c = Problem(Problem.Kind.BelowFrame, IntervalRef(0, 2))
        assertEquals(listOf(a, c), problemsAt(listOf(a, b, c), IntervalRef(0, 2)))
        assertTrue(problemsAt(listOf(a, b, c), null).isEmpty())
        assertTrue(problemsAt(listOf(a, b), IntervalRef(1, 2)).isEmpty())
    }

    @Test fun gearOpensTheChecksPageOfSettings() = runBlocking {
        // the page name must be that of a page of the settings dialog (the enum is private to the file: read by reflection)
        val pages = Class.forName("mlabeler.app.ui.Section").enumConstants.map { (it as Enum<*>).name }
        assertTrue(pages.any { it.equals(CHECKS_SETTINGS_PAGE, ignoreCase = true) }, pages.toString())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        try {
            val app = withContext(Dispatchers.Main) { AppState(scope) }
            withContext(Dispatchers.Main) {
                openCheckSettings(app)
                assertEquals(CHECKS_SETTINGS_PAGE, app.settingsPage)
                assertTrue(app.showSettings)
            }
        } finally {
            scope.cancel()
        }
    }
}
