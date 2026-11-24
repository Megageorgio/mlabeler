package mlabeler.app

import mlabeler.app.state.AppSettings
import mlabeler.app.state.StatusSettings
import mlabeler.app.ui.StatusItems
import mlabeler.core.io.Workspace
import kotlin.test.*

/** The v0.1.3 defaults have returned; previously arranged bars still keep their items. */
class StatusSettingsTest {
    private fun read(json: String) = Workspace.json.decodeFromString(AppSettings.serializer(), json)
    private fun write(s: AppSettings) = Workspace.json.encodeToString(AppSettings.serializer(), s)

    @Test fun theDefaultsMatchV013AndNewItemsAreStillAvailable() {
        val st = StatusSettings()
        assertEquals(listOf("entry", "done", "session", "worktime", "range"), st.left)
        assertEquals(listOf("work", "problems", "help", "zoom"), st.right)
        for (id in listOf("cursor", "phoneme")) {
            assertTrue(id !in st.left + st.right)
            assertTrue(id in StatusItems.all)
        }
    }

    @Test fun aBarThatWasNotArrangedUsesTheRestoredDefaults() {
        assertEquals(StatusSettings(), read("""{ "setupDone": true, "statusBar": true }""").status)
        assertEquals(StatusSettings(percent = false), read("""{ "status": { "percent": false } }""").status)
        assertEquals(StatusSettings(percent = false), read("""{ "status": { "v": 2, "percent": false } }""").status)
        assertFalse("status" in write(AppSettings()))
    }

    @Test fun aBarArrangedInV013KeepsItsItems() {
        val s = read("""{ "status": { "left": ["file", "done", "worktime"] } }""").status
        assertEquals(listOf("file", "done", "worktime"), s.left)
        assertEquals(StatusSettings().right, s.right)
        val r = read("""{ "status": { "right": ["zoom"], "percent": false } }""").status
        assertEquals(StatusSettings().left, r.left)
        assertEquals(listOf("zoom"), r.right)
        assertFalse(r.percent)
    }

    @Test fun aBarArrangedInWave2KeepsItsExplicitAndImplicitSides() {
        val left = read("""{ "status": { "v": 2, "left": ["entry", "cursor"] } }""")
        assertEquals(listOf("entry", "cursor"), left.status.left)
        assertEquals(listOf("work", "done", "problems", "zoom"), left.status.right)
        val right = read("""{ "status": { "v": 2, "right": [], "percent": false } }""")
        assertEquals(listOf("cursor", "phoneme", "range"), right.status.left)
        assertEquals(emptyList(), right.status.right)
        assertFalse(right.status.percent)
        assertEquals(left.status, read(write(left)).status)
        assertEquals(right.status, read(write(right)).status)
    }

    @Test fun newSettingsUseTheRestoredDefaultForAnUnspecifiedSide() {
        val mine = AppSettings(status = StatusSettings().place("worktime", "right"))
        assertEquals(mine.status, read(write(mine)).status)
        val onlyRight = AppSettings(status = StatusSettings(right = listOf("zoom")))
        assertEquals(onlyRight.status, read(write(onlyRight)).status)
    }
}
