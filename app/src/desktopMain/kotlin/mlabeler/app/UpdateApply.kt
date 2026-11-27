package mlabeler.app

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.system.exitProcess

/**
 * Puts a downloaded update in place on Windows 7 and 8.1, where mLabeler.exe (and so its --apply-update, see
 * tools/launcher/update.go) does not run and PowerShell may be missing or not on the PATH. It is a separate Java
 * process of the NEW version, started from the unpacked update, so none of the files it replaces is in use, and no
 * script interpreter or .exe of ours is needed. Only java.* and the Kotlin standard library are used.
 *
 * STABLE CONTRACT: a release starts the helper of the release it installs, so neither the class nor its arguments
 * may change (add new ones only at the end, optional):
 *
 *     <new>\runtime\bin\javaw.exe -cp <new>\app\* mlabeler.app.UpdateApply <pid> <updates> <install dir> <0|1>
 *
 * - <updates> is <data>\update; <updates>\ready holds the tag, <new> is <updates>\<tag>\mLabeler (or <updates>\<tag>);
 * - <pid> is the program to wait for (it has to close first; 0: don't wait);
 * - 1 starts "<install dir>\mLabeler (Windows 7, 8.1).cmd" afterwards;
 * - the working folder is <updates> (the class path may be given relative to it);
 * - what happened goes to <updates>\update.log, lines "<yyyy-MM-ddTHH:mm:ss> <text>" as update.go writes them
 *   ("update failed: ..." / "update not installed: ..." when it didn't work: the program shows it at its next start).
 *
 * The helper can't remove <updates>\<tag> (it runs from there); the program does at its next start
 * ([UpdateSwap.leftovers]).
 */
object UpdateApply {
    const val MAIN = "mlabeler.app.UpdateApply"
    const val LEGACY_START = "mLabeler (Windows 7, 8.1).cmd"
    /** The zip entry by which a release's jars are known to carry the helper. */
    const val CLASS_ENTRY = "mlabeler/app/UpdateApply.class"

    @JvmStatic
    fun main(args: Array<String>) {
        if (args.size < 4) {
            System.err.println("usage: $MAIN <pid> <update folder> <install folder> <0|1>")
            exitProcess(2)
        }
        // the folder may come garbled when its name doesn't fit the system code page; the working folder doesn't
        val updates = File(args[1]).takeIf { it.isDirectory } ?: File(System.getProperty("user.dir")).absoluteFile
        val ok = runCatching { apply(args[0].toLongOrNull() ?: 0L, updates, File(args[2]), args[3] == "1") }
            .getOrElse { e -> UpdateSwap.log(updates, "update failed: $e"); false }
        exitProcess(if (ok) 0 else 1)
    }

    /** Does the work of [main]; true when the new version is in place. */
    internal fun apply(
        pid: Long, updates: File, dir: File, restart: Boolean,
        waitMillis: Long = 180_000, settleMillis: Long = 700,
        start: (File) -> Unit = ::startLegacy,
    ): Boolean {
        val log = { m: String -> UpdateSwap.log(updates, m) }
        // the program has to be gone (its files are in use while it runs)
        if (pid > 0) {
            val h = ProcessHandle.of(pid)
            if (h.isPresent) {
                try {
                    h.get().onExit().get(waitMillis, TimeUnit.MILLISECONDS)
                } catch (_: TimeoutException) {
                    log("update not installed: the program did not close")
                    return false
                }
            }
            Thread.sleep(settleMillis)
        }
        val ready = File(updates, "ready")
        val tag = runCatching { ready.readText().trim() }.getOrDefault("")
        var ok = false
        if (tag.isEmpty()) log("nothing to install")
        else {
            val src = UpdateSwap.newRoot(updates, tag)
            log("installing $tag into $dir")
            try {
                UpdateSwap.swap(src, dir)
                log("updated to $tag")
                ready.delete()
                ok = true
            } catch (e: Throwable) {
                log("update failed: ${e.message ?: e}")
            }
        }
        // the program comes back either way (the old version when it didn't work)
        if (restart) runCatching { start(dir) }.onFailure { log("could not start the program again: $it") }
        return ok
    }

    /**
     * Starts "<dir>\mLabeler (Windows 7, 8.1).cmd" without a console window (a process started by Java gets none). Its
     * path goes through the environment: that way spaces, brackets, & ^ % and letters of any language in it are taken
     * as they are (cmd.exe expands a variable once and doesn't parse what it expanded to).
     */
    internal fun startLegacy(dir: File) {
        val start = File(dir, LEGACY_START)
        if (!start.isFile) throw IOException("there is no $start")
        val pb = ProcessBuilder(legacyStartCommand())
        pb.environment()[START_VAR] = start.path
        pb.directory(dir).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    }

    internal const val START_VAR = "MLABELER_UPDATE_START"
    /** cmd.exe /c drops the outer pair of quotes, so the inner pair stays around the expanded path. */
    internal fun legacyStartCommand() = listOf("cmd.exe", "/d", "/c", "\"\"%$START_VAR%\"\"")
}

/** Swapping the program folders, shared by the helper and its tests. Mirrors swap() of tools/launcher/update.go. */
internal object UpdateSwap {
    val parts = listOf("app", "runtime", "natives")

    fun log(updates: File, message: String) {
        runCatching {
            updates.mkdirs()
            val time = java.time.LocalDateTime.now().withNano(0).toString()
            File(updates, "update.log").appendText("$time $message\r\n", Charsets.UTF_8)
        }
    }

