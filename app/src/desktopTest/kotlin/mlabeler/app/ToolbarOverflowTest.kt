package mlabeler.app

import kotlinx.coroutines.*
import mlabeler.app.ui.EditorProbe
import java.io.File
import java.nio.file.Files
import kotlin.test.*

/**
 * The overflow menu: how many toolbar groups give way at each window size (build/ux-shots/toolbar/collapsed.txt).
 * The default style fits the usual window without any, a narrow window puts some into the menu instead of
 * scrolling the bar sideways.
 */
class ToolbarOverflowTest {
    private val shots = ToolbarShotsTest()

    /** The groups of the bar that went into the overflow menu in the last frame of [name]. */
    private fun collapsed(root: File, name: String, width: Int, height: Int, settings: mlabeler.app.state.AppSettings): Int = runBlocking {
        // into a folder of its own: this measures, it does not add to the pictures
        val throwaway = Files.createTempDirectory("mlabeler-overflow-").toFile()
        try {
            shots.shoot(root, throwaway, name, width, height, settings)
            EditorProbe.collapsed
        } finally {
            throwaway.deleteRecursively()
        }
    }

    @Test fun groupsGiveWayInsteadOfScrolling() = runBlocking {
        val root = Files.createTempDirectory("mlabeler-overflow-src-").toFile()
        val here = File(System.getProperty("user.dir")).absoluteFile
        val out = (if (here.name == "app") here.parentFile else here).resolve("build/ux-shots/toolbar").also { it.mkdirs() }
        val report = File(out, "collapsed.txt")
        try {
            shots.writeFolder(root)
            val sizes = listOf(
                "1366x768-en" to (1366 to 768),
                "1920x1080-en" to (1920 to 1080),
                "labelled-1366x768-en" to (1366 to 768),
                "narrow-1000x700-en" to (1000 to 700),
                "narrow-720x700-en" to (720 to 700),
                "labelled-narrow-1000x700-en" to (1000 to 700),
            )
            val counts = sizes.associate { (name, wh) ->
                val settings = if (name.startsWith("labelled")) shots.labelled("en") else shots.quiet("en")
                name to collapsed(root, name, wh.first, wh.second, settings)
            }
            report.writeText(counts.entries.joinToString("\n") { (name, n) -> "$name: $n groups in the overflow menu" } + "\n")
            assertEquals(0, counts["1366x768-en"], "the default style fits the usual window")
            assertEquals(0, counts["1920x1080-en"], "and a wide one")
            assertEquals(0, counts["narrow-1000x700-en"], "the icon bar still fits at 1000 px")
            assertTrue((counts["narrow-720x700-en"] ?: 0) > 0, "a narrow window puts groups into the menu instead of scrolling")
            assertTrue((counts["labelled-narrow-1000x700-en"] ?: 0) > 0, "the labelled style is wider, so it gives way sooner")
        } finally {
            root.deleteRecursively()
            File(Platform.dataDir(), "settings.json").delete()
        }
    }

    /**
     * The bar as on a phone or tablet: big labelled buttons, the size dropdown, the menu button instead of the menu
     * bar, at the interface [scale].
     */
    private fun touch(language: String, scale: Float) = shots.labelled(language).let {
        it.copy(scale = scale, menuBar = false, toolbar = it.toolbar.copy(groups = mlabeler.app.state.ToolbarGroups.simple, labels = true, big = true, scaleButton = true))
    }

    /** Controls of the top bar whose bounds cross, or that stick out of the window, in the last frame of [name]. */
    private fun clashes(root: File, out: File, name: String, width: Int, height: Int, settings: mlabeler.app.state.AppSettings): List<String> = runBlocking {
        EditorProbe.bar.clear()
        EditorProbe.recordBar = true
        var bar = emptyMap<String, androidx.compose.ui.geometry.Rect>()
        var hidden = 0
        try {
            // taken while the last frame is still on: closing the scene takes every control out of the probe
            shots.shoot(root, out, name, width, height, settings, inspect = { bar = EditorProbe.bar.toMap(); hidden = EditorProbe.collapsed })
        } finally {
            EditorProbe.recordBar = false
            EditorProbe.bar.clear()
        }
        assertTrue(bar.size >= 5, "$name: the probe saw the bar's controls (${bar.keys})")
        val bad = mutableListOf<String>()
        for ((id, r) in bar) if (r.left < -0.5f || r.right > width + 0.5f) bad += "$name: $id at $r is outside the window"
        val ids = bar.keys.sorted()
        for (i in ids.indices) for (j in i + 1 until ids.size) {
            val a = bar.getValue(ids[i])
            val b = bar.getValue(ids[j])
            // more than half a pixel of shared area each way: touching edges are fine
            val w = minOf(a.right, b.right) - maxOf(a.left, b.left)
            val h = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
            if (w > 0.5f && h > 0.5f) bad += "$name: ${ids[i]} $a overlaps ${ids[j]} $b"
        }
        // a group that gave way is in the menu, and the menu is on the bar: on the emulator once neither the
        // editing tools nor "⋯ More" were there, with a quarter of the bar empty (the time readout kept its room)
        if (hidden > 0 && "more" !in bar) bad += "$name: $hidden groups left the bar and there is no \"more\" menu for them (${bar.keys.sorted()})"
        bad
    }

