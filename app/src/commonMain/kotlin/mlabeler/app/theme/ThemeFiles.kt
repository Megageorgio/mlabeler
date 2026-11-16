package mlabeler.app.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import mlabeler.core.io.Paths
import mlabeler.core.io.PlatformFs

/** Themes as JSON files: any colour of a built-in theme can be changed; missing keys come from "base". */
object ThemeFiles {
    private val json = Json { prettyPrint = true; isLenient = true }

    fun hex(c: Color): String {
        val v = c.toArgb()
        val a = (v ushr 24) and 0xFF
        val rgb = (v and 0xFFFFFF).toString(16).padStart(6, '0')
        return if (a == 0xFF) "#$rgb" else "#" + a.toString(16).padStart(2, '0') + rgb
    }

    fun color(s: String): Color? {
        val h = s.trim().removePrefix("#")
        val v = h.toLongOrNull(16) ?: return null
        return when (h.length) {
            6 -> Color(0xFF000000 or v)
            8 -> Color(v)
            else -> null
        }
    }

    val colorKeys: List<Pair<String, (Tokens) -> Color>> = listOf(
        "bg" to { it.bg }, "panel" to { it.panel }, "panelAlt" to { it.panelAlt }, "border" to { it.border },
        "text" to { it.text }, "muted" to { it.muted }, "accent" to { it.accent }, "onAccent" to { it.onAccent },
        "danger" to { it.danger }, "ok" to { it.ok }, "warn" to { it.warn }, "laneBg" to { it.laneBg },
        "wave" to { it.wave }, "waveCenter" to { it.waveCenter }, "bound" to { it.bound }, "boundSelected" to { it.boundSelected },
        "note" to { it.note }, "pitch" to { it.pitch },
        "pianoWhite" to { it.pianoWhite }, "pianoBlack" to { it.pianoBlack }, "pianoLine" to { it.pianoLine },
        "intervalSelected" to { it.intervalSelected }, "intervalHover" to { it.intervalHover }, "playhead" to { it.playhead },
        "cursor" to { it.cursor }, "selectionRange" to { it.selectionRange }, "tierText" to { it.tierText },
        "intervalFrame" to { it.selectionFrame },
    )

    fun encode(t: Tokens, id: String, name: String): String = json.encodeToString(JsonObject.serializer(), buildJsonObject {
        put("id", id)
        put("name", name)
        put("base", t.id)
        put("dark", t.dark)
        put("radius", t.radius.value)
        put("borderWidth", t.borderWidth.value)
        put("square", t.square)
        put("mono", t.mono)
        put("checkboxes", t.checkboxes)
        if (t.boundLine != Color.Unspecified) put("boundLine", hex(t.boundLine))
        put("boundWidth", t.boundWidth)
        put("boundStyle", t.boundStyle)
        put("windowStyle", t.windowStyle)
        put("cursorStyle", t.cursorStyle)
        put("boundTab", t.boundTab)
        put("colors", buildJsonObject { for ((k, f) in colorKeys) put(k, hex(f(t))) })
        put("tierColors", JsonArray(t.tierColors.map { JsonPrimitive(hex(it)) }))
        put("spectrogram", JsonArray(t.spectrogram.map { JsonPrimitive(hex(it)) }))
        put("formants", JsonArray(t.formants.map { JsonPrimitive(hex(it)) }))
        put("otoMarkers", JsonArray(t.otoMarkers.map { JsonPrimitive(hex(it)) }))
        if (t.bgGradient.isNotEmpty()) put("bgGradient", JsonArray(t.bgGradient.map { JsonPrimitive(hex(it)) }))
        if (t.bgImage.isNotEmpty()) { put("bgImage", t.bgImage); put("bgImageAlpha", t.bgImageAlpha) }
        if (t.panelAlpha < 1f) put("panelAlpha", t.panelAlpha)
        if (t.laneAlpha >= 0f) put("laneAlpha", t.laneAlpha)
    })

