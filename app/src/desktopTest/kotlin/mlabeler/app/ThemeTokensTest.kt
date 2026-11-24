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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

/** The default theme stays unchanged and settings and themes from earlier releases still load. */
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

    @Test fun settingsOfEarlierVersionsKeepTheirTheme() {
        // written with encodeDefaults = false: a theme never changed is not in the file, and stays modern-dark
        val untouched = Workspace.json.decodeFromString(AppSettings.serializer(), """{ "scale": 1.15 }""")
        assertEquals("modern-dark", untouched.theme)
        assertEquals(Themes.modernDark, Themes.byId(untouched.theme))
        val chosen = Workspace.json.decodeFromString(AppSettings.serializer(), """{ "theme": "modern-light" }""")
        assertEquals("modern-light", chosen.theme)
        // Removed themes fall back without changing the other settings.
        val calm = Workspace.json.decodeFromString(AppSettings.serializer(), """{ "theme": "calm-dark", "scale": 1.15 }""")
        assertFalse(Themes.builtIn.any { it.id == "calm-dark" })
        assertEquals(Themes.modernDark, Themes.byId(calm.theme))
        assertEquals(1.15f, calm.scale)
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
    }

    @Test fun anEditedCopyOfTheRemovedThemeKeepsItsSavedStyles() {
        val copy = """{ "id": "x", "base": "calm-dark", "cursorStyle": "dash", "boundTab": true,
            "colors": { "intervalFrame": "#ffc247" } }"""
        val saved = assertNotNull(ThemeFiles.decode(copy)).first
        assertEquals(hex(0xffc247), saved.selectionFrame)
        assertEquals("dash", saved.cursorStyle)
        assertEquals(true, saved.boundTab)
        assertEquals(Themes.modernDark.laneBg, saved.laneBg) // omitted keys use the current default
        val again = assertNotNull(ThemeFiles.decode(ThemeFiles.encode(saved, saved.id, "Calm copy"))).first
        assertEquals(saved.selectionFrame, again.selectionFrame)
        assertEquals(saved.cursorStyle, again.cursorStyle)
        assertEquals(saved.boundTab, again.boundTab)
    }
}
