package mlabeler.core

import kotlinx.coroutines.runBlocking
import mlabeler.core.audio.Audio
import mlabeler.core.audio.AudioException
import mlabeler.core.audio.SoundCheck
import mlabeler.core.audio.Wav
import mlabeler.core.ds.Dataset
import mlabeler.core.ds.Silence
import mlabeler.core.dsp.Formants
import mlabeler.core.dsp.Peaks
import mlabeler.core.dsp.Pitch
import mlabeler.core.dsp.Repair
import mlabeler.core.dsp.Spectrogram
import mlabeler.core.dsp.Stretch
import mlabeler.core.mcfl.Mcfl
import mlabeler.core.oto.AutoOto
import mlabeler.core.oto.Syllables
import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/** Very short, silent and unusual recordings must not crash or hang any analysis. */
class ShortAudioTest {
    private val model by lazy {
        val dir = File("../app/builtin/mcfl/MCFL_multi14_m_v0.0.1")
        Mcfl(File(dir, "model.json").readText(), File(dir, "model.safetensors").readBytes(), File(dir, "bigram.json").readText())
    }

    private fun tone(n: Int, sr: Int) = Audio(sr, FloatArray(n) { (0.5 * sin(2 * PI * 220 * it / sr)).toFloat() })

    private val lengths = listOf(0, 1, 2, 7, 63, 100, 400, 1000, 4096)
    private val rates = listOf(8000, 16000, 44100, 96000)

    private fun cases() = rates.flatMap { sr -> lengths.flatMap { n -> listOf("tone" to tone(n, sr), "silence" to Audio(sr, FloatArray(n))) } }

    /** Runs [body] with a time limit: a problem is an exception or a hang. */
    private fun check(problems: MutableList<String>, what: String, body: () -> Unit) {
        var error: Throwable? = null
        val t = Thread { try { body() } catch (e: Throwable) { error = e } }.apply { isDaemon = true; start() }
        t.join(10_000)
        when {
            t.isAlive -> problems += "$what: hangs"
            error != null -> problems += "$what: ${error!!::class.simpleName}: ${error!!.message}"
        }
    }

    private fun report(problems: List<String>) {
        if (problems.isNotEmpty()) fail(problems.distinct().joinToString("\n", "${problems.size} problems:\n"))
    }

    @Test
    fun analysisSurvivesShortAudio() {
        val problems = mutableListOf<String>()
        for ((kind, a) in cases()) {
            val w = "$kind ${a.samples.size} samples at ${a.sampleRate}"
            check(problems, "Peaks, $w") { Peaks.build(a.samples, a.sampleRate).range(a.samples, 0, a.samples.size) }
            check(problems, "Spectrogram, $w") { Spectrogram.compute(a.samples, a.sampleRate) }
            check(problems, "Pitch.yin, $w") { Pitch.yin(a.samples, a.sampleRate) }
            check(problems, "Pitch.power, $w") { Pitch.power(a.samples, a.sampleRate) }
            check(problems, "Formants, $w") { Formants.track(a.samples, a.sampleRate) }
            check(problems, "SoundCheck, $w") { SoundCheck.analyze(a) }
            check(problems, "Silence, $w") { Silence.sounding(a.samples, a.sampleRate) }
            check(problems, "resample, $w") { Dataset.resample(a, 16000) }
            check(problems, "findClicks, $w") { Repair.findClicks(a.samples, a.sampleRate, 0.5f, 2f) }
            check(problems, "reduceNoise, $w") { Repair.reduceNoise(a.samples, Repair.noiseProfile(a.samples), 12f, 6f, 3) }
            check(problems, "Stretch, $w") { Stretch.process(a.samples, a.sampleRate, speed = 1.2) }
            check(problems, "WAV, $w") { Wav.decode(Wav.encode16(a)) }
            check(problems, "AutoOto, $w") { AutoOto.segment(a.samples, a.sampleRate, Syllables.fromName("_かかか")) }
        }
        report(problems)
    }

    @Test
    fun quickLabellingSurvivesShortAudio() {
        val problems = mutableListOf<String>()
        for (sr in listOf(16000, 44100)) for (n in lengths) {
            val a = tone(n, sr)
            val w = "$n samples at $sr"
            check(problems, "label, $w") { runBlocking { model.label(a, "ja", threads = 2) } }
            check(problems, "align, $w") {
                val got = runBlocking { model.align(a, "ja", listOf("k", "a", "k", "a"), threads = 2) }
                if (n > 0) assertTrue(got.map { it.label } == listOf("k", "a", "k", "a"), "labels ${got.map { it.label }}")
            }
        }
        report(problems)
    }

    @Test
    fun brokenWavIsAnErrorNotACrash() {
        val problems = mutableListOf<String>()
        val good = Wav.encode16(tone(100, 16000))
        val broken = listOf(
            "header only" to good.copyOf(12),
            "cut in fmt" to good.copyOf(30),
            "no data" to good.copyOf(44),
            "odd data" to good.copyOf(45),
            "fmt of 2 bytes" to good.copyOf().also { it[16] = 2; it[17] = 0; it[18] = 0; it[19] = 0 },
            "no channels" to good.copyOf().also { it[22] = 0 },
            "huge data size" to good.copyOf().also { it[40] = 0xFF.toByte(); it[41] = 0xFF.toByte(); it[42] = 0xFF.toByte(); it[43] = 0x7F },
            "huge fmt size" to good.copyOf().also { it[16] = 0xFF.toByte(); it[17] = 0xFF.toByte(); it[18] = 0xFF.toByte(); it[19] = 0x7F },
        )
        for ((name, b) in broken) check(problems, name) {
            try { Wav.decode(b) } catch (_: AudioException) {}
        }
        report(problems)
    }
}
