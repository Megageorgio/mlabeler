package mlabeler.app

import kotlinx.coroutines.*
import mlabeler.app.state.AppState
import mlabeler.app.state.EditorState
import mlabeler.app.state.ProblemSkips
import mlabeler.core.audio.Audio
import mlabeler.core.audio.Wav
import mlabeler.core.check.CheckSettings
import mlabeler.core.check.Problem
import mlabeler.core.io.Paths
import mlabeler.core.io.Workspace
import mlabeler.core.model.IntervalTier
import mlabeler.core.model.LabelDoc
import java.io.File
import java.nio.file.Files
import kotlin.test.*

/**
 * A right click on a problem skips just it (kept per file in the folder, through edits of other phonemes and a
 * restart) or turns off its whole kind (kept in the settings); both come back from Settings → Checks.
 */
class ProblemSkipTest {
    // two same pauses in a row (the second at 0.3 s) and a too short "x" at 0.5 s (also shorter than a frame)
    private fun doc() = LabelDoc(listOf(IntervalTier("phones", listOf(0.0, 0.3, 0.5, 0.502, 1.0), listOf("SP", "SP", "x", "a"))))

    private suspend fun <T> ui(block: () -> T): T = withContext(Dispatchers.Main) { block() }

    private suspend fun open(root: File, scope: CoroutineScope): EditorState {
        val a = ui { AppState(scope) }
        ui { a.update { it.copy(checks = CheckSettings()) } }
        val ed = ui { EditorState(Workspace(root.path), a, scope).also { it.scan() } }
        withTimeout(20000) { while (ui { ed.loading || ed.doc == null }) delay(10) }
        return ed
    }

    private suspend fun openFile(ed: EditorState, i: Int, id: String) {
        ui { ed.open(i) }
        withTimeout(20000) { while (ui { ed.loading || ed.item?.id != id }) delay(10) }
    }

    private fun EditorState.kinds() = problems.map { it.kind }

    private fun wav() = Wav.encode16(Audio(8000, FloatArray(8000)))

