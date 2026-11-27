package mlabeler.app

import java.io.File

actual object SelfUpdate {
    private val windows = System.getProperty("os.name").orEmpty().lowercase().contains("win")

    /** The program's folder (mLabeler.exe, app, runtime), when it can be written to. */
    private val installDir: File? by lazy {
        if (!windows) return@lazy null
        runCatching {
            val dir = File(System.getProperty("java.home")).canonicalFile.parentFile ?: return@runCatching null
            if (!File(dir, "mLabeler.exe").isFile || !File(dir, "app").isDirectory || !File(dir, "runtime").isDirectory) return@runCatching null
            val probe = File(dir, ".mlabeler-write-test")
            if (runCatching { probe.writeText("x"); probe.delete() }.getOrDefault(false)) dir else null
        }.getOrNull()
    }

    private val updates get() = File(Platform.dataDir(), "update")
    private val readyFile get() = File(updates, "ready")
    private var done = false

    actual val supported: Boolean get() = installDir != null
    actual fun canUse(download: String?): Boolean = supported && download?.lowercase()?.endsWith(".zip") == true

    actual suspend fun prepare(download: String, tag: String, sha256: String?, progress: (Float) -> Unit) {
        discard()
        val zip = File(updates, "$tag.zip")
        downloadFile(download, zip, sha256) { progress(it * 0.9f) }
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val into = File(updates, tag)
            into.deleteRecursively()
            java.util.zip.ZipFile(zip).use { z ->
                val all = z.entries().toList()
                for ((k, e) in all.withIndex()) {
                    val f = File(into, e.name).canonicalFile
                    if (!f.path.startsWith(into.canonicalPath)) continue
                    if (e.isDirectory) f.mkdirs()
                    else { f.parentFile?.mkdirs(); z.getInputStream(e).use { i -> f.outputStream().use { o -> i.copyTo(o) } } }
                    if (k % 50 == 0) progress(0.9f + 0.1f * k / all.size.coerceAtLeast(1))
                }
            }
            zip.delete()
            val root = newRoot(tag) ?: throw IllegalStateException("the archive has no mLabeler.exe")
            if (!File(root, "app").isDirectory || !File(root, "runtime").isDirectory) throw IllegalStateException("the archive is incomplete")
            readyFile.writeText(tag)
            // a failure logged before is about an earlier try, not this download
            UpdateSwap.log(updates, "ready to install $tag")
        }
        progress(1f)
    }

    /** The unpacked program folder of [tag] (the archive holds it as "mLabeler/"). */
    private fun newRoot(tag: String): File? {
        val into = File(updates, tag)
        return listOf(File(into, "mLabeler"), into).firstOrNull { File(it, "mLabeler.exe").isFile }
    }

    actual fun prepared(): String? {
        cleanup
        return runCatching { readyFile.readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() && newRoot(it) != null }
    }

    /**
     * Once per run (prepared() is asked at start): what an earlier update left in the update folder goes, after a
     * while, so the helper that put it in place (it runs from there, see [UpdateApply]) is surely gone. The ready
     * update stays; the list is taken now, so a download started meanwhile is not touched.
     */
    private val cleanup: Unit by lazy {
        if (!supported) return@lazy
        val old = runCatching { UpdateSwap.leftovers(updates) }.getOrDefault(emptyList())
        if (old.isEmpty()) return@lazy
        Thread({
            runCatching { Thread.sleep(8000) }
            val keep = runCatching { readyFile.readText().trim() }.getOrDefault("")
            old.filter { it.name != keep }.forEach { runCatching { it.deleteRecursively() } }
        }, "mlabeler-update-cleanup").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    actual fun discard() {
        runCatching { updates.listFiles()?.forEach { if (it.name != "update.log") it.deleteRecursively() } }
    }

    actual val installsOnClose: Boolean = true

    actual fun install(restart: Boolean): String? {
        if (done) return null
        val dir = installDir ?: return "not supported"
        val tag = prepared() ?: return "nothing to install"
        val src = newRoot(tag) ?: return "nothing to install"
        val pid = ProcessHandle.current().pid()
        return runCatching {
            if (!Platform.legacyWindows) {
                // mLabeler.exe installs it once this program is gone (a hidden PowerShell script did it before,
                // which antivirus heuristics took for a trojan); the new launcher arrives with the update
                ProcessBuilder(File(dir, "mLabeler.exe").path, "--apply-update", pid.toString(), updates.path, if (restart) "1" else "0")
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD)
                    .directory(dir).start()
            } else {
                // Windows 7 and 8.1 start without mLabeler.exe (it doesn't run there), and PowerShell may be missing
                // or not on the PATH there: the Java helper of the new version does it (see UpdateApply)
                startLegacyHelper(pid, src, dir, tag, restart)
            }
            done = true
            null
        }.getOrElse { it.message ?: it.toString() }
    }

    private fun startLegacyHelper(pid: Long, src: File, dir: File, tag: String, restart: Boolean) {
        val javaw = File(src, "runtime\\bin\\javaw.exe")
        val problems = mutableListOf<String>()
        if (javaw.isFile) {
            // the new version's own helper; the class path is relative to the update folder (the working folder),
            // so an odd letter in the user's name can't break it
            val cp = if (UpdateSwap.hasHelper(File(src, "app"))) relative(File(src, "app")) + "\\*"
                // a release from before the helper: a copy of this version's one (outside the program folder, so
                // nothing it replaces is in use) runs on the new version's Java
                else runCatching { copyOwnHelper(pid) }.onFailure { problems += "copying the helper: ${it.message ?: it}" }.getOrNull()
            if (cp != null) {
                val started = runCatching {
                    ProcessBuilder(UpdateSwap.helperCommand(javaw, cp, pid, updates, dir, restart))
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD)
                        .directory(updates).start()
                }
                if (started.isSuccess) {
                    // it waits for this program, so it is still there unless its Java couldn't start at all
                    val p = started.getOrThrow()
                    if (!p.waitFor(1500, java.util.concurrent.TimeUnit.MILLISECONDS)) return
                    problems += "the helper stopped at once (exit code ${p.exitValue()})"
                } else problems += "starting ${javaw.path}: ${started.exceptionOrNull()?.message}"
            }
        } else problems += "no ${javaw.path}"
        // the last resort: PowerShell, by its full path (the PATH may lack it)
        UpdateSwap.log(updates, "the helper could not be started (${problems.joinToString("; ")}), trying PowerShell")
        val ps = File(System.getenv("SystemRoot") ?: "C:\\Windows", "System32\\WindowsPowerShell\\v1.0\\powershell.exe")
        val script = updateScript(pid, src, dir, updates, readyFile, tag, File(dir, UpdateApply.LEGACY_START), restart)
        val encoded = java.util.Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE))
        try {
            ProcessBuilder(if (ps.isFile) ps.path else "powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-WindowStyle", "Hidden", "-EncodedCommand", encoded)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD)
                .directory(updates).start()
        } catch (e: Exception) {
            throw IllegalStateException((problems + "PowerShell: ${e.message ?: e}").joinToString("; "), e)
        }
    }

    private fun relative(f: File): String = runCatching { updates.toPath().relativize(f.toPath()).toString() }.getOrDefault(f.path)

    /** Copies the jars or folders the helper of this version needs (its own and Kotlin's) into the update folder. */
    private fun copyOwnHelper(pid: Long): String {
        val to = File(updates, "helper-$pid")
        to.deleteRecursively()
        return copyHelperClasses(to).joinToString(File.pathSeparator) { relative(it) }
    }
}