    fun decode(text: String): Pair<Tokens, String>? = runCatching {
        val o = json.parseToJsonElement(text).jsonObject
        // keys a file lacks (written by an older version, or by hand) come from its base theme
        val base = Themes.builtIn.firstOrNull { it.id == o["base"]?.jsonPrimitive?.content } ?: Themes.modernDark
        val cs = o["colors"]?.jsonObject ?: JsonObject(emptyMap())
        fun c(k: String, d: Color) = cs[k]?.jsonPrimitive?.content?.let { color(it) } ?: d
        fun list(k: String, d: List<Color>) = o[k]?.jsonArray?.mapNotNull { color(it.jsonPrimitive.content) }?.takeIf { it.size >= 2 } ?: d
        val t = base.copy(
            id = o["id"]?.jsonPrimitive?.content ?: return@runCatching null,
            dark = o["dark"]?.jsonPrimitive?.booleanOrNull ?: base.dark,
            bg = c("bg", base.bg), panel = c("panel", base.panel), panelAlt = c("panelAlt", base.panelAlt), border = c("border", base.border),
            text = c("text", base.text), muted = c("muted", base.muted), accent = c("accent", base.accent), onAccent = c("onAccent", base.onAccent),
            danger = c("danger", base.danger), ok = c("ok", base.ok), warn = c("warn", base.warn), laneBg = c("laneBg", base.laneBg),
            wave = c("wave", base.wave), waveCenter = c("waveCenter", base.waveCenter), bound = c("bound", base.bound),
            boundSelected = c("boundSelected", base.boundSelected), intervalSelected = c("intervalSelected", base.intervalSelected),
            intervalHover = c("intervalHover", base.intervalHover), playhead = c("playhead", base.playhead), cursor = c("cursor", base.cursor),
            selectionRange = c("selectionRange", base.selectionRange), tierText = c("tierText", base.tierText),
            tierColors = list("tierColors", base.tierColors), spectrogram = list("spectrogram", base.spectrogram),
            note = c("note", base.note), pitch = c("pitch", base.pitch),
            pianoWhite = c("pianoWhite", base.pianoWhite), pianoBlack = c("pianoBlack", base.pianoBlack), pianoLine = c("pianoLine", base.pianoLine),
            // one colour per formant and per marker: a list of another length is not used
            formants = list("formants", base.formants).takeIf { it.size == base.formants.size } ?: base.formants,
            otoMarkers = list("otoMarkers", base.otoMarkers).takeIf { it.size == base.otoMarkers.size } ?: base.otoMarkers,
            radius = (o["radius"]?.jsonPrimitive?.floatOrNull ?: base.radius.value).dp,
            borderWidth = (o["borderWidth"]?.jsonPrimitive?.floatOrNull ?: base.borderWidth.value).dp,
            square = o["square"]?.jsonPrimitive?.booleanOrNull ?: base.square,
            mono = o["mono"]?.jsonPrimitive?.booleanOrNull ?: base.mono,
            checkboxes = o["checkboxes"]?.jsonPrimitive?.booleanOrNull ?: base.checkboxes,
            boundLine = o["boundLine"]?.jsonPrimitive?.content?.let { color(it) } ?: base.boundLine,
            boundWidth = o["boundWidth"]?.jsonPrimitive?.floatOrNull ?: base.boundWidth,
            boundStyle = o["boundStyle"]?.jsonPrimitive?.content ?: base.boundStyle,
            windowStyle = o["windowStyle"]?.jsonPrimitive?.content ?: base.windowStyle,
            intervalFrame = c("intervalFrame", base.intervalFrame),
            cursorStyle = o["cursorStyle"]?.jsonPrimitive?.content ?: base.cursorStyle,
            boundTab = o["boundTab"]?.jsonPrimitive?.booleanOrNull ?: base.boundTab,
            bgGradient = o["bgGradient"]?.jsonArray?.mapNotNull { color(it.jsonPrimitive.content) }?.takeIf { it.size >= 2 } ?: base.bgGradient,
            bgImage = o["bgImage"]?.jsonPrimitive?.content ?: base.bgImage,
            bgImageAlpha = o["bgImageAlpha"]?.jsonPrimitive?.floatOrNull ?: base.bgImageAlpha,
            panelAlpha = (o["panelAlpha"]?.jsonPrimitive?.floatOrNull ?: base.panelAlpha).coerceIn(0.2f, 1f),
            laneAlpha = o["laneAlpha"]?.jsonPrimitive?.floatOrNull?.coerceIn(0.1f, 1f) ?: base.laneAlpha,
        )
        t to (o["name"]?.jsonPrimitive?.content ?: t.id)
    }.getOrNull()

