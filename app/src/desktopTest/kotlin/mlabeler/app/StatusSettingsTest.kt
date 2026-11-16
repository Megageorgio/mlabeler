package mlabeler.app

import mlabeler.app.state.AppSettings
import mlabeler.app.state.StatusSettings
import mlabeler.core.io.Workspace
import kotlin.test.*

/** The quieter status bar (UX spec C5) for those who never arranged it; an arranged one stays as it was. */
class StatusSettingsTest {
    private fun read(json: String) = Workspace.json.decodeFromString(AppSettings.serializer(), json)
    private fun write(s: AppSettings) = Workspace.json.encodeToString(AppSettings.serializer(), s)

    @Test fun theDefaultsShowSelectionDoneProblemsAndScale() {
        val st = StatusSettings()
        assertEquals(listOf("phoneme", "range"), st.left)
        // the time under the cursor is on the toolbar; still in the list to turn on
        assertTrue("cursor" in mlabeler.app.ui.StatusItems.all)
        assertEquals(listOf("work", "done", "problems", "zoom"), st.right)
        // the work timers are no default, but still in the list to turn on
        for (id in listOf("session", "worktime")) {
            assertTrue(id !in st.left + st.right)
            assertTrue(id in mlabeler.app.ui.StatusItems.all)
        }
    }

    @Test fun settingsWithoutAStatusBarGetTheNewItems() {
        val s = read("""{ "setupDone": true, "statusBar": true }""")
        assertEquals(StatusSettings(), s.status)
        // only the percent turned off: the items were never arranged
        assertEquals(StatusSettings(percent = false), read("""{ "status": { "percent": false } }""").status)
    }

    @Test fun anArrangedStatusBarKeepsItsItems() {
        // the old version wrote the side the user changed; the other one was its default then
        val s = read("""{ "status": { "left": ["file", "done", "worktime"] } }""")
        assertEquals(listOf("file", "done", "worktime"), s.status.left)
        assertEquals(StatusSettings.rightBefore, s.status.right)
        val r = read("""{ "status": { "right": ["zoom"], "percent": false } }""")
        assertEquals(StatusSettings.leftBefore, r.status.left)
        assertEquals(listOf("zoom"), r.status.right)
        assertFalse(r.status.percent)
    }

    @Test fun newSettingsKeepTheUsualRule() {
        val mine = AppSettings(status = StatusSettings().place("worktime", "left"))
        val json = write(mine)
        assertEquals(mine.status, read(json).status)
        val onlyRight = AppSettings(status = StatusSettings(right = listOf("zoom")))
        // written now: the left side was the default and stays today's default
        assertEquals(StatusSettings().left, read(write(onlyRight)).status.left)
        assertFalse("status" in write(AppSettings()))
    }
}
