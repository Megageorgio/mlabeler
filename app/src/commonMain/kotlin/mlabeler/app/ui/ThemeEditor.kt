package mlabeler.app.ui

import kotlinx.coroutines.launch

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import mlabeler.app.theme.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.sp
import mlabeler.app.Platform
import mlabeler.app.i18n.L
import mlabeler.app.i18n.S
import mlabeler.app.state.AppState
import mlabeler.app.theme.CustomTheme
import mlabeler.app.theme.T
import mlabeler.app.theme.effectiveLaneAlpha
import mlabeler.app.theme.ThemeFiles
import mlabeler.app.theme.Themes
import mlabeler.app.theme.Tokens
import kotlin.math.max
import kotlin.math.min

private val themesT = L("Themes", "Темы")
private val makeCopy = L("Make an editable copy", "Сделать копию для правки")
private val builtInNote = L("Built-in themes can't be changed; make a copy and change anything in it.",
    "Встроенные темы изменить нельзя: создайте копию и измените её.")
private val nameT = L("Name", "Название")
internal val darkT = L("Dark theme (for system parts like scroll bars)", "Тёмная тема (для системных элементов)")
internal val radiusT = L("Corner rounding", "Скругление углов")
internal val borderT = L("Border width", "Толщина рамок")
internal val squareT = L("Flat pressed buttons", "Плоские нажатые кнопки")
private val pipetteT = L("Take a colour from the screen (Esc cancels)", "Взять цвет с экрана (Esc — отмена)")
internal val monoT = L("Monospace font", "Моноширинный шрифт")
internal val checkboxesT = L("Check boxes instead of switches", "Флажки вместо переключателей")
internal val dimT = L("Darken the program behind the settings", "Затемнять программу за окном настроек")
private val deleteT = L("Delete theme", "Удалить тему")
private val boundsT = L("Boundaries over the audio", "Границы поверх звука")
private val boundLineT = L("Colour", "Цвет")
internal val boundWidthT = L("Thickness", "Толщина")
private val dashT = L("Dashed", "Пунктир")
private val dotT = L("Dotted", "Точки")
private val solidT = L("Solid", "Сплошная")
private val folderT = L("Themes folder…", "Папка тем…")
private val reloadT = L("Reload from files", "Перечитать файлы")
private val groupUi = L("Interface", "Интерфейс")
private val groupStatus = L("Signals", "Сигналы")
private val groupTimeline = L("Waveform and labels", "Волна и разметка")
private val tierColorsT = L("Tier colours", "Цвета слоёв")
private val spectrogramT = L("Spectrogram colours (quiet → loud)", "Цвета спектрограммы (тихо → громко)")
private val addStop = L("Add a colour", "Добавить цвет")
private val copyName = L("{0} (copy)", "{0} (копия)")

private val groupCurves = L("Pitch and notes", "Высота тона и ноты")
private val formantsT = L("Formants", "Форманты")
private val otoMarkersT = L("Oto markers", "Маркеры oto")
private val otoMarkerNames = listOf("Offset", "Overlap", "Preutterance", "Fixed", "Cutoff")
private val colorNames = mapOf(
    "bg" to L("Background", "Фон"), "panel" to L("Panels", "Панели"), "panelAlt" to L("Panels, second shade", "Панели, второй оттенок"),
    "border" to L("Borders", "Рамки"), "text" to L("Text", "Текст"), "muted" to L("Secondary text", "Второстепенный текст"),
    "accent" to L("Accent", "Акцент"), "onAccent" to L("Text on accent", "Текст на акценте"),
    "danger" to L("Errors", "Ошибки"), "ok" to L("Good", "Хорошо"), "warn" to L("Warnings", "Предупреждения"),
    "note" to L("Notes over the pitch", "Ноты на линии высоты"), "pitch" to L("Pitch curve", "Линия высоты тона"),
    "pianoWhite" to L("Piano: white keys", "Пианино: белые клавиши"), "pianoBlack" to L("Piano: black keys", "Пианино: чёрные клавиши"),
    "pianoLine" to L("Piano: lines between keys", "Пианино: линии между клавишами"),
    "laneBg" to L("Audio background", "Фон звука"), "wave" to L("Waveform", "Волна"), "waveCenter" to L("Zero line", "Нулевая линия"),
    "bound" to L("Boundaries", "Границы"), "boundSelected" to L("Selected boundary", "Выбранная граница"),
    "intervalSelected" to L("Selected interval", "Выбранный интервал"), "intervalHover" to L("Interval under the mouse", "Интервал под мышью"),
    "playhead" to L("Playhead", "Позиция воспроизведения"), "cursor" to L("Cursor", "Курсор"),
    "selectionRange" to L("Selected range", "Выделенный фрагмент"), "tierText" to L("Label text", "Текст меток"),
    "intervalFrame" to L("Frame of the selected interval", "Рамка выбранного интервала"),
)
private val groups = listOf(
    groupUi to listOf("bg", "panel", "panelAlt", "border", "text", "muted", "accent", "onAccent"),
    groupStatus to listOf("danger", "ok", "warn"),
    groupTimeline to listOf("laneBg", "wave", "waveCenter", "bound", "boundSelected", "intervalSelected", "intervalFrame", "intervalHover",
        "playhead", "cursor", "selectionRange", "tierText"),
    groupCurves to listOf("pitch", "note", "pianoWhite", "pianoBlack", "pianoLine"),
)
private val cursorLineT = L("Cursor line", "Линия курсора")
private val boundTabT = L("A tab on top of the selected boundary", "Флажок над выбранной границей")
internal val calmDarkT = L("Calm dark", "Спокойная тёмная")

