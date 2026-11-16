package mlabeler.app

import mlabeler.app.state.AppSettings
import mlabeler.app.state.Environment
import mlabeler.app.state.Environments
import mlabeler.app.state.ToolbarGroups
import mlabeler.app.state.ToolbarSettings
import mlabeler.core.io.Workspace
import kotlin.test.*

/**
 * The quieter toolbar on computers (UX spec C5) reaches every user who never set the toolbar up, and leaves alone
 * a toolbar the user did set up. settings.json is read here as the version before C5 wrote it (fields equal to
 * that version's defaults were left out).
 */
class ToolbarSettingsTest {
    private fun read(json: String): AppSettings =
        Workspace.json.decodeFromString(AppSettings.serializer(), json).let { it.copy(toolbar = it.toolbar.withNewGroups()) }

    private fun write(s: AppSettings) = Workspace.json.encodeToString(AppSettings.serializer(), s)

    @Test fun theDefaultsOnAComputerAreNineSmallButtons() {
        val t = ToolbarSettings()
        assertEquals(ToolbarGroups.main, t.groups)
        assertFalse(t.labels)
        assertFalse(t.big)
        assertEquals("quiet", AppSettings().environment)
        // previous and next file, undo and redo, play, split and remove, ripple and linked
        assertEquals(listOf("files", "history", "play", "edit", "modes"), t.groups)
    }

    @Test fun settingsWithoutAToolbarGetTheNewDefaults() {
        val s = read("""{ "language": "en", "setupDone": true, "seenHelp": true }""")
        assertEquals(ToolbarSettings(), s.toolbar)
        assertEquals("quiet", s.environment)
        // and nothing about the toolbar is written back, so later defaults reach it too
        assertFalse("toolbar" in write(s))
    }

    @Test fun theOrderTheOldVersionWroteByItselfIsNoChoice() {
        // the version before C5 saved the full order on its own at the first start (no groups, names or size chosen)
        val s = read("""{ "setupDone": true, "toolbar": { "order": ["files","history","play","edit","modes","auto","quick","marks","view","zoom","extras"] } }""")
        assertEquals(ToolbarSettings(), s.toolbar)
        assertFalse("toolbar" in write(s))
    }

    @Test fun groupsTheUserChoseAreKeptWithTheButtonsTheyHad() {
        // the "labeling" environment of the old version: small labelled buttons (labels true was the default then)
        val s = read("""{ "environment": "labeling", "toolbar": { "groups": ["files","history","play","edit","modes","auto","quick","marks","zoom"], "big": false } }""")
        assertEquals(listOf("files", "save", "history", "play", "loop", "edit", "edit-more", "modes", "sound", "auto", "quick", "marks", "zoom"), s.toolbar.groups)
        assertTrue(s.toolbar.labels, "names under the buttons, as the old default")
        assertFalse(s.toolbar.big)
        assertEquals("labeling", s.environment)
        // and it still is that environment
        assertTrue(Environments.matches(s, Environments.byId("labeling")!!))
    }

    @Test fun namesTurnedOffKeepTheOldGroupsAndSize() {
        val s = read("""{ "toolbar": { "labels": false } }""")
        assertEquals(ToolbarGroups.simple, s.toolbar.groups)
        assertFalse(s.toolbar.labels)
        assertTrue(s.toolbar.big)
    }

    @Test fun groupsTheUserHidAndMovedStayHiddenAndMoved() {
        // marks were turned on, quick labelling off, zoom moved to the front
        val s = read("""{ "toolbar": { "groups": ["zoom","files","history","play","edit","modes","auto","marks"],
            "order": ["zoom","files","history","play","edit","modes","auto","quick","marks","view","extras"] } }""")
        assertEquals(listOf("zoom", "files", "save", "history", "play", "loop", "edit", "edit-more", "modes", "sound", "auto", "marks"), s.toolbar.groups)
        assertEquals(listOf("zoom", "files", "save", "history", "play", "loop", "edit", "edit-more", "modes", "sound", "auto", "quick", "marks", "view", "extras"), s.toolbar.order)
        assertTrue(s.toolbar.labels)
        assertTrue(s.toolbar.big)
    }

    @Test fun newSettingsKeepTheUsualRule() {
        // written now: only what differs from today's defaults, marked as new, read back as it was
        val mine = AppSettings(toolbar = ToolbarSettings(labels = true))
        val json = write(mine)
        assertTrue("\"v\"" in json)
        val back = read(json)
        assertEquals(mine.toolbar, back.toolbar)
        assertEquals(ToolbarGroups.main, back.toolbar.groups)
        // a toggled group writes the order; read back the same
        val toggled = AppSettings(toolbar = ToolbarSettings().toggled(ToolbarGroups.ZOOM, true))
        assertEquals(toggled.toolbar, read(write(toggled)).toolbar)
    }

    @Test fun anEnvironmentFileOfTheOldVersionKeepsItsButtons() {
        val e = Workspace.json.decodeFromString(Environment.serializer(),
            """{ "name": "mine", "layout": {}, "toolbar": { "groups": ["files","play","edit"] } }""")
        assertEquals(listOf("files", "save", "play", "loop", "edit", "edit-more"), e.toolbar.groups)
        assertTrue(e.toolbar.labels)
        assertTrue(e.toolbar.big)
    }

    @Test fun theBasicEnvironmentLooksAsBefore() {
        val b = Environments.byId("basic")!!.env.toolbar
        assertEquals(ToolbarGroups.withSplitParts(ToolbarGroups.simpleBefore), b.groups)
        assertTrue(b.labels)
        assertTrue(b.big)
        // the quiet one has the default toolbar: a new user who takes it starts with the defaults
        assertEquals(ToolbarSettings(), Environments.byId("quiet")!!.env.toolbar)
        assertTrue(Environments.matches(Environments.apply(AppSettings(), Environments.byId("quiet")!!), Environments.byId("quiet")!!))
    }
}
