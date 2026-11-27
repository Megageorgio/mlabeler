package mlabeler.core

import mlabeler.core.check.CheckSettings
import mlabeler.core.check.Checks
import mlabeler.core.check.Problem
import mlabeler.core.io.Workspace
import mlabeler.core.model.IntervalTier
import mlabeler.core.model.LabelDoc
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Kinds of problems turned off ("Turn off all such checks") are not looked for; the others stay as they were. */
class DisabledChecksTest {
    // an empty part, a too short one, an unknown phoneme, two same pauses, a space inside a phoneme
    private val doc = LabelDoc(listOf(IntervalTier("phones", listOf(0.0, 0.5, 0.502, 0.9, 1.0, 1.4, 1.8, 2.2), listOf("SP", "a", "", "q", "SP", "SP", "a i"))))
    private val base = CheckSettings(phonemeSet = setOf("a", "i"), pauseAtEdges = true)

    private fun kinds(s: CheckSettings) = Checks.run(doc, s).map { it.kind }.toSet()

    @Test fun offKindsAreNotFoundAndTheOthersAre() {
        val all = kinds(base)
        assertTrue(setOf(Problem.Kind.Empty, Problem.Kind.Short, Problem.Kind.UnknownPhoneme, Problem.Kind.TwoPauses, Problem.Kind.SpaceInPhoneme,
            Problem.Kind.NoPauseAtEdge, Problem.Kind.BelowFrame).all { it in all }, all.toString())
        val off = base.disable(Problem.Kind.Short).disable(Problem.Kind.TwoPauses)
        assertEquals(all - Problem.Kind.Short - Problem.Kind.TwoPauses, kinds(off))
        // the problems of the kinds still on are the very same
        assertEquals(Checks.run(doc, base).filter { it.kind != Problem.Kind.Short && it.kind != Problem.Kind.TwoPauses }, Checks.run(doc, off))
        assertEquals(listOf(Problem.Kind.Short, Problem.Kind.TwoPauses), off.disabledKinds())
        // every kind off: nothing at all
        val none = Problem.Kind.entries.fold(base) { s, k -> s.disable(k) }
        assertEquals(emptyList(), Checks.run(doc, none))
    }

    @Test fun turningBackOnOneOrAll() {
        val off = base.disable(Problem.Kind.Short).disable(Problem.Kind.Empty)
        assertEquals(setOf("Empty"), off.enable(Problem.Kind.Short).disabled)
        assertEquals(emptySet(), off.enable(null).disabled)
        assertEquals(Checks.run(doc, base), Checks.run(doc, off.enable(null)))
    }

    @Test fun settingsWithoutTheListStillReadAndUnknownNamesAreIgnored() {
        val old = Workspace.json.decodeFromString(CheckSettings.serializer(), """{ "minDurationMs": 20.0, "diffsinger": false }""")
        assertEquals(emptySet(), old.disabled)
        assertEquals(20.0, old.minDurationMs)
        val written = Workspace.json.encodeToString(CheckSettings.serializer(), base.disable(Problem.Kind.Long))
        assertEquals(setOf("Long"), Workspace.json.decodeFromString(CheckSettings.serializer(), written).disabled)
        // a kind this version doesn't know (removed or from a newer one) changes nothing
        val unknown = CheckSettings(disabled = setOf("SomethingNew"))
        assertEquals(emptyList(), unknown.disabledKinds())
        assertEquals(Checks.run(doc, CheckSettings()), Checks.run(doc, unknown))
    }
}
