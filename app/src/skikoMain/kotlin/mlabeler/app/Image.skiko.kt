package mlabeler.app

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo

/**
 * An ARGB pixel with its colour channels multiplied by its alpha, as Skia's premultiplied pictures keep them: a
 * see-through pixel then fades into what is under it instead of going light. Alpha 255 stays as it was, alpha 0 is 0.
 */
internal fun premultiplyArgb(p: Int): Int {
    val a = p ushr 24
    if (a == 255) return p
    if (a == 0) return 0
    val r = (((p shr 16) and 0xFF) * a + 127) / 255
    val g = (((p shr 8) and 0xFF) * a + 127) / 255
    val b = ((p and 0xFF) * a + 127) / 255
    return (a shl 24) or (r shl 16) or (g shl 8) or b
}

actual fun imageFromArgb(width: Int, height: Int, pixels: IntArray): ImageBitmap {
    // BGRA byte order = little-endian ARGB ints; the colour channels premultiplied by alpha, as the data are declared PREMUL
    val bytes = ByteArray(width * height * 4)
    var j = 0
    for (p0 in pixels) {
        val p = premultiplyArgb(p0)
        bytes[j] = p.toByte()
        bytes[j + 1] = (p shr 8).toByte()
        bytes[j + 2] = (p shr 16).toByte()
        bytes[j + 3] = (p ushr 24).toByte()
        j += 4
    }
    val info = ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.PREMUL)
    return Image.makeRaster(info, bytes, width * 4).toComposeImageBitmap()
}

actual fun decodeImage(bytes: ByteArray, maxSide: Int): ImageBitmap? =
    runCatching { org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()

actual fun ImageBitmap.readyToDraw(): ImageBitmap {
    // every draw wraps the bitmap in a Skia image, which copies all its pixels while the bitmap may still change
    asSkiaBitmap().setImmutable()
    return this
}