/** Names of the built-in themes, for the swatches here and at the first start. */
internal fun builtInThemeNames() = mapOf("modern-dark" to S.themeModernDark(), "calm-dark" to calmDarkT(), "modern-light" to S.themeModernLight(),
    "retro" to S.themeRetro(), "retro-fairy" to S.themeFairy(), "contrast" to S.themeContrast(), "mintaka" to S.themeMintaka())

/** Settings page: pick a theme; copies of themes can be changed in every detail. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ThemesPage(app: AppState) {
    val c = T.c
    val s = app.settings
    val data = Platform.dataDir()
    val current = Themes.custom.firstOrNull { it.tokens.id == s.theme }
    val names = builtInThemeNames()
    Fold(themesT()) {
        FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (t in Themes.builtIn) ThemeSwatch(t, names[t.id] ?: t.id, s.theme == t.id) { app.update { it.copy(theme = t.id) } }
            for (ct in Themes.custom) ThemeSwatch(ct.tokens, ct.name, s.theme == ct.tokens.id) { app.update { it.copy(theme = ct.tokens.id) } }
        }
        SwitchLine(dimT(), s.settingsDim) { v -> app.update { it.copy(settingsDim = v) } }
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn(makeCopy(), primary = current == null) {
                val base = Themes.byId(s.theme)
                val title = current?.name ?: names[base.id] ?: base.id
                val id = ThemeFiles.copy(data, base, copyName.format(title))
                app.update { it.copy(theme = id) }
            }
            if (!Platform.isMobile) Btn(folderT()) {
                mlabeler.core.io.PlatformFs.mkdirs(ThemeFiles.dir(data))
                Platform.openInFileManager(ThemeFiles.dir(data))
            }
            Btn(reloadT()) { ThemeFiles.load(data) }
        }
        if (current == null) Text(builtInNote(), color = c.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
    }
    FontPicker(app)
    if (current != null) ThemeEditor(app, current)
    else if (windowsTitleAvailable) WindowTitleChoices(app)
}

@Composable
internal fun ThemeSwatch(t: Tokens, name: String, selected: Boolean, onClick: () -> Unit) {
    val c = T.c
    val shape = RoundedCornerShape(c.radius)
    Column(
        Modifier.width(132.dp).clip(shape).border(if (selected) 2.dp else c.borderWidth, if (selected) c.accent else c.border, shape)
            .clickable(onClick = onClick),
    ) {
        Row(Modifier.fillMaxWidth().height(34.dp).background(t.panel).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(Modifier.size(22.dp).clip(RoundedCornerShape(t.radius)).background(t.accent))
            Box(Modifier.width(40.dp).height(22.dp).background(t.laneBg)) {
                Box(Modifier.align(Alignment.Center).fillMaxWidth().height(2.dp).background(t.wave))
            }
            Box(Modifier.size(22.dp).background(Brush.verticalGradient(t.spectrogram.reversed())))
        }
        Text(name, color = c.text, fontSize = 12.sp, maxLines = 1, modifier = Modifier.background(c.panelAlt).fillMaxWidth().padding(horizontal = 8.dp, vertical = 5.dp))
    }
}

@Composable
private fun ThemeEditor(app: AppState, theme: CustomTheme) {
    val c = T.c
    val data = Platform.dataDir()
    // edits are written to the theme's file (and so shown) right away
    var tokens by remember(theme.tokens.id) { mutableStateOf(theme.tokens) }
    var name by remember(theme.tokens.id) { mutableStateOf(theme.name) }
    var dirty by remember(theme.tokens.id) { mutableStateOf(0) }
    fun change(t: Tokens) { tokens = t; dirty++ }
    LaunchedEffect(dirty) {
        if (dirty == 0) return@LaunchedEffect
        kotlinx.coroutines.delay(150)
        Themes.custom.firstOrNull { it.tokens.id == theme.tokens.id }?.let { ThemeFiles.save(data, it, tokens, name.ifBlank { theme.name }) }
    }
    Fold(nameT()) {
        Field(name, { name = it; dirty++ }, Modifier.fillMaxWidth().padding(top = 6.dp))
        SwitchLine(darkT(), tokens.dark) { change(tokens.copy(dark = it)) }
        ValueSlider(radiusT(), tokens.radius.value, 0f..16f, "dp") { change(tokens.copy(radius = it.toInt().dp)) }
        ValueSlider(borderT(), tokens.borderWidth.value, 0f..3f, "dp", decimals = 1) { change(tokens.copy(borderWidth = ((it * 2).toInt() / 2f).dp)) }
        SwitchLine(squareT(), tokens.square) { change(tokens.copy(square = it)) }
        SwitchLine(monoT(), tokens.mono) { change(tokens.copy(mono = it)) }
        SwitchLine(checkboxesT(), tokens.checkboxes) { change(tokens.copy(checkboxes = it)) }
    }
    for ((title, keys) in groups) {
        Fold(title()) {
            for (k in keys) {
                val get = ThemeFiles.colorKeys.first { it.first == k }.second
                ColorRow(colorNames[k]?.invoke() ?: k, get(tokens)) { change(ThemeFiles.withColor(tokens, k, it)) }
            }
        }
    }
    Fold(boundsT()) {
        ColorRow(boundLineT(), if (tokens.boundLine != Color.Unspecified) tokens.boundLine else tokens.bound.copy(alpha = 0.55f)) { change(tokens.copy(boundLine = it)) }
        ValueSlider(boundWidthT(), tokens.boundWidth, 0.5f..4f, "px", decimals = 1) { change(tokens.copy(boundWidth = ((it * 2).toInt().coerceAtLeast(1) / 2f))) }
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((k, t) in listOf("dash" to dashT, "dot" to dotT, "solid" to solidT)) Chip(t(), tokens.boundStyle == k) { change(tokens.copy(boundStyle = k)) }
        }
        Text(cursorLineT(), color = c.text, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((k, t) in listOf("dash" to dashT, "solid" to solidT)) Chip(t(), tokens.cursorStyle == k) { change(tokens.copy(cursorStyle = k)) }
        }
        SwitchLine(boundTabT(), tokens.boundTab) { change(tokens.copy(boundTab = it)) }
    }
    WindowTitleChoices(app, tokens.windowStyle) { style -> change(tokens.copy(windowStyle = style)) }
    Fold(tierColorsT()) {
        ColorList(tokens.tierColors, minCount = 1) { change(tokens.copy(tierColors = it)) }
    }
    // fixed lists: one colour for each formant and each marker
    Fold(formantsT()) {
        for ((i, col) in tokens.formants.withIndex()) ColorRow("F${i + 1}", col) { v -> change(tokens.copy(formants = tokens.formants.mapIndexed { j, x -> if (j == i) v else x })) }
    }
    Fold(otoMarkersT()) {
        for ((i, col) in tokens.otoMarkers.withIndex()) ColorRow(otoMarkerNames.getOrElse(i) { "${i + 1}" }, col) { v ->
            change(tokens.copy(otoMarkers = tokens.otoMarkers.mapIndexed { j, x -> if (j == i) v else x }))
        }
    }
    Fold(spectrogramT()) {
        Box(Modifier.fillMaxWidth().height(16.dp).clip(RoundedCornerShape(c.radius)).background(Brush.horizontalGradient(tokens.spectrogram)))
        ColorList(tokens.spectrogram, minCount = 2) { change(tokens.copy(spectrogram = it)) }
    }
    Fold(backdropT()) {
        SwitchLine(gradientT(), tokens.bgGradient.size >= 2) { on ->
            change(tokens.copy(bgGradient = if (on) listOf(tokens.bg, tokens.accent.copy(alpha = 1f).let { a -> androidx.compose.ui.graphics.lerp(tokens.bg, a, 0.25f) }) else emptyList()))
        }
        if (tokens.bgGradient.size >= 2) {
            Box(Modifier.fillMaxWidth().height(16.dp).clip(RoundedCornerShape(c.radius)).background(Brush.horizontalGradient(tokens.bgGradient)))
            ColorList(tokens.bgGradient, minCount = 2) { change(tokens.copy(bgGradient = it)) }
        }
        Text(imageT(), color = c.text, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Field(tokens.bgImage, { change(tokens.copy(bgImage = it.trim().trim('"'))) }, Modifier.weight(1f), placeholder = imageHint())
            if (mlabeler.app.Platform.hasNativeFolderPicker) {
                val scope = androidx.compose.runtime.rememberCoroutineScope()
                Btn(pickImageT()) {
                    scope.launch {
                        val p = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { mlabeler.app.Platform.pickFileNative(imageT(), listOf("png", "jpg", "jpeg", "webp", "bmp")) }
                        if (p != null) change(tokens.copy(bgImage = p))
                    }
                }
            }
            if (tokens.bgImage.isNotEmpty()) IconBtn(Icons.close, deleteT(), size = 28.dp) { change(tokens.copy(bgImage = "")) }
        }
        if (tokens.bgImage.isNotEmpty()) ValueSlider(imageAlphaT(), tokens.bgImageAlpha, 0.05f..1f, "%", factor = 100f) { change(tokens.copy(bgImageAlpha = it)) }
        ValueSlider(panelAlphaT(), tokens.panelAlpha, 0.2f..1f, "%", factor = 100f) { change(tokens.copy(panelAlpha = it)) }
        ValueSlider(laneAlphaT(), tokens.effectiveLaneAlpha, 0.1f..1f, "%", factor = 100f) { change(tokens.copy(laneAlpha = it)) }
        Text(backdropHint(), color = c.muted, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
    }
    Row(Modifier.padding(top = 16.dp)) {
        Btn(deleteT()) {
            app.update { it.copy(theme = "modern-dark") }
            ThemeFiles.delete(data, Themes.custom.firstOrNull { it.tokens.id == theme.tokens.id } ?: theme)
        }
    }
}

private val windowStyleT = L("Window title (when the menus are in it)", "Заголовок окна (когда меню в нём)")
private val windowTitleT = L("Window title", "Заголовок окна")
private val winNativeT = L("System", "Системный")
private val winAppT = L("mLabeler title", "Заголовок mLabeler")
private val winNativeHint = L("Windows draws the frame and window buttons. The menus stay inside mLabeler. Restart to switch between the system and mLabeler title.",
    "Рамку и кнопки рисует Windows. Меню остаётся внутри mLabeler. Для смены системного заголовка на заголовок mLabeler или обратно перезапустите программу.")
private val windowsTitleAvailable get() = Platform.name.startsWith("Windows", ignoreCase = true)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WindowTitleChoices(app: AppState, style: String? = null, onStyle: (String) -> Unit = {}) {
    val windows = windowsTitleAvailable
    val own = app.settings.titleBarMenu
    fun useAppTitle(value: Boolean) {
        if (own != value) {
            app.update { it.copy(titleBarMenu = value) }
            app.message(restartT())
        }
    }
    Fold(if (windows) windowTitleT() else windowStyleT()) {
        FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (style != null) {
                for ((id, title) in listOf("" to winPlainT, "xp" to winXpT, "classic" to winClassicT)) {
                    Chip(title(), style == id && (!windows || own)) {
                        if (style != id) onStyle(id)
                        if (windows) useAppTitle(true)
                    }
                }
            } else if (windows) Chip(winAppT(), own) { useAppTitle(true) }
            if (windows) Chip(winNativeT(), !own) { useAppTitle(false) }
        }
        if (windows) Text(winNativeHint(), color = T.c.muted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
    }
}
private val winPlainT = L("Plain", "Обычный")
private val winXpT = L("Blue, rounded buttons", "Синий, круглые кнопки")
private val winClassicT = L("Classic stripe", "Классическая полоса")
private val backdropT = L("Window background", "Фон окна")
private val gradientT = L("Gradient", "Градиент")
private val imageT = L("Picture", "Картинка")
private val imageHint = L("a PNG or JPEG file", "файл PNG или JPEG")
private val pickImageT = L("Choose…", "Выбрать…")
private val imageAlphaT = L("How strongly the picture shows", "Насколько видна картинка")
private val panelAlphaT = L("Panels solid", "Плотность панелей")
private val laneAlphaT = L("Waveform and spectrogram solid", "Плотность волны и спектрограммы")
private val backdropHint = L("Less solid panels let the gradient or picture show through them. The waveform and spectrogram stay as they are.",
    "Чем менее плотные панели, тем сильнее сквозь них виден градиент или картинка. Волна и спектрограмма не меняются.")

@Composable
private fun SwitchLine(title: String, value: Boolean, onChange: (Boolean) -> Unit) {
    val c = T.c
    Row(Modifier.fillMaxWidth().settingFocus(title).clickable { onChange(!value) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = c.text, fontSize = 13.sp, modifier = Modifier.weight(1f, fill = false))
            SettingHelpMark(title)
        }
        Toggle(value, onChange)
    }
}

@Composable
private fun ColorList(colors: List<Color>, minCount: Int, onChange: (List<Color>) -> Unit) {
    for ((i, col) in colors.withIndex()) {
        ColorRow("${i + 1}", col, onRemove = if (colors.size > minCount) ({ onChange(colors.filterIndexed { j, _ -> j != i }) }) else null) { v ->
            onChange(colors.mapIndexed { j, x -> if (j == i) v else x })
        }
    }
    Row(Modifier.padding(top = 4.dp)) { Btn(addStop(), icon = Icons.plus) { onChange(colors + colors.last()) } }
}

/** A colour: swatch, hex field; the swatch opens hue / saturation / brightness / opacity sliders. */
@Composable
fun ColorRow(title: String, color: Color, onRemove: (() -> Unit)? = null, onChange: (Color) -> Unit) {
    val c = T.c
    var open by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf(ThemeFiles.hex(color)) }
    // follow changes made elsewhere (sliders) without disturbing what is being typed
    LaunchedEffect(color) { if (ThemeFiles.color(text) != color) text = ThemeFiles.hex(color) }
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(28.dp).clip(RoundedCornerShape(c.radius)).border(c.borderWidth, c.border, RoundedCornerShape(c.radius))
                    .background(checker()).background(color).clickable { open = !open },
            )
            Text(title, color = c.text, fontSize = 13.sp, modifier = Modifier.padding(start = 10.dp).weight(1f))
            // a pipette: take any colour from the screen
            if (mlabeler.app.ScreenColor.supported) IconBtn(Icons.pipette, pipetteT(), size = 26.dp, tint = c.muted) {
                mlabeler.app.ScreenColor.pick { argb -> if (argb != null) onChange(Color(argb or (0xFF shl 24)).copy(alpha = color.alpha)) }
            }
            Field(text, { v -> text = v; ThemeFiles.color(v)?.let(onChange) }, Modifier.width(110.dp), textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp))
            if (onRemove != null) IconBtn(Icons.close, S.removeFromList(), size = 26.dp) { onRemove() }
        }
        if (open) {
            // the sliders keep their own values: moving one never moves another, even where a colour has no hue
            // (grey) or no saturation (black); only a change from outside (typed, picked) resets them
            var hsv by remember { mutableStateOf(toHsv(color)) }
            var sent by remember { mutableStateOf<Int?>(null) }
            LaunchedEffect(color) {
                if (sent != color.toArgb()) {
                    val n = toHsv(color)
                    hsv = floatArrayOf(if (n[1] == 0f || n[2] == 0f) hsv[0] else n[0], if (n[2] == 0f) hsv[1] else n[1], n[2])
                }
            }
            fun set(h: Float, sat: Float, v: Float, a: Float = color.alpha) {
                hsv = floatArrayOf(h, sat, v)
                val col = Color.hsv(h.coerceIn(0f, 359.9f), sat.coerceIn(0f, 1f), v.coerceIn(0f, 1f), a)
                sent = col.toArgb()
                onChange(col)
            }
            Column(Modifier.padding(start = 38.dp)) {
                ValueSlider(L("Hue", "Оттенок")(), hsv[0], 0f..360f, "°") { set(it, hsv[1], hsv[2]) }
                ValueSlider(L("Saturation", "Насыщенность")(), hsv[1], 0f..1f, "%", factor = 100f) { set(hsv[0], it, hsv[2]) }
                ValueSlider(L("Brightness", "Яркость")(), hsv[2], 0f..1f, "%", factor = 100f) { set(hsv[0], hsv[1], it) }
                ValueSlider(L("Opacity", "Непрозрачность")(), color.alpha, 0f..1f, "%", factor = 100f) { set(hsv[0], hsv[1], hsv[2], it) }
            }
        }
    }
}