    /** The unpacked program folder of [tag] (the archive holds it as "mLabeler/"). */
    fun newRoot(updates: File, tag: String): File {
        val inner = File(File(updates, tag), "mLabeler")
        return if (File(inner, "app").isDirectory) inner else File(updates, tag)
    }

    /**
     * Puts the folders and files of [src] in place of those in [dst], keeping the old ones until all is done: the new
     * folders are copied next to the old ones first (a failed copy leaves the old version as it was), then swapped by
     * renaming (a swap that fails half way puts the old folders back). The settings, data, toolkit and the "portable"
     * marker are never touched. Throws on failure, after putting things back.
     */
    fun swap(
        src: File, dst: File,
        retries: Int = 40, pauseMillis: Long = 500,
        copyDir: (File, File) -> Unit = ::copyTree,
        move: (File, File) -> Unit = ::move,
    ) {
        val present = parts.filter { File(src, it).isDirectory }
        if (present.isEmpty()) throw IOException("the update has no program folders in $src")
        // 1. copies next to the old folders
        for (d in present) {
            val t = File(dst, "$d.new")
            t.deleteRecursively()
            try {
                copyDir(File(src, d), t)
            } catch (e: Exception) {
                for (x in present) File(dst, "$x.new").deleteRecursively()
                throw IOException("copying $d: ${e.message ?: e}", e)
            }
        }
        // 2. the swap; on failure everything swapped so far goes back
        val swapped = mutableListOf<String>()
        try {
            for (d in present) {
                val cur = File(dst, d); val old = File(dst, "$d.old"); val nw = File(dst, "$d.new")
                old.deleteRecursively()
                if (cur.exists()) {
                    try { retry(retries, pauseMillis) { move(cur, old) } } catch (e: Exception) {
                        throw IOException("moving the old $d aside: ${e.message ?: e}", e)
                    }
                }
                swapped += d
                try { move(nw, cur) } catch (e: Exception) { throw IOException("putting the new $d in place: ${e.message ?: e}", e) }
            }
            // 3. the files of the program folder (mLabeler.exe, the .cmd and the others); "portable" stays as it is
            for (f in src.listFiles().orEmpty().sortedBy { it.name }) {
                if (!f.isFile || f.name.equals("portable", ignoreCase = true)) continue
                val to = File(dst, f.name)
                try {
                    Files.copy(f.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
                } catch (e: Exception) {
                    // a file in use can still be renamed (mLabeler.exe while it runs): the copy goes beside it
                    val aside = File(dst, f.name + ".old")
                    aside.delete()
                    if (!to.renameTo(aside)) throw IOException("copying ${f.name}: ${e.message ?: e}", e)
                    Files.copy(f.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            }
        } catch (e: Throwable) {
            for (d in swapped.reversed()) {
                val cur = File(dst, d); val old = File(dst, "$d.old")
                if (old.exists()) {
                    cur.deleteRecursively()
                    runCatching { retry(retries, pauseMillis) { move(old, cur) } }
                }
            }
            for (d in present) File(dst, "$d.new").deleteRecursively()
            throw e
        }
        // an .old folder goes only when the folder it stood for is there
        for (d in parts) if (File(dst, d).exists()) File(dst, "$d.old").deleteRecursively()
    }

    fun move(from: File, to: File) {
        Files.move(from.toPath(), to.toPath())
    }

    fun copyTree(from: File, to: File) {
        val base = from.toPath()
        Files.walk(base).use { s ->
            for (p in s) {
                val t = to.toPath().resolve(base.relativize(p).toString())
                if (Files.isDirectory(p)) Files.createDirectories(t)
                else { Files.createDirectories(t.parent); Files.copy(p, t, StandardCopyOption.REPLACE_EXISTING) }
            }
        }
    }

    private fun retry(times: Int, pauseMillis: Long, f: () -> Unit) {
        var last: Exception? = null
        repeat(times.coerceAtLeast(1)) { k ->
            try { f(); return } catch (e: Exception) { last = e; if (k < times - 1) Thread.sleep(pauseMillis) }
        }
        throw last!!
    }

    /** The jars in [appDir] carry the helper (releases before it didn't). */
    fun hasHelper(appDir: File): Boolean = appDir.listFiles().orEmpty().any { f ->
        f.isFile && f.name.endsWith(".jar", ignoreCase = true) &&
            runCatching { java.util.zip.ZipFile(f).use { it.getEntry(UpdateApply.CLASS_ENTRY) != null } }.getOrDefault(false)
    }

    /** The command that starts the helper (see [UpdateApply]); the class path is relative to the update folder. */
    fun helperCommand(javaw: File, classPath: String, pid: Long, updates: File, dir: File, restart: Boolean): List<String> = listOf(
        javaw.path,
        // a small, quick JVM: it only copies files
        "-Xmx96m", "-Xss1m", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-Dfile.encoding=UTF-8",
        "-cp", classPath, UpdateApply.MAIN, pid.toString(), updates.path, dir.path, if (restart) "1" else "0",
    )

    /**
     * What is left in the update folder from before (an installed version the helper ran from, copies of the helper,
     * unfinished downloads): all but the log and the update that is ready now.
     */
    fun leftovers(updates: File): List<File> {
        val ready = runCatching { File(updates, "ready").readText().trim() }.getOrDefault("")
        return updates.listFiles().orEmpty().filter { f ->
            f.name != "update.log" && f.name != "ready" && (ready.isEmpty() || (f.name != ready && f.name != "$ready.zip"))
        }
    }
}
