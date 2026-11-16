package mlabeler.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import mlabeler.app.state.AppSettings
import mlabeler.app.theme.ThemeFiles
import mlabeler.app.theme.Themes
import mlabeler.app.theme.Tokens
import mlabeler.app.theme.selectionFrame
import mlabeler.core.io.Workspace
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The calm-dark theme of UX round 2 (spec C1), the default theme left as it was, and how older files meet them. */
class ThemeTokensTest {
    private fun hex(v: Long) = Color(v or 0xFF000000)

    /** modern-dark exactly as defined at f11dcc0, before UX round 2. */
    private val modernDarkBefore = Tokens(
        id = "modern-dark", dark = true,
        bg = hex(0x16181c), panel = hex(0x1d2026), panelAlt = hex(0x252932), border = hex(0x323743),
        text = hex(0xe6e8ec), muted = hex(0x8c93a1), accent = hex(0xa6cf82), onAccent = hex(0x15240c),
        danger = hex(0xff6b6b), ok = hex(0x6fd49a), warn = hex(0xf2c46d),
        laneBg = hex(0x121419), wave = hex(0xb1d394), waveCenter = hex(0x2a2f3a),
        bound = hex(0xc9cfdb), boundSelected = hex(0xffd166), intervalSelected = Color(0x33a6cf82), intervalHover = Color(0x14ffffff),
        playhead = hex(0xff5c7a), cursor = Color(0x99e6e8ec), selectionRange = Color(0x29a6cf82),
        tierText = hex(0xe6e8ec), tierColors = listOf(hex(0xa6cf82), hex(0x7aa2ff), hex(0xf2c46d), hex(0xd99cff), hex(0x5fd0d6)),
        spectrogram = listOf(0x000004L, 0x1c1044L, 0x4f127bL, 0x812581L, 0xb5367aL, 0xe55964L, 0xfb8761L, 0xfec287L, 0xfcfdbfL).map(::hex),
        radius = 8.dp, borderWidth = 1.dp, square = false,
    )

    @Test fun theDefaultThemeIsModernDarkAsItWas() {
        // every token, the new ones too (they keep the old look by default: accent frame, solid cursor, no tab)
        assertEquals(modernDarkBefore, Themes.modernDark)
        assertEquals("modern-dark", AppSettings().theme)
        assertEquals(Themes.modernDark, Themes.byId(AppSettings().theme))
        assertEquals(Themes.modernDark.accent, Themes.modernDark.selectionFrame)
    }

    @Test fun calmDarkGivesTheSelectionAColourOfItsOwn() {
        val calm = Themes.byId("calm-dark")
        assertEquals("calm-dark", calm.id)
        assertTrue(Themes.builtIn.any { it.id == "calm-dark" }, "listed with the other themes")
        val selection = listOf(calm.boundSelected, calm.selectionFrame, calm.intervalSelected.copy(alpha = 1f), calm.selectionRange.copy(alpha = 1f))
        // one colour for everything selected
        assertEquals(1, selection.toSet().size, "selection colours: $selection")
        // and it is not the interface accent, nor used by the data or the signals
        val others = listOf(calm.accent, calm.ok, calm.warn, calm.danger, calm.playhead, calm.wave) + calm.tierColors
        for (o in others) assertNotEquals(o, selection[0])
        // "done" is not the accent either
        assertNotEquals(calm.accent, calm.ok)
        // the cursor is dashed, the playhead solid; the selected boundary has a tab: they differ by form
        assertEquals("dash", calm.cursorStyle)
        assertTrue(calm.boundTab)
        // the interface is mLabeler's: the same green accent as modern-dark
        assertEquals(Themes.modernDark.accent, calm.accent)
    }

    @Test fun calmDarkKeepsTheLoudPartOfTheSpectrogramBright() {
        val calm = Themes.calmDark.spectrogram
        val magma = Themes.modernDark.spectrogram
        fun luma(c: Color) = 0.2126f * c.red + 0.7152f * c.green + 0.0722f * c.blue
        fun sat(c: Color) = maxOf(c.red, c.green, c.blue) - minOf(c.red, c.green, c.blue)
        // the harmonics (the loudest third) as bright as in magma
        for (i in calm.size * 2 / 3 until calm.size) assertTrue(luma(calm[i]) >= luma(magma[i]) - 0.05f, "stop $i too dark")
        // the floor (the quiet third, where the noise is) darker and less saturated
        for (i in 1 until calm.size / 3 + 1) {
            assertTrue(luma(calm[i]) <= luma(magma[i]), "stop $i brighter than magma")
            assertTrue(sat(calm[i]) < sat(magma[i]), "stop $i as saturated as magma")
        }
    }

    @Test fun settingsOfEarlierVersionsKeepTheirTheme() {
        // written with encodeDefaults = false: a theme never changed is not in the file, and stays modern-dark
        val untouched = Workspace.json.decodeFromString(AppSettings.serializer(), """{ "scale": 1.15 }""")
        assertEquals("modern-dark", untouched.theme)
        assertEquals(Themes.modernDark, Themes.byId(untouched.theme))
        val chosen = Workspace.json.decodeFromString(AppSettings.serializer(), """{ "theme": "modern-light" }""")
        assertEquals("modern-light", chosen.theme)
        val calm = Workspace.json.decodeFromString(AppSettings.serializer(), """{ "theme": "calm-dark" }""")
        assertEquals(Themes.calmDark, Themes.byId(calm.theme))
        // a theme that is gone (modern-dark-classic of test builds) falls back to the default
        assertEquals(Themes.modernDark, Themes.byId("modern-dark-classic"))
    }

    @Test fun aThemeFileWithoutTheNewKeysStillLoads() {
        // a copy of modern-dark as an earlier version wrote it: no intervalFrame, cursorStyle, boundTab
        val old = """
            { "id": "my-theme-1", "name": "Night", "base": "modern-dark", "dark": true, "radius": 8.0,
              "colors": { "accent": "#a6cf82", "wave": "#b1d394", "intervalSelected": "#33a6cf82" },
              "tierColors": ["#a6cf82", "#7aa2ff"], "spectrogram": ["#000004", "#fcfdbf"] }
        """.trimIndent()
        val (t, name) = assertNotNull(ThemeFiles.decode(old))
        assertEquals("Night", name)
        assertEquals(Color(0xFFB1D394), t.wave)
        // what the file lacks comes from its base
        assertEquals(Themes.modernDark.cursorStyle, t.cursorStyle)
        assertEquals(Themes.modernDark.boundTab, t.boundTab)
        assertEquals(t.accent, t.selectionFrame)
        // a copy of calm-dark keeps its own
        val onCalm = assertNotNull(ThemeFiles.decode("""{ "id": "x", "base": "calm-dark" }""")).first
        assertEquals(Themes.calmDark.selectionFrame, onCalm.selectionFrame)
        assertEquals("dash", onCalm.cursorStyle)
        // and what is written reads back the same
        val again = assertNotNull(ThemeFiles.decode(ThemeFiles.encode(onCalm, onCalm.id, "Calm copy"))).first
        assertEquals(onCalm.selectionFrame, again.selectionFrame)
        assertEquals(onCalm.cursorStyle, again.cursorStyle)
        assertEquals(onCalm.boundTab, again.boundTab)
    }
}
