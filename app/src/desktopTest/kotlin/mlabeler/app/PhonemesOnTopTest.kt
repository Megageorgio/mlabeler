package mlabeler.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import mlabeler.app.state.AppSettings
import mlabeler.app.state.AppState
import mlabeler.app.state.Environment
import mlabeler.app.state.EnvironmentEntry
import mlabeler.app.state.Environments
import mlabeler.app.state.LayoutSettings
import mlabeler.app.state.ToolbarSettings
import mlabeler.app.state.labelsOnTop
import mlabeler.app.state.withTiersOnTop
import mlabeler.app.ui.choosePhonemesOnTop
import mlabeler.app.ui.laneOrder
import mlabeler.core.io.Workspace
import kotlin.test.*

/** Phonemes go above the sound for new users; the first start lets them choose; saved settings keep theirs. */
class PhonemesOnTopTest {
    private fun read(json: String) = Workspace.json.decodeFromString(AppSettings.serializer(), json)
    private fun write(s: AppSettings) = Workspace.json.encodeToString(AppSettings.serializer(), s)

    @Test fun newUsersGetThePhonemesOnTop() {
        assertTrue(LayoutSettings().tiersOnTop)
        assertTrue(AppSettings().layout.labelsOnTop)
        assertEquals("labels", laneOrder(AppSettings().layout).first())
        // and that survives saving and reading the settings again
        assertTrue(read(write(AppSettings())).layout.tiersOnTop)
        assertTrue(read(write(AppSettings(layout = LayoutSettings(showInspector = false)))).layout.tiersOnTop)
    }

    @Test fun settingsSavedBeforeKeepThePhonemesBelow() {
        // written without defaults: no "tiersOnTop" meant the old default, below
        assertFalse(read("""{ "setupDone": true }""").layout.tiersOnTop)
        assertFalse(read("""{ "setupDone": true, "layout": { "showInspector": false, "filesWidth": 300.0 } }""").layout.tiersOnTop)
        val old = read("""{ "layout": { "showInspector": false }, "layoutPresets": { "mine": { "showPitch": true } } }""")
        assertFalse(old.layout.showInspector)
        assertFalse(old.layoutPresets.getValue("mine").tiersOnTop)
        // chosen on top in an older version: stays on top
        assertTrue(read("""{ "layout": { "tiersOnTop": true } }""").layout.tiersOnTop)
        // an old user's choice of below is written out and read back
        val below = read("""{ "setupDone": true }""")
        assertFalse(read(write(below)).layout.tiersOnTop)
        // a shared environment file from before: below, as it was made
        val env = Workspace.json.decodeFromString(Environment.serializer(),
            """{ "name": "x", "layout": { "showFiles": false }, "toolbar": {} }""")
        assertFalse(env.layout.tiersOnTop)
    }

    @Test fun builtInEnvironmentsKeepWhereThePhonemesAre() {
        for (top in listOf(true, false)) {
            var s = AppSettings().let { it.copy(layout = it.layout.withTiersOnTop(top)) }
            for (e in Environments.builtIns() + Environments.builtIns().reversed()) {
                s = Environments.apply(s, e)
                assertEquals(top, s.layout.labelsOnTop, "${e.id}, labels on top: $top")
                assertEquals(top, laneOrder(s.layout).first() == "labels", e.id)
                assertTrue(Environments.matches(s, e), e.id)
            }
        }
        // the studio keeps its own lane order otherwise
        val studio = Environments.builtIns().first { it.id == "studio" }
        val below = Environments.apply(AppSettings().let { it.copy(layout = it.layout.withTiersOnTop(false)) }, studio)
        assertEquals(listOf("wave", "spec", "power", "pitch", "labels"), below.layout.laneOrder)
    }

    @Test fun ownEnvironmentsBringTheirSavedLayout() {
        val mine = EnvironmentEntry("user:mine", "mine", "", Environment("mine", LayoutSettings(tiersOnTop = false), ToolbarSettings()), builtIn = false)
        assertFalse(Environments.apply(AppSettings(), mine).layout.tiersOnTop)
    }

    @Test fun theFirstStartChoiceIsAppliedWithTheEnvironment() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val app = AppState(scope)
            app.update { AppSettings() }
            assertTrue(app.settings.layout.labelsOnTop)
            choosePhonemesOnTop(app, false)
            assertFalse(app.settings.layout.labelsOnTop)
            // cards are picked, changed, the dialog goes back and forth: the choice stays
            for (id in listOf("studio", "labeling", "compact", "basic", "singing")) {
                app.applyEnvironment(id)
                assertFalse(app.settings.layout.labelsOnTop, id)
                assertTrue(app.settings.setupDone)
            }
            choosePhonemesOnTop(app, true)
            app.applyEnvironment("basic")
            assertTrue(app.settings.layout.labelsOnTop)
            app.applyEnvironment("studio")
            assertEquals("labels", laneOrder(app.settings.layout).first())
            // closing the dialog picks the basic environment: the choice stays as well
            choosePhonemesOnTop(app, false)
            app.applyEnvironment("basic")
            assertFalse(app.settings.layout.labelsOnTop)
            assertTrue(app.settings.layout.laneOrder.isEmpty())
        } finally {
            scope.cancel()
        }
    }
}