private fun checker() = Brush.linearGradient(listOf(Color(0xFF888888), Color(0xFFCCCCCC)))

private fun toHsv(c: Color): FloatArray {
    val r = c.red; val g = c.green; val b = c.blue
    val mx = max(r, max(g, b)); val mn = min(r, min(g, b)); val d = mx - mn
    val h = when {
        d == 0f -> 0f
        mx == r -> 60f * (((g - b) / d) % 6f)
        mx == g -> 60f * ((b - r) / d + 2f)
        else -> 60f * ((r - g) / d + 4f)
    }.let { if (it < 0) it + 360f else it }
    val s = if (mx == 0f) 0f else d / mx
    return floatArrayOf(h, s, mx)
}

internal val crispT = L("No smoothing (hard pixel edges)", "Без сглаживания (чёткие пиксели)")
private val crispNote = L("Corners keep their rounding but are drawn as pixel steps; text, sliders and switches without smoothing, as in old programs. On Android text stays smoothed.",
    "Скругления сохраняются, но рисуются пиксельными ступенями; текст, ползунки и переключатели без сглаживания, как в старых программах. На Android текст остаётся сглаженным.")
private val fontT = L("Interface font", "Шрифт интерфейса")
private val fontTheme = L("As in the theme", "Как в теме")
private val fontSearch = L("Find a font", "Найти шрифт")
private val fontSample = L("Sample: a i u e o  ка са на  0:01.250", "Пример: a i u e o  ка са на  0:01.250")

