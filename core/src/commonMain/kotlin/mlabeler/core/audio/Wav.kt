package mlabeler.core.audio

import mlabeler.core.io.ByteArraySource
import mlabeler.core.io.ByteSource
import mlabeler.core.io.readFully
import mlabeler.core.io.skip

/** Decoded audio: a mono mix as floats in -1..1 plus the original channel count. */
class Audio(val sampleRate: Int, val samples: FloatArray, val channels: Int = 1) {
    val duration: Double get() = samples.size.toDouble() / sampleRate
    val durationMs: Double get() = duration * 1000.0
}

class AudioException(message: String) : Exception(message)

/** WAV reader: PCM 8 (unsigned), 16, 24, 32 bit, IEEE float 32/64, WAVE_FORMAT_EXTENSIBLE, RF64. */
object Wav {
    private fun ByteArray.u8(i: Int) = this[i].toInt() and 0xFF
    private fun ByteArray.le16(i: Int) = u8(i) or (u8(i + 1) shl 8)
    private fun ByteArray.le32(i: Int) = le16(i) or (le16(i + 2) shl 16)
    private fun ByteArray.le64(i: Int) = (le32(i).toLong() and 0xFFFFFFFFL) or (le32(i + 4).toLong() shl 32)
    private fun ByteArray.tag(i: Int) = if (i + 4 <= size) decodeToString(i, i + 4) else ""

    fun isWav(bytes: ByteArray) = bytes.size >= 12 && bytes.tag(0) in setOf("RIFF", "RF64", "BW64") && bytes.tag(8) == "WAVE"

    fun decode(bytes: ByteArray): Audio = decode(ByteArraySource(bytes))

    /**
     * Decodes a WAV from [source] a piece at a time: only the mono mix is kept, never the whole file
     * (for a stereo 24-bit recording that is a seventh of the memory reading it whole would take).
     */
    fun decode(source: ByteSource): Audio = decodeIfWav(source) ?: throw AudioException("Not a WAV file")

    /** Like [decode], but null when [source] doesn't start as a WAV (it is then read a little way only). */
    fun decodeIfWav(source: ByteSource): Audio? {
        val head = ByteArray(12)
        if (source.readFully(head, 0, 12) < 12 || !isWav(head)) return null
        var consumed = 12L
        var format = -1
        var channels = 0
        var rate = 0
        var bits = 0
        var ds64DataSize = -1L
        val chunk = ByteArray(8)
        val scratch = ByteArray(8192)
        while (true) {
            if (source.readFully(chunk, 0, 8) < 8) {
                if (format < 0) throw AudioException("WAV has no format chunk")
                throw AudioException("WAV has no data")
            }
            consumed += 8
            val id = chunk.tag(0)
            var size = chunk.le32(4).toLong() and 0xFFFFFFFFL
            if (id == "data") {
                if (format < 0) throw AudioException("WAV has no format chunk")
                if (size == 0xFFFFFFFFL && ds64DataSize >= 0) size = ds64DataSize
                // a header that claims more than the file holds (a recording cut short): read what is there
                if (source.length >= 0) size = minOf(size, (source.length - consumed).coerceAtLeast(0))
                return readData(source, size, format, channels, rate, bits)
            }
            if (id == "ds64" || id == "fmt ") {
                // only the start of these is needed; anything after (an extension) is passed over
                val body = ByteArray(minOf(size, 64L).toInt())
                val got = source.readFully(body, 0, body.size)
                if (size > body.size) source.skip(size - body.size, scratch)
                if (id == "ds64") {
                    if (got >= 16) ds64DataSize = body.le64(8)
                } else {
                    if (got < 16) throw AudioException("WAV header is broken")
                    format = body.le16(0)
                    channels = body.le16(2)
                    rate = body.le32(4)
                    bits = body.le16(14)
                    if (format == 0xFFFE && got >= 26) format = body.le16(24) // sub-format GUID starts with the tag
                }
                if ((size and 1) == 1L) source.skip(1, scratch)
            } else {
                val skip = size + (size and 1)
                if (source.skip(skip, scratch) < skip) {
                    if (format < 0) throw AudioException("WAV has no format chunk")
                    throw AudioException("WAV has no data")
                }
            }
            consumed += size + (size and 1)
        }
    }

