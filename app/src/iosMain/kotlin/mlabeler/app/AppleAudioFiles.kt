@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package mlabeler.app

import kotlinx.cinterop.*
import mlabeler.core.audio.Audio
import platform.AVFAudio.*
import platform.Foundation.*

/**
 * Reads a file a piece at a time into a mono mix: reading it whole into one buffer held every channel as floats
 * (a stereo song took three times the memory of its mix) before the mix was made.
 */
internal fun decodeAppleAudio(path: String): Audio = memScoped {
    val error = alloc<ObjCObjectVar<NSError?>>()
    error.value = null
    val file = AVAudioFile(forReading = NSURL.fileURLWithPath(path), error = error.ptr)
        ?: error(error.value?.localizedDescription ?: "Cannot open audio: $path")
    val format = file.processingFormat
    check(format.channelCount > 0u && format.sampleRate > 0) { "Invalid audio format" }
    check(file.length >= 0 && file.length < Int.MAX_VALUE.toLong()) { "Audio file is too large" }
    val total = file.length.toInt()
    val count = format.channelCount.toInt()
    val chunk = 65536
    val buffer = AVAudioPCMBuffer(pCMFormat = format, frameCapacity = chunk.toUInt())
    val samples = FloatArray(total)
    var at = 0
    val inv = 1f / count
    while (at < total) {
        val got = autoreleasepool {
            buffer.frameLength = 0u
            checkAppleAudio("Read audio") { file.readIntoBuffer(buffer, frameCount = minOf(chunk, total - at).toUInt(), error = it) }
            val channels = buffer.floatChannelData ?: error("Unsupported audio sample format")
            val n = minOf(buffer.frameLength.toInt(), total - at)
            for (channel in 0 until count) {
                val ch = channels[channel]!!
                if (channel == 0) for (i in 0 until n) samples[at + i] = ch[i] else for (i in 0 until n) samples[at + i] += ch[i]
            }
            if (count > 1) for (i in 0 until n) samples[at + i] *= inv
            n
        }
        if (got <= 0) break
        at += got
    }
    Audio(format.sampleRate.toInt(), if (at == total) samples else samples.copyOf(at), count)
}
