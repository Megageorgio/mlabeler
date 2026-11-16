package mlabeler.app

import kotlinx.coroutines.*
import mlabeler.app.state.AppState
import mlabeler.app.state.EditorState
import mlabeler.core.audio.Audio
import mlabeler.core.audio.Wav
import mlabeler.core.io.*
import mlabeler.core.model.IntervalTier
import mlabeler.core.model.LabelDoc
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.*

/**
 * Nothing that touches the disk for the labels runs on the UI thread (UX spec A8), and a file's save always
 * reaches the disk before that file is read again.
 *
 * How it is checked: the file system under the workspace notes the thread of every call (and may hold a write
 * back), so "was the UI thread ever used" is a plain list of names. The UI thread here is Dispatchers.Main,
 * which in these tests is a single Swing/AWT thread named "AWT-EventQueue-…".
 */
class BackgroundIoTest {
    private class Watcher(val delayWrites: Boolean = false) : FileSystem by PlatformFs {
        val threads = ConcurrentLinkedQueue<String>()
        val writes = ConcurrentLinkedQueue<String>()
        @Volatile var hold = false

        private fun note(what: String) { threads += what + " on " + Thread.currentThread().name }
        fun threadsFor(what: String) = threads.filter { it.startsWith("$what ") }.map { it.substringAfter(" on ") }
        fun onUi(what: String) = threadsFor(what).filter { it.startsWith("AWT-EventQueue") }

        override fun read(path: String): ByteArray {
            if (isLabels(path)) note("read")
            return PlatformFs.read(path)
        }
        override fun write(path: String, bytes: ByteArray) {
            if (isLabels(path)) {
                note("write")
                writes += Paths.name(path)
                // a slow disk: the write is still going when the next file is opened
                if (delayWrites && hold) Thread.sleep(400)
            }
            PlatformFs.write(path, bytes)
        }
        override fun lastModified(path: String): Long {
            if (isLabels(path) || Paths.ext(path) == "wav") note("lastModified")
            return PlatformFs.lastModified(path)
        }
        private fun isLabels(path: String) = Paths.ext(path) in setOf("lab", "TextGrid", "txt")
    }

    private fun doc(text: String) = LabelDoc(listOf(IntervalTier("phones", listOf(0.0, 0.5, 1.0), listOf(text, "SP"))))

    private suspend fun openFolder(root: java.io.File, fs: FileSystem, scope: CoroutineScope): EditorState {
        val app = withContext(Dispatchers.Main) { AppState(scope) }
        val ws = Workspace(root.path, fs)
        return withContext(Dispatchers.Main) {
            EditorState(ws, app, scope).also { ed ->
                ed.scan()
            }
        }
    }

