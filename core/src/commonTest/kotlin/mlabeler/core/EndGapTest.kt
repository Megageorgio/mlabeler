package mlabeler.core

import mlabeler.core.edit.Edits
import mlabeler.core.model.IntervalTier
import mlabeler.core.model.LabelDoc
import kotlin.test.*

/** No sliver of an empty label at the end of the sound, and one pause instead of several identical ones in a row. */
class EndGapTest {
    private fun tier(vararg parts: Pair<Double, String>) =
        IntervalTier("phones", listOf(0.0) + parts.map { it.first }, parts.map { it.second })

    @Test fun aRoundingGapAtTheEndIsNotAnEmptyLabel() {
        val t = IntervalTier.fromIntervals("phones", listOf(Triple(0.0, 0.5, "a"), Triple(0.5, 0.99995, "k")), 1.0)
        assertEquals(listOf("a", "k"), t.texts)
        assertEquals(1.0, t.end)
        val fitted = Edits.fitToDuration(LabelDoc(listOf(tier(0.5 to "a", 0.99995 to "k"))), 1.0).tiers[0] as IntervalTier
        assertEquals(listOf("a", "k"), fitted.texts)
        assertEquals(1.0, fitted.end)
    }

    @Test fun aRealGapAtTheEndStaysAPause() {
        val t = IntervalTier.fromIntervals("phones", listOf(Triple(0.0, 0.5, "a")), 1.0)
        assertEquals(listOf("a", ""), t.texts)
        val fitted = Edits.fitToDuration(LabelDoc(listOf(tier(0.5 to "a"))), 1.0).tiers[0] as IntervalTier
        assertEquals(listOf("a", ""), fitted.texts)
    }

    @Test fun identicalPausesInARowBecomeOne() {
        val t = tier(0.1 to "SP", 0.4 to "SP", 0.5 to "AP", 0.6 to "a", 0.7 to "a", 0.8 to "sp", 1.0 to "SP")
            .copy(confidence = listOf(0.1f, 0.9f, 0.5f, 0.6f, 0.7f, 0.2f, 0.8f))
        val m = Edits.mergeRepeatedPauses(t)
        assertEquals(listOf("SP", "AP", "a", "a", "sp"), m.texts)
        assertEquals(listOf(0.0, 0.4, 0.5, 0.6, 0.7, 1.0), m.bounds)
        assertEquals(listOf<Float?>(0.9f, 0.5f, 0.6f, 0.7f, 0.8f), m.confidence)
        val plain = tier(0.5 to "SP", 1.0 to "a")
        assertSame(plain, Edits.mergeRepeatedPauses(plain))
    }
}