    /**
     * No two controls of the top bar share a place, whatever gives way into the overflow menu: on the emulator the
     * bar's "⋯ More" once stood on top of the size dropdown. Groups that gave way are always reachable from the bar's
     * own "⋯ More". The emulator frame (Mintaka_QA_API26: 1920 x 1080 px at
     * 420 dpi, so 731 x 411 dp, and 80% interface size, so the bar is laid out in 914 x 514) goes into
     * build/ux-shots/toolbar with the other pictures.
     */
    @Test fun barControlsNeverOverlap() = runBlocking {
        val root = Files.createTempDirectory("mlabeler-fit-src-").toFile()
        val throwaway = Files.createTempDirectory("mlabeler-fit-").toFile()
        val here = File(System.getProperty("user.dir")).absoluteFile
        val out = (if (here.name == "app") here.parentFile else here).resolve("build/ux-shots/toolbar").also { it.mkdirs() }
        try {
            shots.writeFolder(root)
            val bad = mutableListOf<String>()
            // the tests draw at 1 px per dp, so the window is the emulator's size in dp; the interface size (80%)
            // is applied inside, as on the device
            val dpW = 1920 * 160 / 420
            val dpH = 1080 * 160 / 420
            for (lang in listOf("en", "ru")) bad += clashes(root, out, "emulator-1920x1080-420dpi-80-$lang", dpW, dpH, touch(lang, 0.8f))
            // the same emulator at 100%: the bar is 731 dp wide, and the time readout kept its whole room for a
            // selection while it showed "–", so the editing tools left the bar and "⋯ More" did not fit after them
            for (lang in listOf("en", "ru")) bad += clashes(root, out, "emulator-1920x1080-420dpi-100-$lang", dpW, dpH, touch(lang, 1f))
            // a long file name takes up to half the bar: it is cut short so the right zone keeps its menu
            val long = Files.createTempDirectory("mlabeler-fit-long-").toFile()
            try {
                shots.writeFolder(long, listOf("a_very_long_recording_name_of_the_singer_take_02", "b"))
                for (scale in listOf(1f, 0.8f)) for (w in 700..1300 step 50) bad += clashes(long, throwaway, "long-touch-$scale-$w", w, 600, touch("en", scale))
                for (w in 700..1300 step 100) {
                    bad += clashes(long, throwaway, "long-labelled-$w", w, 600, shots.labelled("en"))
                    bad += clashes(long, throwaway, "long-quiet-$w", w, 600, shots.quiet("en"))
                    bad += clashes(long, throwaway, "long-quiet-menu-button-$w", w, 600, shots.quiet("en").copy(menuBar = false))
                }
            } finally {
                long.deleteRecursively()
            }
            // the same bar across widths, where groups give way one by one, and the computer's styles
            // from 700: a narrower window is the compact editor, with no top bar
            for (w in 700..1500 step 25) bad += clashes(root, throwaway, "touch-$w", w, 600, touch("en", 1f))
            for (w in 700..1500 step 100) {
                bad += clashes(root, throwaway, "labelled-$w", w, 700, shots.labelled("en"))
                bad += clashes(root, throwaway, "quiet-$w", w, 700, shots.quiet("en"))
            }
            assertTrue(bad.isEmpty(), "controls of the top bar overlap:\n" + bad.joinToString("\n"))
        } finally {
            root.deleteRecursively()
            throwaway.deleteRecursively()
            File(Platform.dataDir(), "settings.json").delete()
        }
    }
}
