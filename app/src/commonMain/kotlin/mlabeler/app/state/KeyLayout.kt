package mlabeler.app.state

/** Text typed with the Russian keyboard layout on by mistake, as the same keys give it in the English one (ЫЗ → SP). */
object KeyLayout {
    private const val RU = "йцукенгшщзхъфывапролджэячсмитьбюё"
    private const val EN = "qwertyuiop[]asdfghjkl;'zxcvbnm,.`"
    private const val EN_SHIFT = "QWERTYUIOP{}ASDFGHJKL:\"ZXCVBNM<>~"

    fun toEnglish(text: String): String = buildString {
        for (ch in text) {
            val low = RU.indexOf(ch)
            val up = if (low < 0) RU.indexOf(ch.lowercaseChar()) else -1
            append(if (low >= 0) EN[low] else if (up >= 0) EN_SHIFT[up] else ch)
        }
    }
}
