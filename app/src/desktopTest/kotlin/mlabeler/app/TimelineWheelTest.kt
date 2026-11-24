package mlabeler.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import mlabeler.app.state.AppSettings
import mlabeler.app.state.Selection
import mlabeler.core.edit.IntervalRef
import mlabeler.core.io.Workspace
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TimelineWheelTest {
    @Test fun wheelUpMovesToTheNextPhonemeOnlyAfterInverting() = timelineUi({ s ->
        s.copy(mouse = s.mouse.copy(wheel = "phonemes"), smoothView = false)
    }) {
        val start = Selection.Interval(IntervalRef(0, 3))
        main { ed.selection = start }
        wheel(onAudio(1.0), Offset(0f, -1f))
        assertEquals(Selection.Interval(IntervalRef(0, 2)), main { ed.selection })
        main {
            app.update { it.copy(mouse = it.mouse.copy(invertWheel = true)) }
            ed.selection = start
        }
        wheel(onAudio(1.0), Offset(0f, -1f))
        assertEquals(Selection.Interval(IntervalRef(0, 4)), main { ed.selection })
        wheel(onAudio(1.0), Offset(0f, 1f))
        assertEquals(start, main { ed.selection })
    }

    @Test fun invertedWheelReversesTimeScrollButNotHorizontalScrollOrZoom() = timelineUi({ s ->
        s.copy(mouse = s.mouse.copy(invertWheel = true), smoothView = false)
    }) {
        val origin = 0.6
        main { ed.pixelsPerSecond = 650.0; ed.viewStart = origin }
        wheel(onAudio(1.0), Offset(0f, -1f))
        assertTrue(main { ed.viewStart > origin })
        main { ed.viewStart = origin }
        wheel(onAudio(1.0), Offset(-1f, 0f))
        assertTrue(main { ed.viewStart < origin })
        val oldZoom = main { ed.pixelsPerSecond }
        wheel(onAudio(1.0), Offset(0f, -1f), PointerKeyboardModifiers(isCtrlPressed = true))
        assertTrue(main { ed.pixelsPerSecond > oldZoom })
    }

    @Test fun oldSettingsKeepTheirDirectionAndNewChoicePersists() {
        val codec = AppSettings.serializer()
        val old = Workspace.json.decodeFromString(codec, """{"mouse":{"wheel":"phonemes"}}""")
        assertFalse(old.mouse.invertWheel)
        val changed = old.copy(mouse = old.mouse.copy(invertWheel = true), titleBarMenu = false)
        val loaded = Workspace.json.decodeFromString(codec, Workspace.json.encodeToString(codec, changed))
        assertTrue(loaded.mouse.invertWheel)
        assertEquals("phonemes", loaded.mouse.wheel)
        assertFalse(loaded.titleBarMenu)
    }
}