/** Copies the class path entries holding [UpdateApply] and the Kotlin standard library into [to]; returns the copies. */
internal fun copyHelperClasses(to: File): List<File> {
    val sources = listOf(UpdateApply::class.java, KotlinVersion::class.java)
        .map { File(it.protectionDomain.codeSource.location.toURI()) }.distinct()
    to.mkdirs()
    return sources.mapIndexed { k, f ->
        val copy = File(to, if (f.isFile) "$k-${f.name}" else "classes-$k")
        if (f.isFile) java.nio.file.Files.copy(f.toPath(), copy.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        else UpdateSwap.copyTree(f, copy)
        copy
    }
}

/**
 * The PowerShell script that puts the program folder [src] in place of [dir] once the process [pid] is gone (and
 * starts [start] when [restart]).
 */
internal fun updateScript(pid: Long, src: File, dir: File, updates: File, readyFile: File, tag: String, start: File, restart: Boolean): String {
    fun q(f: File) = "'" + f.path.replace("'", "''") + "'"
    // runs after this program is gone: the new folders are copied next to the old ones first, then swapped by
    // renaming, so a failed copy leaves the old version working, and a swap that fails half way puts the old
    // folders back; the settings, data, toolkit and the "portable" marker are never touched
    return """
        ${'$'}log = ${q(File(updates, "update.log"))}
        function L(${'$'}m) { Add-Content -LiteralPath ${'$'}log -Value ((Get-Date).ToString('s') + ' ' + ${'$'}m) }
        ${'$'}p = $pid
        for (${'$'}i = 0; ${'$'}i -lt 600; ${'$'}i++) { if (-not (Get-Process -Id ${'$'}p -ErrorAction SilentlyContinue)) { break }; Start-Sleep -Milliseconds 300 }
        Start-Sleep -Milliseconds 700
        ${'$'}new = ${q(src)}; ${'$'}dst = ${q(dir)}
        ${'$'}ok = ${'$'}true
        try {
            ${'$'}ErrorActionPreference = 'Stop'
            ${'$'}parts = @('app', 'runtime', 'natives') | Where-Object { Test-Path -LiteralPath (Join-Path ${'$'}new ${'$'}_) }
            foreach (${'$'}d in ${'$'}parts) {
                ${'$'}t = Join-Path ${'$'}dst (${'$'}d + '.new')
                if (Test-Path -LiteralPath ${'$'}t) { Remove-Item -LiteralPath ${'$'}t -Recurse -Force }
                Copy-Item -LiteralPath (Join-Path ${'$'}new ${'$'}d) -Destination ${'$'}t -Recurse -Force
            }
            foreach (${'$'}d in ${'$'}parts) {
                ${'$'}t = Join-Path ${'$'}dst ${'$'}d; ${'$'}o = Join-Path ${'$'}dst (${'$'}d + '.old')
                if (Test-Path -LiteralPath ${'$'}o) { Remove-Item -LiteralPath ${'$'}o -Recurse -Force }
                if (Test-Path -LiteralPath ${'$'}t) {
                    for (${'$'}k = 0; ${'$'}k -lt 40; ${'$'}k++) { try { Move-Item -LiteralPath ${'$'}t -Destination ${'$'}o; break } catch { if (${'$'}k -eq 39) { throw }; Start-Sleep -Milliseconds 500 } }
                }
                Move-Item -LiteralPath (${'$'}t + '.new') -Destination ${'$'}t
            }
            Get-ChildItem -LiteralPath ${'$'}new | Where-Object { -not ${'$'}_.PSIsContainer -and ${'$'}_.Name -ne 'portable' } | ForEach-Object { Copy-Item -LiteralPath ${'$'}_.FullName -Destination ${'$'}dst -Force }
            L ('updated to ' + ${q(File(tag))})
        } catch { ${'$'}ok = ${'$'}false; L ('update failed: ' + ${'$'}_) }
        ${'$'}ErrorActionPreference = 'Continue'
        if (-not ${'$'}ok) {
            # back to the old version: each folder already swapped comes back from .old, the new copies go
            foreach (${'$'}d in @('app', 'runtime', 'natives')) {
                ${'$'}t = Join-Path ${'$'}dst ${'$'}d; ${'$'}o = Join-Path ${'$'}dst (${'$'}d + '.old')
                if (Test-Path -LiteralPath ${'$'}o) {
                    if (Test-Path -LiteralPath ${'$'}t) { Remove-Item -LiteralPath ${'$'}t -Recurse -Force -ErrorAction SilentlyContinue }
                    Move-Item -LiteralPath ${'$'}o -Destination ${'$'}t -ErrorAction SilentlyContinue
                    if (Test-Path -LiteralPath ${'$'}o) { L ('could not put back ' + ${'$'}d) } else { L ('put back ' + ${'$'}d) }
                }
                Remove-Item -LiteralPath (${'$'}t + '.new') -Recurse -Force -ErrorAction SilentlyContinue
            }
        }
        # an .old folder goes only when the folder it stood for is there
        foreach (${'$'}d in @('app', 'runtime', 'natives')) {
            if (Test-Path -LiteralPath (Join-Path ${'$'}dst ${'$'}d)) { Remove-Item -LiteralPath (Join-Path ${'$'}dst (${'$'}d + '.old')) -Recurse -Force -ErrorAction SilentlyContinue }
        }
        if (${'$'}ok) { Remove-Item -LiteralPath ${q(readyFile)} -Force -ErrorAction SilentlyContinue; Remove-Item -LiteralPath ${q(File(updates, tag))} -Recurse -Force -ErrorAction SilentlyContinue }
        if (${if (restart) "\$true" else "\$false"}) { Start-Process -FilePath ${q(start)} -WorkingDirectory ${'$'}dst }
    """.trimIndent()
}