/** Any font installed in the system, with a preview of each. */
@Composable
private fun FontPicker(app: AppState) {
    val c = T.c
    val names = remember { mlabeler.app.systemFontNames() }
    var query by remember { mutableStateOf("") }
    var open by remember { mutableStateOf(false) }
    val cur = app.settings.font
    Fold(fontT()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // the mouse wheel over the font name steps through the fonts, as in text editors
            Box(Modifier.pointerInput(names) {
                awaitPointerEventScope {
                    while (true) {
                        val ev = awaitPointerEvent()
                        if (ev.type != androidx.compose.ui.input.pointer.PointerEventType.Scroll || names.isEmpty()) continue
                        val dy = ev.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                        if (dy == 0f) continue
                        val i = names.indexOf(app.settings.font)
                        val next = (if (i < 0) 0 else i + (if (dy > 0) 1 else -1)).coerceIn(0, names.size - 1)
                        app.update { it.copy(font = names[next]) }
                        ev.changes.forEach { it.consume() }
                    }
                }
            }) {
                Btn((cur.ifEmpty { fontTheme() }) + "  ▾") { open = !open }
            }
            if (cur.isNotEmpty()) Btn(fontTheme()) { app.update { it.copy(font = "") } }
        }
        Text(fontSample(), color = c.muted, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
        SwitchLine(crispT(), app.settings.crisp) { v -> app.update { it.copy(crisp = v) } }
        Text(crispNote(), color = c.muted, fontSize = 11.sp)
        if (open && names.isNotEmpty()) {
            Field(query, { query = it }, Modifier.fillMaxWidth().padding(top = 8.dp), placeholder = fontSearch())
            val shown = remember(query, names) { names.filter { query.isBlank() || it.contains(query.trim(), ignoreCase = true) } }
            androidx.compose.foundation.lazy.LazyColumn(
                Modifier.padding(top = 6.dp).fillMaxWidth().height(240.dp).border(c.borderWidth, c.border, RoundedCornerShape(c.radius)),
            ) {
                items(shown.size) { i ->
                    val n = shown[i]
                    val fam = remember(n) { mlabeler.app.systemFontFamily(n) }
                    Text(
                        n, fontFamily = fam, fontSize = 15.sp, color = if (n == cur) c.accent else c.text, maxLines = 1,
                        modifier = Modifier.fillMaxWidth().background(if (n == cur) c.accent.copy(alpha = 0.12f) else Color.Transparent)
                            .clickable { app.update { it.copy(font = n) } }.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}
