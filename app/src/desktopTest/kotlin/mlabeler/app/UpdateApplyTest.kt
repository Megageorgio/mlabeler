package mlabeler.app

import mlabeler.app.state.Updater
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Putting an update in place on Windows 7 and 8.1 (UpdateApply, the Java helper) and the shared folder swap. */
class UpdateApplyTest {
    private val windows = System.getProperty("os.name").orEmpty().startsWith("Windows")
    private val temp = mutableListOf<File>()

    @AfterTest
    fun cleanUp() { temp.forEach { it.deleteRecursively() } }

    /** A temporary folder whose name has spaces, brackets, & ^ %, a comma and Cyrillic letters in it. */
    private fun oddDir(): File {
        val base = Files.createTempDirectory("mlu").toFile().also { temp += it }
        val name = if (windows) "Мои программы (x86) & 100% ^up, тест" else "Мои программы (x86) & 100% ^up, тест"
        return File(base, name).also { it.mkdirs() }
    }

    private fun File.put(rel: String, text: String) = File(this, rel).also { it.parentFile.mkdirs(); it.writeText(text) }
    private fun File.text(rel: String) = File(this, rel).readText()

    /** An installed old version with the user's things beside it. */
    private fun oldInstall(dir: File) {
        dir.put("app/mlabeler-old.jar", "old app")
        dir.put("runtime/bin/javaw.exe", "old java")
        dir.put("natives/skiko.dll", "old skiko")
        dir.put("mLabeler.exe", "old exe")
        dir.put(UpdateApply.LEGACY_START, "old cmd")
        dir.put("portable", "mine")
        dir.put("data/settings.json", "{\"theme\":\"mine\"}")
        dir.put("toolkit/model.bin", "model")
    }

    /** A new version as it is unpacked into <updates>\<tag>\mLabeler. */
    private fun newVersion(root: File) {
        root.put("app/mlabeler-new.jar", "new app")
        root.put("runtime/bin/javaw.exe", "new java")
        root.put("natives/skiko.dll", "new skiko")
        root.put("mLabeler.exe", "new exe")
        root.put(UpdateApply.LEGACY_START, "new cmd")
        root.put("portable", "theirs")
    }

    private fun assertOld(dir: File) {
        assertEquals("old app", dir.text("app/mlabeler-old.jar"))
        assertFalse(File(dir, "app/mlabeler-new.jar").exists())
        assertEquals("old java", dir.text("runtime/bin/javaw.exe"))
        assertEquals("old skiko", dir.text("natives/skiko.dll"))
        assertUserThingsKept(dir)
        assertNoSpares(dir)
    }

    private fun assertNew(dir: File) {
        assertEquals("new app", dir.text("app/mlabeler-new.jar"))
        assertFalse(File(dir, "app/mlabeler-old.jar").exists(), "the old app folder is replaced, not merged")
        assertEquals("new java", dir.text("runtime/bin/javaw.exe"))
        assertEquals("new skiko", dir.text("natives/skiko.dll"))
        assertEquals("new exe", dir.text("mLabeler.exe"))
        assertEquals("new cmd", dir.text(UpdateApply.LEGACY_START))
        assertUserThingsKept(dir)
        assertNoSpares(dir)
    }

    private fun assertUserThingsKept(dir: File) {
        assertEquals("mine", dir.text("portable"))
        assertEquals("{\"theme\":\"mine\"}", dir.text("data/settings.json"))
        assertEquals("model", dir.text("toolkit/model.bin"))
    }

    private fun assertNoSpares(dir: File) {
        for (d in UpdateSwap.parts) {
            assertFalse(File(dir, "$d.new").exists(), "$d.new left")
            assertFalse(File(dir, "$d.old").exists(), "$d.old left")
        }
    }

    @Test
    fun swapPutsTheNewFoldersInPlace() {
        val base = oddDir()
        val dst = File(base, "mLabeler").also { oldInstall(it) }
        val src = File(base, "update/v9.0.0/mLabeler").also { newVersion(it) }
        UpdateSwap.swap(src, dst, retries = 2, pauseMillis = 10)
        assertNew(dst)
    }

