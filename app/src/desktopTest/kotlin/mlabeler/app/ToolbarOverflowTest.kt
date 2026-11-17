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
}
