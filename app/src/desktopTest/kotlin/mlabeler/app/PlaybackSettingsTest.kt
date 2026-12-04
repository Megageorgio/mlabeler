package mlabeler.app

import mlabeler.app.state.AppSettings
import mlabeler.app.state.EditSettings
import mlabeler.app.state.ViewSettings
import mlabeler.core.io.Workspace
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaybackSettingsTest {
    private fun read(text: String) = Workspace.json.decodeFromString(AppSettings.serializer(), text)
    private fun write(s: AppSettings) = Workspace.json.encodeToString(AppSettings.serializer(), s)

    @Test fun defaultsAreTheTopOfTheSpectrogramAt24kAndFadesOn() {
        assertEquals(24000f, ViewSettings().maxFreq)
        assertTrue(EditSettings().playbackFades)
    }

    @Test fun anOldSettingsFileWithoutTheNewKeysReadsWithTheDefaults() {
        val s = read("{\"edit\":{\"volume\":0.5},\"view\":{\"brightness\":0.1}}")
        assertEquals(0.5f, s.edit.volume)
        assertTrue(s.edit.playbackFades)
        assertEquals(24000f, s.view.maxFreq)
        assertEquals(0.1f, s.view.brightness)
    }

    @Test fun aSavedHighestFrequencyAndSwitchSurviveTheNewDefaults() {
        val saved = write(AppSettings().copy(view = ViewSettings(maxFreq = 8000f), edit = EditSettings(playbackFades = false)))
        assertTrue("8000" in saved, saved)
        val back = read(saved)
        assertEquals(8000f, back.view.maxFreq)
        assertFalse(back.edit.playbackFades)
    }

    @Test fun valuesEqualToTheDefaultsAreNotWritten() {
        // files are written without default values: a file of a user who never touched the slider has no maxFreq,
        // so he follows the new default, and one who set 8000 keeps it (see the test above)
        assertFalse("maxFreq" in write(AppSettings()))
    }
}
