package mlabeler.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import mlabeler.app.theme.ThemeFiles
import mlabeler.app.theme.Themes
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Colours on the canvas come from the theme (UX spec C4): visible on light lanes, as before on dark ones. */
class ThemeCanvasColorsTest {
    @Test fun darkThemesKeepTheirColours() {
        for (t in listOf(Themes.modernDark, Themes.calmDark, Themes.contrast)) {
            assertEquals(Color.White, t.note, t.id)
            assertEquals(Color(0xFF39E1FF), t.pitch, t.id)
            assertEquals(listOf(Color(0xFFFF4D4D), Color(0xFFFFB020), Color(0xFF7CFF6B)), t.formants, t.id)
            assertEquals(Color(0xFFE6E6EA), t.pianoWhite, t.id)
            assertEquals(Color(0xFF4F8DFF), t.otoMarkers[0], t.id)
        }
    }

    @Test fun notesAndPitchShowOnEveryLane() {
        for (t in Themes.builtIn) {
            val lane = t.laneBg.luminance()
            // white notes on a white lane were invisible before
            assertTrue(abs(t.note.luminance() - lane) > 0.5f, "${t.id}: notes on the lane")
            assertTrue(abs(t.pitch.luminance() - lane) > 0.15f, "${t.id}: pitch on the lane")
            for (m in t.otoMarkers) assertTrue(abs(m.luminance() - lane) > 0.15f, "${t.id}: oto marker $m on the lane")
        }
    }

    @Test fun aThemeFileWithoutTheCanvasColoursTakesThemFromItsBase() {
        val old = """{ "id": "my-theme-2", "name": "Paper", "base": "modern-light", "colors": { "accent": "#4e8a2c" } }"""
        val t = assertNotNull(ThemeFiles.decode(old)).first
        assertEquals(Themes.modernLight.note, t.note)
        assertEquals(Themes.modernLight.pitch, t.pitch)
        assertEquals(Themes.modernLight.formants, t.formants)
        assertEquals(Themes.modernLight.otoMarkers, t.otoMarkers)
        // a list of the wrong length is not used
        val short = """{ "id": "x", "base": "modern-dark", "formants": ["#ff0000", "#00ff00"] }"""
        assertEquals(Themes.modernDark.formants, assertNotNull(ThemeFiles.decode(short)).first.formants)
        // what is written reads back
        val edited = t.copy(note = Color(0xFF123456), otoMarkers = t.otoMarkers.map { Color(0xFF654321) })
        val again = assertNotNull(ThemeFiles.decode(ThemeFiles.encode(edited, edited.id, "Paper"))).first
        assertEquals(edited.note, again.note)
        assertEquals(edited.otoMarkers, again.otoMarkers)
        assertEquals(Color(0xFF123456), ThemeFiles.withColor(t, "note", Color(0xFF123456)).note)
    }
}