    @Test
    fun aFailedCopyLeavesTheOldVersionAsItWas() {
        val base = oddDir()
        val dst = File(base, "mLabeler").also { oldInstall(it) }
        val src = File(base, "update/v9.0.0/mLabeler").also { newVersion(it) }
        val e = assertFailsWith<IOException> {
            UpdateSwap.swap(src, dst, retries = 2, pauseMillis = 10, copyDir = { from, to ->
                if (from.name == "runtime") { to.mkdirs(); File(to, "half").writeText("x"); throw IOException("disk full") }
                UpdateSwap.copyTree(from, to)
            })
        }
        assertTrue("runtime" in e.message.orEmpty() && "disk full" in e.message.orEmpty(), e.message)
        assertOld(dst)
        assertEquals("old exe", dst.text("mLabeler.exe"))
    }

    @Test
    fun aSwapThatFailsHalfWayPutsTheOldFoldersBack() {
        val base = oddDir()
        val dst = File(base, "mLabeler").also { oldInstall(it) }
        val src = File(base, "update/v9.0.0/mLabeler").also { newVersion(it) }
        assertFailsWith<IOException> {
            UpdateSwap.swap(src, dst, retries = 2, pauseMillis = 10, move = { from, to ->
                if (from.name == "natives.new") throw IOException("in use")
                UpdateSwap.move(from, to)
            })
        }
        assertOld(dst)
    }

    @Test
    fun aFolderInUseIsTriedAgain() {
        val base = oddDir()
        val dst = File(base, "mLabeler").also { oldInstall(it) }
        val src = File(base, "update/v9.0.0/mLabeler").also { newVersion(it) }
        var refused = 0
        UpdateSwap.swap(src, dst, retries = 5, pauseMillis = 10, move = { from, to ->
            if (from.name == "runtime" && refused < 3) { refused++; throw IOException("in use") }
            UpdateSwap.move(from, to)
        })
        assertEquals(3, refused)
        assertNew(dst)
    }

    @Test
    fun leftoversKeepTheReadyUpdateAndTheLog() {
        val updates = File(oddDir(), "update")
        updates.put("update.log", "x")
        updates.put("ready", "v9.0.0\n")
        updates.put("v9.0.0/mLabeler/app/a.jar", "new")
        updates.put("v8.0.0/mLabeler/app/a.jar", "installed earlier")
        updates.put("helper-123/0-app.jar", "copy")
        updates.put("v7.zip", "unfinished")
        assertEquals(setOf("v8.0.0", "helper-123", "v7.zip"), UpdateSwap.leftovers(updates).map { it.name }.toSet())
        File(updates, "ready").delete()
        assertEquals(setOf("v9.0.0", "v8.0.0", "helper-123", "v7.zip"), UpdateSwap.leftovers(updates).map { it.name }.toSet())
    }

    @Test
    fun theHelperIsFoundInTheJarsOfARelease() {
        val app = File(oddDir(), "app").also { it.mkdirs() }
        fun jar(name: String, vararg entries: String) = java.util.zip.ZipOutputStream(File(app, name).outputStream()).use { z ->
            for (e in entries) { z.putNextEntry(java.util.zip.ZipEntry(e)); z.write(1); z.closeEntry() }
        }
        jar("kotlin-stdlib.jar", "kotlin/Unit.class")
        assertFalse(UpdateSwap.hasHelper(app))
        jar("app-desktop.jar", "mlabeler/app/MainKt.class", UpdateApply.CLASS_ENTRY)
        assertTrue(UpdateSwap.hasHelper(app))
    }