    @Test fun skippedStaysHiddenThroughEditsAndARestartAndComesBack() = runBlocking {
        val root = Files.createTempDirectory("mlabeler-skip-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        try {
            for (n in listOf("a", "b")) {
                root.resolve("$n.wav").writeBytes(wav())
                root.resolve("$n.lab").writeText(mlabeler.core.format.HtkLab.write(doc()))
            }
            val ed = open(root, scope)
            openFile(ed, 0, "a.wav")
            val short = ui { ed.problems.firstOrNull { it.kind == Problem.Kind.Short } } ?: fail(ui { ed.kinds() }.toString())
            assertEquals(2, short.ref.index)
            assertTrue(ui { Problem.Kind.TwoPauses in ed.kinds() && Problem.Kind.BelowFrame in ed.kinds() })

            ui { ed.skipProblem(short) }
            assertFalse(Problem.Kind.Short in ui { ed.kinds() })
            // only that one: the other problems of the same phoneme and file stay
            assertTrue(ui { Problem.Kind.TwoPauses in ed.kinds() && Problem.Kind.BelowFrame in ed.kinds() })
            assertEquals(1, ui { ed.skippedProblems })
            assertEquals(1, ui { ed.skippedInFolder })
            assertTrue(File(root, ".mlabeler/" + ProblemSkips.FILE).isFile)

            // a boundary added before it and another phoneme renamed: its number changes, it stays skipped
            ui {
                ed.updateDoc { d ->
                    val t = d.tiers[0] as IntervalTier
                    LabelDoc(listOf(IntervalTier("phones", listOf(0.0, 0.1) + t.bounds.drop(1), listOf("SP", "AP") + t.texts.drop(1).dropLast(1) + "o")))
                }
            }
            assertEquals(listOf("SP", "AP", "SP", "x", "o"), ui { (ed.doc!!.tiers[0] as IntervalTier).texts })
            assertFalse(Problem.Kind.Short in ui { ed.kinds() })
            assertTrue(Problem.Kind.BelowFrame in ui { ed.kinds() })
            assertEquals(1, ui { ed.skippedProblems })

            // the other file has its own: there it is still shown
            openFile(ed, 1, "b.wav")
            assertTrue(Problem.Kind.Short in ui { ed.kinds() })
            assertEquals(0, ui { ed.skippedProblems })
            openFile(ed, 0, "a.wav")
            assertFalse(Problem.Kind.Short in ui { ed.kinds() })

            // after a restart (a new editor on the folder) it is still skipped
            val again = open(root, scope)
            openFile(again, 0, "a.wav")
            assertEquals(listOf("SP", "AP", "SP", "x", "o"), ui { (again.doc!!.tiers[0] as IntervalTier).texts })
            assertFalse(Problem.Kind.Short in ui { again.kinds() })
            assertEquals(1, ui { again.skippedProblems })

            // "Show again" in the problems list: back in this file, the file of skips goes away with the last one
            ui { again.resetSkippedProblems(all = false) }
            assertTrue(Problem.Kind.Short in ui { again.kinds() })
            assertEquals(0, ui { again.skippedProblems })
            assertEquals(0, ui { again.skippedInFolder })
            assertFalse(File(root, ".mlabeler/" + ProblemSkips.FILE).exists())

            // "Reset skips" in the settings: every file of the folder
            ui { again.skipProblem(again.problems.first { it.kind == Problem.Kind.BelowFrame }) }
            openFile(again, 1, "b.wav")
            ui { again.skipProblem(again.problems.first { it.kind == Problem.Kind.Short }) }
            assertEquals(2, ui { again.skippedInFolder })
            ui { again.resetSkippedProblems(all = true) }
            assertTrue(Problem.Kind.Short in ui { again.kinds() })
            assertEquals(0, ui { again.skippedInFolder })
            openFile(again, 0, "a.wav")
            assertTrue(Problem.Kind.BelowFrame in ui { again.kinds() })
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test fun aKindTurnedOffIsGoneUntilTurnedBackOn() = runBlocking {
        val root = Files.createTempDirectory("mlabeler-off-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        try {
            root.resolve("a.wav").writeBytes(wav())
            root.resolve("a.lab").writeText(mlabeler.core.format.HtkLab.write(doc()))
            val ed = open(root, scope)
            val short = ui { ed.problems.firstOrNull { it.kind == Problem.Kind.Short } } ?: fail(ui { ed.kinds() }.toString())
            ui { ed.disableProblemKind(short.kind) }
            assertEquals(setOf("Short"), ui { ed.app.settings.checks.disabled })
            assertFalse(Problem.Kind.Short in ui { ed.kinds() })
            assertTrue(Problem.Kind.TwoPauses in ui { ed.kinds() })
            // not a skip: nothing is written to the folder
            assertEquals(0, ui { ed.skippedProblems })
            assertFalse(File(root, ".mlabeler/" + ProblemSkips.FILE).exists())
            // the setting survives an edit (the checks run again)
            ui { ed.updateDoc { doc() } }
            assertFalse(Problem.Kind.Short in ui { ed.kinds() })
            // Settings → Checks → Turn on
            ui { ed.enableProblemKind(Problem.Kind.Short) }
            assertTrue(Problem.Kind.Short in ui { ed.kinds() })
            assertEquals(emptySet(), ui { ed.app.settings.checks.disabled })
            // Turn all on
            ui { ed.disableProblemKind(Problem.Kind.Short); ed.disableProblemKind(Problem.Kind.TwoPauses) }
            assertEquals(emptyList(), ui { ed.kinds().filter { it == Problem.Kind.Short || it == Problem.Kind.TwoPauses } })
            ui { ed.enableProblemKind(null) }
            assertTrue(ui { Problem.Kind.Short in ed.kinds() && Problem.Kind.TwoPauses in ed.kinds() })
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test fun theKeyDoesNotDependOnTheNumberOfTheInterval() {
        val a = LabelDoc(listOf(IntervalTier("phones", listOf(0.0, 0.3, 0.5, 0.502, 1.0), listOf("SP", "", "x", "a"))))
        val b = LabelDoc(listOf(IntervalTier("phones", listOf(0.0, 0.1, 0.3, 0.5, 0.502, 1.0), listOf("SP", "AP", "", "x", "a"))))
        val pa = Problem(Problem.Kind.Empty, mlabeler.core.edit.IntervalRef(0, 1))
        val pb = Problem(Problem.Kind.Empty, mlabeler.core.edit.IntervalRef(0, 2))
        assertEquals(ProblemSkips.key(a, pa), ProblemSkips.key(b, pb))
        // another kind, or the interval itself moved: another problem
        assertNotEquals(ProblemSkips.key(a, pa), ProblemSkips.key(a, pa.copy(kind = Problem.Kind.Short)))
        val moved = LabelDoc(listOf(IntervalTier("phones", listOf(0.0, 0.31, 0.5, 0.502, 1.0), listOf("SP", "", "x", "a"))))
        assertNotEquals(ProblemSkips.key(a, pa), ProblemSkips.key(moved, pa))
        assertNull(ProblemSkips.key(a, pa.copy(ref = mlabeler.core.edit.IntervalRef(0, 9))))
    }
}
