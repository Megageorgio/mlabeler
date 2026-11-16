package mlabeler.core.io

/** Decodes [bytes] with a charset name such as "UTF-8", "Shift_JIS", "GBK", "windows-1252". */
expect fun decodeText(bytes: ByteArray, charset: String): String

expect fun encodeText(text: String, charset: String): ByteArray

/** [text] in Unicode normalization form C (composed: "が" as one character, as Windows and UTAU expect). */
expect fun nfc(text: String): String

/** Charsets offered in the UI. */
val KNOWN_CHARSETS = listOf("UTF-8", "Shift_JIS", "GBK", "Big5", "EUC-KR", "windows-1251", "windows-1252", "ISO-8859-1")

/** True when [bytes] are valid UTF-8. */
fun isValidUtf8(bytes: ByteArray): Boolean {
    var i = 0
    val n = bytes.size
    while (i < n) {
        val b = bytes[i].toInt() and 0xFF
        val len = when {
            b < 0x80 -> 1
            b in 0xC2..0xDF -> 2
            b in 0xE0..0xEF -> 3
            b in 0xF0..0xF4 -> 4
            else -> return false
        }
        if (i + len > n) return false
        for (k in 1 until len) if ((bytes[i + k].toInt() and 0xC0) != 0x80) return false
        i += len
    }
    return true
}

/** Decodes text, guessing between UTF-8 (with or without BOM) and [fallback]. Returns the text and the charset. */
fun decodeGuess(bytes: ByteArray, fallback: String = "Shift_JIS"): Pair<String, String> {
    if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
        return decodeText(bytes.copyOfRange(3, bytes.size), "UTF-8") to "UTF-8"
    }
    if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
        return decodeText(bytes, "UTF-16LE").removePrefix("\uFEFF") to "UTF-16LE"
    }
    if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
        return decodeText(bytes, "UTF-16BE").removePrefix("\uFEFF") to "UTF-16BE"
    }
    if (bytes.all { it >= 0 } || isValidUtf8(bytes)) return decodeText(bytes, "UTF-8") to "UTF-8"
    return decodeText(bytes, fallback) to fallback
}

/** Bytes read in order, a piece at a time (a long recording is decoded without holding all of its file). */
interface ByteSource : AutoCloseable {
    /** Total length in bytes, or -1 when unknown. */
    val length: Long
    /** Reads up to [len] bytes into [buf] at [off]; the count read, or -1 at the end. */
    fun read(buf: ByteArray, off: Int, len: Int): Int
}

/** Reads until [len] bytes are in or the end comes; the count read. */
fun ByteSource.readFully(buf: ByteArray, off: Int, len: Int): Int {
    var n = 0
    while (n < len) {
        val r = read(buf, off + n, len - n)
        if (r <= 0) break
        n += r
    }
    return n
}

/** Skips [count] bytes; the count skipped. */
fun ByteSource.skip(count: Long, scratch: ByteArray = ByteArray(8192)): Long {
    var left = count
    while (left > 0) {
        val r = read(scratch, 0, minOf(left, scratch.size.toLong()).toInt())
        if (r <= 0) break
        left -= r
    }
    return count - left
}

class ByteArraySource(private val bytes: ByteArray) : ByteSource {
    private var pos = 0
    override val length: Long get() = bytes.size.toLong()
    override fun read(buf: ByteArray, off: Int, len: Int): Int {
        if (pos >= bytes.size) return -1
        val n = minOf(len, bytes.size - pos)
        bytes.copyInto(buf, off, pos, pos + n)
        pos += n
        return n
    }
    override fun close() = Unit
}

/** Minimal file system used by the app: paths are platform strings with '/' or '\' separators. */
interface FileSystem {
    fun exists(path: String): Boolean
    fun isDirectory(path: String): Boolean
    /** Children of a directory (full paths), unsorted. */
    fun list(path: String): List<String>
    fun read(path: String): ByteArray
    /** [path] for reading piece by piece; file systems that can't stream read it whole. */
    fun open(path: String): ByteSource = ByteArraySource(read(path))
    fun write(path: String, bytes: ByteArray)
    fun mkdirs(path: String)
    fun size(path: String): Long
    fun lastModified(path: String): Long
    fun copy(from: String, to: String) = write(to, read(from))
    /** Deletes a file; false when it couldn't. */
    fun delete(path: String): Boolean = false
    /** Renames a file or folder; false when it couldn't. */
    fun rename(from: String, to: String): Boolean = false
}

expect val PlatformFs: FileSystem

object Paths {
    fun name(path: String): String = path.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\')
    fun parent(path: String): String {
        val p = path.trimEnd('/', '\\')
        val i = maxOf(p.lastIndexOf('/'), p.lastIndexOf('\\'))
        return if (i <= 0) p.take(i + 1) else p.substring(0, i)
    }
    fun stem(path: String): String = name(path).substringBeforeLast('.', name(path))
    fun ext(path: String): String = name(path).substringAfterLast('.', "").lowercase()
    fun join(dir: String, name: String): String {
        if (dir.isEmpty()) return name
        val sep = if (dir.contains('\\') && !dir.contains('/')) "\\" else "/"
        return if (dir.endsWith('/') || dir.endsWith('\\')) dir + name else dir + sep + name
    }
    fun withExt(path: String, ext: String): String = join(parent(path), stem(path) + "." + ext)
}