    @Test
    fun theStartCommandKeepsOddPathsWhole() {
        val base = oddDir()
        val updates = File(base, "update")
        val dir = File(base, "mLabeler")
        val javaw = File(updates, "v9.0.0\\mLabeler\\runtime\\bin\\javaw.exe")
        val cmd = UpdateSwap.helperCommand(javaw, "v9.0.0\\mLabeler\\app\\*", 4242, updates, dir, restart = true)
        assertEquals(javaw.path, cmd.first())
        // the contract: ... -cp <class path> mlabeler.app.UpdateApply <pid> <updates> <install dir> <0|1>
        val i = cmd.indexOf("-cp")
        assertEquals(listOf("v9.0.0\\mLabeler\\app\\*", "mlabeler.app.UpdateApply", "4242", updates.path, dir.path, "1"), cmd.drop(i + 1))
        assertTrue(cmd.subList(1, i).all { it.startsWith("-") }, "only JVM options before the class path: $cmd")
        assertEquals("0", UpdateSwap.helperCommand(javaw, "x", 1, updates, dir, restart = false).last())
        // the .cmd goes through the environment, so its path is never parsed by cmd.exe
        assertEquals(listOf("cmd.exe", "/d", "/c", "\"\"%MLABELER_UPDATE_START%\"\""), UpdateApply.legacyStartCommand())
    }

    @Test
    fun aFailureInTheLogIsShownAtTheNextStart() {
        assertEquals("copying runtime: disk full", Updater.installFailure("2026-11-27T10:00:00 installing v9 into C:\\x\r\n2026-11-27T10:00:01 update failed: copying runtime: disk full\r\n"))
        assertEquals("the program did not close", Updater.installFailure("2026-11-27T10:00:00 update not installed: the program did not close\n"))
        assertNull(Updater.installFailure("2026-11-27T10:00:00 update failed: x\n2026-11-27T10:05:00 updated to v9\n"))
        assertNull(Updater.installFailure(""))
    }

    @Test
    fun legacyWindowsGetsOnlyTheZip() {
        val assets = listOf(
            "mLabeler-0.2.0-windows-x64.msi" to "msi",
            "mLabeler-0.2.0-windows-x64-portable.zip" to "portable",
            "mLabeler-0.2.0-windows-x64.zip" to "zip",
        )
        assertEquals("zip", Updater.windowsZip(assets))
        assertNull(Updater.windowsZip(assets.filter { it.second != "zip" }), "no zip: the release page is opened instead")
    }

    // --- the helper as a separate process, as the program starts it ---

    private val javaExe = File(System.getProperty("java.home"), if (windows) "bin/java.exe" else "bin/java").path

    /** A short process standing for the program that is closing. */
    private fun shortProcess(): Process =
        (if (windows) ProcessBuilder("cmd.exe", "/c", "ping -n 3 127.0.0.1 >nul") else ProcessBuilder("sleep", "2")).start()

    /** Starts the helper on [classPath] (through an argument file: a test class path is too long for a command line). */
    private fun runHelper(classPath: String, pid: Long, updates: File, dir: File, restart: Boolean): Process {
        val args = Files.createTempFile("mlu-args", ".txt").toFile().also { temp += it }
        args.writeText("-cp\n\"" + classPath.replace("\\", "\\\\") + "\"\n", Charsets.UTF_8)
        val cmd = UpdateSwap.helperCommand(File(javaExe), "@" + args.path, pid, updates, dir, restart).toMutableList()
        // "-cp @file" isn't a thing: the class path comes from the file instead
        val i = cmd.indexOf("-cp"); cmd.removeAt(i)
        return ProcessBuilder(cmd).directory(updates).redirectErrorStream(true).start()
    }

    private fun fakeUpdate(base: File): Pair<File, File> {
        val dir = File(base, "mLabeler").also { oldInstall(it) }
        val updates = File(base, "update")
        newVersion(File(updates, "v9.0.0/mLabeler"))
        updates.put("ready", "v9.0.0")
        if (windows) {
            // the new start script only leaves a mark that it ran, in its own folder
            File(updates, "v9.0.0/mLabeler/" + UpdateApply.LEGACY_START).writeText("@echo off\r\necho started> \"%~dp0started.txt\"\r\n")
        }
        return dir to updates
    }