    @Test fun switchingFilesWritesAndReadsLabelsOffTheUiThread() = runBlocking {
        val root = Files.createTempDirectory("mlabeler-bgio-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val fs = Watcher(delayWrites = true)
        try {
            for (name in listOf("a", "b")) {
                root.resolve("$name.wav").writeBytes(Wav.encode16(Audio(8000, FloatArray(8000))))
                root.resolve("$name.lab").writeText(mlabeler.core.format.HtkLab.write(doc(name)))
            }
            val ed = openFolder(root, fs, scope)
            withTimeout(20000) { while (withContext(Dispatchers.Main) { ed.loading || ed.doc == null }) delay(10) }
            assertEquals("a.wav", Paths.name(ed.item!!.audioPath))

            // changed, then another file is opened: the labels of "a" are written in the background
            fs.hold = true
            fs.threads.clear()
            fs.writes.clear()
            withContext(Dispatchers.Main) {
                ed.updateDoc { doc("changed") }
                ed.open(1)
            }
            withTimeout(20000) { while (withContext(Dispatchers.Main) { ed.loading || ed.item?.id != "b.wav" }) delay(10) }
            withTimeout(20000) { while (withContext(Dispatchers.Main) { ed.labelsDirty || ed.histories["a.wav"]?.dirty == true }) delay(10) }

            assertEquals(emptyList(), fs.onUi("write"), "labels were written on the UI thread")
            assertEquals(emptyList(), fs.onUi("read"), "labels were read on the UI thread")
            assertEquals(emptyList(), fs.onUi("lastModified"), "file times were read on the UI thread")
            assertTrue(fs.writes.contains("a.lab"), "the file left behind was not written: " + fs.writes)
            assertTrue(root.resolve("a.lab").readText().contains("changed"))

            // back to "a": its labels are read after its write, so the change is there
            fs.hold = false
            withContext(Dispatchers.Main) { ed.histories.remove("a.wav"); ed.open(0) }
            withTimeout(20000) { while (withContext(Dispatchers.Main) { ed.loading || ed.item?.id != "a.wav" }) delay(10) }
            withContext(Dispatchers.Main) {
                assertEquals("changed", (ed.doc!!.tiers[0] as IntervalTier).texts[0], "the file was read before its save landed")
            }
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test fun theFileWatchAsksTheDiskOffTheUiThread() = runBlocking {
        val root = Files.createTempDirectory("mlabeler-watch-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val fs = Watcher()
        try {
            root.resolve("a.wav").writeBytes(Wav.encode16(Audio(8000, FloatArray(8000))))
            root.resolve("a.lab").writeText(mlabeler.core.format.HtkLab.write(doc("a")))
            val ed = openFolder(root, fs, scope)
            withTimeout(20000) { while (withContext(Dispatchers.Main) { ed.loading || ed.doc == null }) delay(10) }
            fs.threads.clear()

            // the labels changed by another program: the watch notices and reloads them, without the UI thread
            Thread.sleep(1100)
            root.resolve("a.lab").writeText(mlabeler.core.format.HtkLab.write(doc("outside")))
            withContext(Dispatchers.Main) { ed.watch() }
            withTimeout(20000) {
                while (withContext(Dispatchers.Main) { (ed.doc!!.tiers[0] as IntervalTier).texts[0] != "outside" }) {
                    delay(20)
                    withContext(Dispatchers.Main) { ed.watch() }
                }
            }
            assertEquals(emptyList(), fs.onUi("lastModified"), "the watch asked the disk on the UI thread")
            assertEquals(emptyList(), fs.onUi("read"), "the watch read labels on the UI thread")
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test fun aSlowCheckScriptDoesNotBlockTheUiThread() = runBlocking {
        val root = Files.createTempDirectory("mlabeler-checks-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        try {
            root.resolve("a.wav").writeBytes(Wav.encode16(Audio(8000, FloatArray(8000))))
            root.resolve("a.lab").writeText(mlabeler.core.format.HtkLab.write(doc("a")))
            val checks = root.resolve(".mlabeler/checks").apply { mkdirs() }
            // a script that takes a good while: on the UI thread it would freeze the window
            checks.resolve("slow.js").writeText(
                "var n = 0; for (var i = 0; i < 4000000; i++) n += i % 7; warn(0, 0, 'slow ' + n)")
            val ed = openFolder(root, Watcher(), scope)
            withTimeout(20000) { while (withContext(Dispatchers.Main) { ed.loading || ed.doc == null }) delay(10) }
            withTimeout(20000) { while (withContext(Dispatchers.Main) { ed.checkScripts.isEmpty() }) delay(10) }

            // the UI thread counts while the script runs: it must keep going
            var ticks = 0
            val ticker = scope.launch { while (isActive) { ticks++; delay(5) } }
            withContext(Dispatchers.Main) { ed.updateDoc { doc("again") } }
            withTimeout(30000) { while (withContext(Dispatchers.Main) { ed.problems.none { it.kind == mlabeler.core.check.Problem.Kind.Script } }) delay(20) }
            ticker.cancel()
            assertTrue(ticks > 20, "the UI thread stopped while the check script ran (ticks: $ticks)")
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test fun aLateCheckResultForOlderLabelsIsDropped() = runBlocking {
        val root = Files.createTempDirectory("mlabeler-late-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        try {
            root.resolve("a.wav").writeBytes(Wav.encode16(Audio(8000, FloatArray(8000))))
            root.resolve("a.lab").writeText(mlabeler.core.format.HtkLab.write(doc("a")))
            val checks = root.resolve(".mlabeler/checks").apply { mkdirs() }
            // every run reports the first label it was given, so the test can tell which document a result is for
            checks.resolve("name.js").writeText("warn(0, 0, 'for ' + labels[0].intervals[0].text)")
            val ed = openFolder(root, Watcher(), scope)
            withTimeout(20000) { while (withContext(Dispatchers.Main) { ed.loading || ed.doc == null }) delay(10) }
            withTimeout(20000) { while (withContext(Dispatchers.Main) { ed.checkScripts.isEmpty() }) delay(10) }
            // two changes in a row: the first run is cancelled, and in any case its result names older labels
            withContext(Dispatchers.Main) { ed.updateDoc { doc("first") } }
            withContext(Dispatchers.Main) { ed.updateDoc { doc("second") } }
            withTimeout(20000) { while (withContext(Dispatchers.Main) { ed.problems.none { it.kind == mlabeler.core.check.Problem.Kind.Script } }) delay(20) }
            // and it stays this way: nothing older turns up later
            delay(500)
            val details = withContext(Dispatchers.Main) { ed.problems.filter { it.kind == mlabeler.core.check.Problem.Kind.Script }.map { it.detail } }
            assertEquals(listOf("for second"), details)
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }
}