    fun dir(dataDir: String) = Paths.join(dataDir, "themes")

    /** A file name from the theme's name, so the files can be told apart in the folder. */
    private fun fileName(name: String) =
        name.map { if (it.isLetterOrDigit() || it in " -_()") it else '_' }.joinToString("").trim().ifEmpty { "theme" }

    /** A free path for a theme called [name] ([own] is the theme's current file, which may be kept). */
    private fun pathFor(dataDir: String, name: String, own: String? = null): String {
        val base = fileName(name)
        var k = 1
        while (true) {
            val p = Paths.join(dir(dataDir), (if (k == 1) base else "$base $k") + ".json")
            if (p == own || !PlatformFs.exists(p)) return p
            k++
        }
    }

    /** Loads *.json from the themes folder into [Themes.custom]. */
    fun load(dataDir: String) {
        val d = dir(dataDir)
        Themes.custom = if (!PlatformFs.isDirectory(d)) emptyList() else PlatformFs.list(d).filter { Paths.ext(it) == "json" }.sorted()
            .mapNotNull { p -> runCatching { decode(PlatformFs.read(p).decodeToString()) }.getOrNull()?.let { CustomTheme(it.first, it.second, p) } }
            .map { t ->
                // files of earlier versions were numbered (my-theme-1.json): they take the theme's name
                if (!Paths.name(t.path).startsWith("my-theme-")) t
                else runCatching {
                    val p = pathFor(dataDir, t.name, t.path)
                    if (p != t.path) { PlatformFs.write(p, PlatformFs.read(t.path)); PlatformFs.delete(t.path) }
                    t.copy(path = p)
                }.getOrDefault(t)
            }
    }

    /** Writes [t] as a new editable theme file named [name]; returns its id. */
    fun copy(dataDir: String, t: Tokens, name: String): String {
        PlatformFs.mkdirs(dir(dataDir))
        var k = 1
        while (Themes.custom.any { it.tokens.id == "my-theme-$k" }) k++
        val id = "my-theme-$k"
        PlatformFs.write(pathFor(dataDir, name), encode(t, id, name).encodeToByteArray())
        load(dataDir)
        return id
    }

    /** Saves an edited theme back to its file (renamed after the theme when its name changed) and reloads. */
    fun save(dataDir: String, theme: CustomTheme, t: Tokens, name: String) {
        val p = pathFor(dataDir, name, theme.path)
        PlatformFs.write(p, encode(t, theme.tokens.id, name).encodeToByteArray())
        if (p != theme.path) PlatformFs.delete(theme.path)
        load(dataDir)
    }

    fun delete(dataDir: String, theme: CustomTheme) {
        PlatformFs.delete(theme.path)
        load(dataDir)
    }

    /** Replaces one colour by its key in [colorKeys]. */
    fun withColor(t: Tokens, key: String, c: Color): Tokens = when (key) {
        "bg" -> t.copy(bg = c); "panel" -> t.copy(panel = c); "panelAlt" -> t.copy(panelAlt = c); "border" -> t.copy(border = c)
        "text" -> t.copy(text = c); "muted" -> t.copy(muted = c); "accent" -> t.copy(accent = c); "onAccent" -> t.copy(onAccent = c)
        "danger" -> t.copy(danger = c); "ok" -> t.copy(ok = c); "warn" -> t.copy(warn = c); "laneBg" -> t.copy(laneBg = c)
        "note" -> t.copy(note = c); "pitch" -> t.copy(pitch = c)
        "pianoWhite" -> t.copy(pianoWhite = c); "pianoBlack" -> t.copy(pianoBlack = c); "pianoLine" -> t.copy(pianoLine = c)
        "wave" -> t.copy(wave = c); "waveCenter" -> t.copy(waveCenter = c); "bound" -> t.copy(bound = c)
        "boundSelected" -> t.copy(boundSelected = c); "intervalSelected" -> t.copy(intervalSelected = c)
        "intervalHover" -> t.copy(intervalHover = c); "playhead" -> t.copy(playhead = c); "cursor" -> t.copy(cursor = c)
        "selectionRange" -> t.copy(selectionRange = c); "tierText" -> t.copy(tierText = c)
        "intervalFrame" -> t.copy(intervalFrame = c)
        else -> t
    }
}