    private fun checkRun(helper: Process, program: Process, dir: File, updates: File, restart: Boolean) {
        val out = helper.inputStream.bufferedReader().readText()
        assertTrue(helper.waitFor(60, TimeUnit.SECONDS), "the helper did not finish")
        val log = runCatching { File(updates, "update.log").readText() }.getOrDefault("(no log)")
        assertEquals(0, helper.exitValue(), "helper: $out\nlog: $log")
        assertFalse(program.isAlive, "the helper went ahead before the program closed")
        assertTrue("updated to v9.0.0" in log, log)
        assertEquals("new app", dir.text("app/mlabeler-new.jar"))
        assertFalse(File(dir, "app/mlabeler-old.jar").exists())
        assertEquals("new java", dir.text("runtime/bin/javaw.exe"))
        assertUserThingsKept(dir)
        assertNoSpares(dir)
        assertFalse(File(updates, "ready").exists())
        if (restart) {
            val mark = File(dir, "started.txt")
            val until = System.currentTimeMillis() + 15_000
            while (!mark.exists() && System.currentTimeMillis() < until) Thread.sleep(100)
            assertTrue(mark.exists(), "the program was not started again; log: $log")
        }
    }

    @Test
    fun theHelperPutsTheUpdateInPlaceAfterTheProgramCloses() {
        val (dir, updates) = fakeUpdate(oddDir())
        val program = shortProcess()
        val helper = runHelper(System.getProperty("java.class.path"), program.pid(), updates, dir, restart = windows)
        checkRun(helper, program, dir, updates, restart = windows)
    }

    /** A release from before the helper: the program runs a copy of its own helper (only its jar and Kotlin's). */
    @Test
    fun aCopyOfTheHelperDoesItAlone() {
        val (dir, updates) = fakeUpdate(oddDir())
        val copies = copyHelperClasses(File(updates, "helper-1"))
        assertTrue(copies.isNotEmpty() && copies.size <= 2, "$copies")
        val program = shortProcess()
        // as the program gives it: relative to the update folder, the helper's working folder
        val helper = runHelper(copies.joinToString(File.pathSeparator) { updates.toPath().relativize(it.toPath()).toString() }, program.pid(), updates, dir, restart = false)
        checkRun(helper, program, dir, updates, restart = false)
    }

    @Test
    fun theHelperGivesUpWhenNothingIsReady() {
        val base = oddDir()
        val dir = File(base, "mLabeler").also { oldInstall(it) }
        val updates = File(base, "update").also { it.mkdirs() }
        var started = false
        assertFalse(UpdateApply.apply(0, updates, dir, restart = true, start = { started = true }))
        assertTrue("nothing to install" in File(updates, "update.log").readText())
        assertTrue(started, "the old version comes back")
        assertOld(dir)
    }

    @Test
    fun theHelperWaitsNoLongerThanItShould() {
        val base = oddDir()
        val (dir, updates) = fakeUpdate(base)
        val program = (if (windows) ProcessBuilder("cmd.exe", "/c", "ping -n 30 127.0.0.1 >nul") else ProcessBuilder("sleep", "30")).start()
        try {
            var started = false
            assertFalse(UpdateApply.apply(program.pid(), updates, dir, restart = true, waitMillis = 300, start = { started = true }))
            assertTrue("did not close" in File(updates, "update.log").readText())
            assertFalse(started, "no second copy while the program still runs")
            assertOld(dir)
        } finally {
            program.destroyForcibly()
        }
    }

    /** The real start of "mLabeler (Windows 7, 8.1).cmd" in a folder with an odd name. */
    @Test
    fun theStartScriptRunsFromAnOddFolder() {
        if (!windows) return // cmd.exe only
        val dir = oddDir()
        dir.put(UpdateApply.LEGACY_START, "@echo off\r\necho started> \"%~dp0started.txt\"\r\n")
        UpdateApply.startLegacy(dir)
        val mark = File(dir, "started.txt")
        val until = System.currentTimeMillis() + 15_000
        while (!mark.exists() && System.currentTimeMillis() < until) Thread.sleep(100)
        assertTrue(mark.exists())
    }
}
