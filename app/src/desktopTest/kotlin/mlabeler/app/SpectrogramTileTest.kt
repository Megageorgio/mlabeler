package mlabeler.app

import androidx.compose.ui.graphics.Color
import mlabeler.app.ui.SpecTile
import mlabeler.app.ui.lut
import mlabeler.app.ui.spectrogramTile
import mlabeler.core.dsp.Spectrogram
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertTrue

/** Scrolling and side panels opening must not render the spectrogram again for every frame. */
class SpectrogramTileTest {
    private val sr = 16000
    private val spec = Spectrogram.compute(FloatArray(10 * sr) { (0.5 * sin(2 * PI * 220 * it / sr)).toFloat() }, sr)
    private val colors = lut(List(3) { Color(it * 100, it * 100, 255) }, 0f, 1f)

    private fun renders(frames: Int, view: (Int) -> Triple<Double, Double, Int>): Int {
        val cache = arrayOfNulls<SpecTile>(1)
        var last: SpecTile? = null
        var n = 0
        for (f in 0 until frames) {
            val (start, pps, w) = view(f)
            val tile = spectrogramTile(cache, spec, spec.ready, start, pps, w, 8000f, colors)!!
            assertTrue(tile.columnAt(start, w) >= 0, "frame $f: the strip doesn't cover the view")
            if (tile !== last) n++
            last = tile
        }
        return n
    }

    @Test
    fun scrollingReusesTheStrip() {
        // 3 s at 60 fps, 8 px a frame over a 2560 px view
        val n = renders(180) { f -> Triple(1.0 + f * 8 / 400.0, 400.0, 2560) }
        assertTrue(n <= 3, "$n renders")
    }

    @Test
    fun aPanelOpeningOrClosingReusesTheStrip() {
        // the timeline grows from 1600 to 2200 px and shrinks back while the view stays
        val n = renders(40) { f -> Triple(2.0, 300.0, 1600 + (if (f < 20) f else 40 - f) * 30) }
        assertTrue(n <= 2, "$n renders")
    }

    @Test
    fun zoomingRendersEachFrame() {
        val n = renders(10) { f -> Triple(2.0, 300.0 * (1 + f * 0.1), 1600) }
        assertTrue(n == 10, "$n renders")
    }
}
