package mlabeler.app

import mlabeler.app.state.AppSettings
import mlabeler.core.io.Workspace
import kotlin.test.*

/** No tip of the day at start unless the user asks for it (UX spec C5). */
class TipsAtStartTest {
    private fun read(json: String) = Workspace.json.decodeFromString(AppSettings.serializer(), json)

    @Test fun offByDefaultAndForWhoeverNeverChoseIt() {
        assertFalse(AppSettings().tipsAtStart)
        assertFalse(read("""{ "setupDone": true }""").tipsAtStart)
    }

    @Test fun turnedOnStaysOn() {
        val json = Workspace.json.encodeToString(AppSettings.serializer(), AppSettings(tipsAtStart = true))
        assertTrue(read(json).tipsAtStart)
    }
}