    private fun readData(source: ByteSource, dataSize: Long, format: Int, channels: Int, rate: Int, bits: Int): Audio {
        if (channels <= 0 || rate <= 0) throw AudioException("WAV header is broken")
        val bytesPerSample = (bits + 7) / 8
        val frameSize = bytesPerSample * channels
        if (frameSize == 0) throw AudioException("WAV header is broken")
        val kind = when {
            format == 1 && bytesPerSample in 1..4 -> bytesPerSample
            format == 3 && bytesPerSample == 4 -> 5
            format == 3 && bytesPerSample == 8 -> 6
            else -> throw AudioException("Unsupported WAV encoding (format $format, $bits bit)")
        }
        val framesLong = (dataSize / frameSize).let { if (source.length < 0) minOf(it, Int.MAX_VALUE - 8L) else it }
        if (framesLong > Int.MAX_VALUE - 8) throw AudioException("WAV is too long to open")
        val frames = framesLong.toInt()
        // with the length unknown (a pipe), a header may claim 4 GB: the array then grows with what really comes
        var out = FloatArray(if (source.length >= 0) frames else minOf(frames, 1 shl 20))
        val blockFrames = maxOf(1, (1 shl 18) / frameSize)
        val block = ByteArray(blockFrames * frameSize)
        val inv = 1f / channels
        var f = 0
        while (f < frames) {
            val want = minOf(blockFrames, frames - f)
            val got = source.readFully(block, 0, want * frameSize) / frameSize
            if (got <= 0) break
            if (f + got > out.size) out = out.copyOf(minOf(frames.toLong(), maxOf(f + got.toLong(), out.size + (out.size shr 1).toLong())).toInt())
            mix(block, got, channels, kind, inv, out, f)
            f += got
            if (got < want) break
        }
        return Audio(rate, if (f == out.size) out else out.copyOf(f), channels)
    }

    /** [n] frames of [b] mixed to mono into [out] from [at]; one loop per encoding (no call per sample). */
    private fun mix(b: ByteArray, n: Int, channels: Int, kind: Int, inv: Float, out: FloatArray, at: Int) {
        val step = when (kind) { 5 -> 4; 6 -> 8; else -> kind }
        var p = 0
        for (i in 0 until n) {
            var acc = 0f
            for (c in 0 until channels) {
                acc += when (kind) {
                    1 -> ((b[p].toInt() and 0xFF) - 128) / 128f
                    2 -> ((b[p].toInt() and 0xFF) or (b[p + 1].toInt() shl 8)).toShort() / 32768f
                    3 -> ((b[p].toInt() and 0xFF) or ((b[p + 1].toInt() and 0xFF) shl 8) or (b[p + 2].toInt() shl 16)) / 8388608f
                    4 -> (b.le32(p) / 2147483648.0).toFloat()
                    5 -> Float.fromBits(b.le32(p))
                    else -> Double.fromBits(b.le64(p)).toFloat()
                }
                p += step
            }
            out[at + i] = acc * inv
        }
    }

    /** The length in seconds from the header alone (the samples aren't read); null when it isn't a WAV it can read. */
    fun duration(source: ByteSource): Double? = runCatching {
        val head = ByteArray(12)
        if (source.readFully(head, 0, 12) < 12 || !isWav(head)) return null
        var consumed = 12L
        var rate = 0; var frameSize = 0; var ds64 = -1L
        val chunk = ByteArray(8)
        while (source.readFully(chunk, 0, 8) == 8) {
            consumed += 8
            val id = chunk.tag(0)
            var size = chunk.le32(4).toLong() and 0xFFFFFFFFL
            when (id) {
                "data" -> {
                    if (rate <= 0 || frameSize <= 0) return null
                    if (size == 0xFFFFFFFFL && ds64 >= 0) size = ds64
                    if (source.length >= 0) size = minOf(size, (source.length - consumed).coerceAtLeast(0))
                    return (size / frameSize).toDouble() / rate
                }
                "fmt ", "ds64" -> {
                    val body = ByteArray(minOf(size, 64L).toInt())
                    val got = source.readFully(body, 0, body.size)
                    if (size > body.size) source.skip(size - body.size)
                    if (id == "ds64" && got >= 16) ds64 = body.le64(8)
                    if (id == "fmt " && got >= 16) { rate = body.le32(4); frameSize = ((body.le16(14) + 7) / 8) * body.le16(2) }
                    if ((size and 1) == 1L) source.skip(1)
                }
                else -> if (source.skip(size + (size and 1)) < size) return null
            }
            consumed += size + (size and 1)
        }
        null
    }.getOrNull()

    /** 16-bit mono WAV, used for exports and tests. */
    fun encode16(audio: Audio): ByteArray {
        val n = audio.samples.size
        val out = ByteArray(44 + n * 2)
        fun put32(i: Int, v: Int) { out[i] = v.toByte(); out[i + 1] = (v shr 8).toByte(); out[i + 2] = (v shr 16).toByte(); out[i + 3] = (v shr 24).toByte() }
        fun put16(i: Int, v: Int) { out[i] = v.toByte(); out[i + 1] = (v shr 8).toByte() }
        "RIFF".encodeToByteArray().copyInto(out, 0)
        put32(4, 36 + n * 2)
        "WAVEfmt ".encodeToByteArray().copyInto(out, 8)
        put32(16, 16); put16(20, 1); put16(22, 1); put32(24, audio.sampleRate); put32(28, audio.sampleRate * 2); put16(32, 2); put16(34, 16)
        "data".encodeToByteArray().copyInto(out, 36)
        put32(40, n * 2)
        for (i in 0 until n) put16(44 + i * 2, (audio.samples[i].coerceIn(-1f, 1f) * 32767f).toInt())
        return out
    }
}
