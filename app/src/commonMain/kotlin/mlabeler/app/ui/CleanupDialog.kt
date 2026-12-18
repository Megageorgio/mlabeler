package mlabeler.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import mlabeler.app.i18n.L
import mlabeler.app.i18n.S
import mlabeler.app.state.AppState
import mlabeler.app.state.CleanSettings
import mlabeler.app.theme.T
import mlabeler.core.model.IntervalTier

private val title = L("Clean the recording", "Чистка записи")
private val promise = L(
    "The file keeps its sample rate, bit depth and channels. Only what is repaired changes; every other sample stays exactly as it was. The first version is kept in the folder's .mlabeler/backup.",
    "Файл сохраняет частоту, разрядность и каналы. Меняется только то, что исправляется, — все остальные сэмплы остаются точно такими же. Первая версия хранится в .mlabeler/backup папки.",
)
private val whereT = L("Where", "Где")
private val selectionT = L("Selected part", "Выделенный фрагмент")
private val wholeT = L("Whole recording", "Вся запись")
private val clicksT = L("Clicks", "Щелчки")
private val clicksHint = L("Finds short pops and clicks and rebuilds just those few samples from the sound around them.",
    "Находит короткие щелчки и восстанавливает только эти несколько сэмплов по звуку вокруг.")
private val sensitivityT = L("Sensitivity", "Чувствительность")
private val maxWidthT = L("Longest click", "Самый длинный щелчок")
private val findT = L("Find", "Найти")
private val repairFoundT = L("Repair found ({0})", "Исправить найденные ({0})")
private val clearT = L("Clear marks", "Убрать отметки")
private val repairT = L("Repair the selected part", "Исправить выделенный фрагмент")
private val repairHint = L("Select a click by hand (up to 100 ms) and rebuild it from both sides.",
    "Выделите щелчок вручную (до 100 мс) и восстановите его по звуку с обеих сторон.")
private val repairBtn = L("Repair", "Исправить")
private val muteT = L("Silence or cut out", "Заглушить или вырезать")
private val muteHint = L("Silencing keeps the length (Ctrl+Shift+M in the editor); cutting out makes the recording shorter and moves the labels after it back (Ctrl+X). Both work on the selection or the selected phoneme and are undone with Ctrl+Z.",
    "Заглушение сохраняет длину (в редакторе Ctrl+Shift+M); вырезание укорачивает запись и сдвигает разметку после фрагмента назад (Ctrl+X). Оба действуют на выделение или выбранную фонему и отменяются через Ctrl+Z.")
private val cutBtn = L("Cut out", "Вырезать")
private val levelT = L("Level and edges", "Громкость и края")
private val levelHint = L("Normalising works on the chosen part (above) or the whole file; fades on the selection. Trimming cuts silence off both ends of the file and moves the labels with the sound. All are undone with Ctrl+Z.",
    "Нормализация действует на выбранное выше (фрагмент или весь файл), плавные края — на выделение. Обрезка убирает тишину с обоих концов файла и сдвигает разметку вместе со звуком. Всё отменяется через Ctrl+Z.")
private val normDbT = L("Loudest point after normalising", "Самая громкая точка после нормализации")
private val normalizeBtn = L("Normalise", "Нормализовать")
private val gainT = L("Change the level by", "Изменить громкость на")
private val gainBtn = L("Change the level", "Изменить громкость")
private val fadeInBtn = L("Fade in", "Плавное начало")
private val fadeOutBtn = L("Fade out", "Плавный конец")
private val trimDbT = L("Silence is quieter than (from the loudest part)", "Тишина — тише чем (от самого громкого)")
private val trimPadT = L("Silence kept at each end", "Оставить тишины с каждого края")
private val trimBtn = L("Trim silence at the ends", "Обрезать тишину по краям")
private val muteBtn = L("Silence the selection", "Заглушить выделенное")
private val noiseT = L("Noise", "Шум")
private val noiseHint = L(
    "Lowers steady noise (hum, hiss) where it's quieter than the voice. Unlike the tools above it changes the whole processed part: listen first.",
    "Снижает ровный шум (гул, шипение) там, где он тише голоса. В отличие от инструментов выше, меняет весь обрабатываемый фрагмент — сначала прослушайте результат.",
)
private val profileT = L("Take the noise from the selected part", "Взять шум из выделенного фрагмента")
private val profileFromT = L("Noise taken from {0} – {1}", "Шум взят из {0} – {1}")
private val noProfile = L("Select a part with noise only (a pause) and take it first.", "Сначала выделите фрагмент, содержащий только шум (паузу), и возьмите его.")
private val reductionT = L("Lower by", "Снизить на")
private val noiseSensT = L("Sensitivity", "Чувствительность")
private val smoothingT = L("Frequency smoothing", "Сглаживание по частоте")
private val previewT = L("Listen", "Прослушать")
private val applyT = L("Apply", "Применить")
private val undoT = L("Undo the last change", "Отменить последнее изменение")
private val originalT = L("Restore the original", "Восстановить исходную запись")
private val bandsT = L("bands", "полос")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CleanupDialog(app: AppState) {
    val ed = app.editor ?: return
    val c = T.c
    fun close() { app.showCleanup = false; ed.requestFocus() }
    Overlay({ close() }, 640) {
        Column(Modifier.scrollWithHint().padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title(), color = c.text, fontSize = 17.sp, modifier = Modifier.weight(1f))
                IconBtn(Icons.close, S.close()) { close() }
            }
            Text(promise(), color = c.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            CleanupTools(app, ed, compact = false)
        }
    }
}

private val silenceT = L("Silence", "Тишина")
private val silenceHint = L("Puts silence of the chosen length into the recording: at the start of the selection, or at the cursor when nothing is selected. The recording gets longer, the labels after that place move later, the label that contains it gets longer. Ctrl+Z undoes it.",
    "Вставляет в запись тишину заданной длины: в начало выделения, а если ничего не выделено — в позицию курсора. Запись становится длиннее, разметка после этого места сдвигается позже, метка, в которую попало место вставки, растягивается. Отмена — Ctrl+Z.")
private val silenceLenT = L("Length of the silence", "Длина тишины")
private val insertBtn = L("Insert silence", "Вставить тишину")

/**
 * The title of a folding section of the tools: a line above it (the first section has none of its own), an arrow,
 * and a click on the title folds or unfolds the section. Which ones are folded is kept in the settings.
 * Returns true when the section is folded: its content is then not drawn.
 */
@Composable
private fun sectionHead(app: AppState, id: String, title: String, hint: String, compact: Boolean): Boolean {
    val c = T.c
    val folded = id in app.settings.layout.cleanFolded
    Divider()
    Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f, fill = false).clip(RoundedCornerShape(c.radius))
                .clickable { app.update { st -> st.copy(layout = st.layout.copy(cleanFolded = if (folded) st.layout.cleanFolded - id else st.layout.cleanFolded + id)) } }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(if (folded) "\u25B8" else "\u25BE", color = c.muted, fontSize = 13.sp, modifier = Modifier.width(16.dp))
            ToolTitle(title)
        }
        if (compact && !folded) HelpMark(hint, Modifier.padding(horizontal = 4.dp))
    }
    return folded
}

/** The title of a group of sound tools: larger and brighter than the small section titles elsewhere. */
@Composable
private fun ToolTitle(title: String, modifier: Modifier = Modifier) {
    val c = T.c
    Text(if (c.square) title.uppercase() else title, color = c.text, fontSize = 14.sp, letterSpacing = if (c.square) 1.sp else 0.2.sp, modifier = modifier)
}

/** Room between the last control of a section and the line of the next one. */
@Composable
private fun SectionEnd() = Spacer(Modifier.height(12.dp))

/** A short explanation as a "?" next to a heading (narrow panels), or as text under it (the dialog). */
@Composable
private fun Hint(text: String, compact: Boolean) {
    if (!compact) Text(text, color = T.c.muted, fontSize = 12.sp)
}

@Composable
private fun Heading(title: String, hint: String, compact: Boolean) {
    Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        ToolTitle(title, Modifier.weight(1f, fill = false))
        if (compact) HelpMark(hint, Modifier.padding(horizontal = 4.dp))
    }
}

/**
 * Every tool that changes the recording: in the clean-up dialog, and (compact, explanations behind "?") in the
 * sound panel. The quick ones come first.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CleanupTools(app: AppState, ed: mlabeler.app.state.EditorState, compact: Boolean) {
    val c = T.c
    val cl = ed.cleanup
    val cs = app.settings.clean
    fun set(f: (CleanSettings) -> CleanSettings) = app.update { it.copy(clean = f(it.clean)) }
    val dflt = CleanSettings()
    val selected: Pair<Double, Double>? = ed.range ?: ed.selectedInterval()?.let { r ->
        (ed.doc?.tiers?.getOrNull(r.tier) as? IntervalTier)?.let { it.startOf(r.index) to it.endOf(r.index) }
    }
    var whole by remember { mutableStateOf(selected == null) }
    val scope = if (whole || selected == null) null else selected
    val gap = Arrangement.spacedBy(8.dp)

    Heading(whereT(), "", false)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (selected != null) Chip(selectionT(), !whole) { whole = false }
        Chip(wholeT(), whole || selected == null) { whole = true }
    }
    scope?.let { Text("${formatTime(it.first)} – ${formatTime(it.second)}", color = c.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp)) }
    SectionEnd()

    if (!sectionHead(app, "mute", muteT(), muteHint(), compact)) {
        Hint(muteHint(), compact)
        FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = gap, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Btn(muteBtn(), enabled = selected != null && !cl.busy, icon = Icons.mute) { selected?.let { cl.silence(it) } }
            Btn(cutBtn(), enabled = selected != null && !cl.busy, icon = Icons.segments) { selected?.let { cl.cut(it) } }
        }
        SectionEnd()
    }

    if (!sectionHead(app, "silence", silenceT(), silenceHint(), compact)) {
        Hint(silenceHint(), compact)
        ValueSlider(silenceLenT(), cs.silenceMs, 10f..5000f, S.msUnit(), default = dflt.silenceMs) { v -> set { it.copy(silenceMs = ((v / 10).toInt() * 10).toFloat().coerceAtLeast(10f)) } }
        val canInsert = ed.item != null && ed.mode != mlabeler.app.state.Mode.Oto && !cl.busy
        Row(Modifier.padding(top = 6.dp)) {
            Btn(insertBtn(), enabled = canInsert, icon = Icons.insertSilence) { cl.insertSilence(selected?.first ?: ed.cursor ?: ed.viewStart, cs.silenceMs / 1000.0) }
        }
        SectionEnd()
    }

    if (!sectionHead(app, "level", levelT(), levelHint(), compact)) {
        Hint(levelHint(), compact)
        ValueSlider(normDbT(), cs.normalizeDb, -12f..0f, "dB", decimals = 1, default = dflt.normalizeDb) { v -> set { it.copy(normalizeDb = (v * 10).toInt() / 10f) } }
        FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = gap, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Btn(normalizeBtn(), enabled = !cl.busy, icon = Icons.normalize) { cl.normalize(scope) }
        }
        ValueSlider(gainT(), cs.gainDb, -24f..24f, "dB", decimals = 1, default = dflt.gainDb) { v -> set { it.copy(gainDb = (v * 10).toInt() / 10f) } }
        FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = gap, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Btn(gainBtn(), enabled = !cl.busy && cs.gainDb != 0f, icon = Icons.volume) { cl.gain(scope, cs.gainDb) }
            Btn(fadeInBtn(), enabled = selected != null && !cl.busy, icon = Icons.fadeIn) { selected?.let { cl.fade(it, true) } }
            Btn(fadeOutBtn(), enabled = selected != null && !cl.busy, icon = Icons.fadeOut) { selected?.let { cl.fade(it, false) } }
        }
        ValueSlider(trimDbT(), cs.trimThresholdDb, -70f..-20f, "dB", default = dflt.trimThresholdDb) { v -> set { it.copy(trimThresholdDb = v.toInt().toFloat()) } }
        ValueSlider(trimPadT(), cs.trimPadMs, 0f..1000f, mlabeler.app.i18n.S.msUnit(), default = dflt.trimPadMs) { v -> set { it.copy(trimPadMs = ((v / 10).toInt() * 10).toFloat()) } }
        Row(Modifier.padding(top = 6.dp)) { Btn(trimBtn(), enabled = !cl.busy, icon = Icons.trim) { cl.trimSilence() } }
        SectionEnd()
    }

    if (!sectionHead(app, "clicks", clicksT(), clicksHint(), compact)) {
        Hint(clicksHint(), compact)
        ValueSlider(sensitivityT(), cs.clickSensitivity, 1f..10f, decimals = 1, default = dflt.clickSensitivity) { v -> set { it.copy(clickSensitivity = v) } }
        ValueSlider(maxWidthT(), cs.clickMaxMs, 0.5f..20f, S.msUnit(), decimals = 1, default = dflt.clickMaxMs) { v -> set { it.copy(clickMaxMs = v) } }
        FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = gap, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Btn(findT(), enabled = !cl.busy, icon = Icons.search) { cl.findClicks(scope) }
            Btn(repairFoundT.format(cl.found.size), primary = true, enabled = cl.found.isNotEmpty() && !cl.busy, icon = Icons.heal) { cl.repairFound() }
            if (cl.found.isNotEmpty()) Btn(clearT(), icon = Icons.close) { cl.clearFound(); if (compact) ed.requestFocus() }
        }
        SectionEnd()
    }

    if (!sectionHead(app, "repair", repairT(), repairHint(), compact)) {
        Hint(repairHint(), compact)
        Row(Modifier.padding(top = 6.dp)) { Btn(repairBtn(), enabled = selected != null && !cl.busy, icon = Icons.heal) { selected?.let { cl.repairRange(it) } } }
        SectionEnd()
    }

    if (!sectionHead(app, "noise", noiseT(), noiseHint(), compact)) {
        Hint(noiseHint(), compact)
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = gap, verticalAlignment = Alignment.CenterVertically) {
            Btn(profileT(), enabled = selected != null && !cl.busy, icon = Icons.pipette) { selected?.let { cl.takeNoiseProfile(it) } }
        }
        val pf = cl.profileFrom
        Text(if (pf != null) profileFromT.format(formatTime(pf.first), formatTime(pf.second)) else noProfile(), color = c.muted, fontSize = 12.sp,
            modifier = Modifier.padding(top = 4.dp))
        ValueSlider(reductionT(), cs.noiseReductionDb, 0f..40f, "dB", default = dflt.noiseReductionDb) { v -> set { it.copy(noiseReductionDb = v) } }
        ValueSlider(noiseSensT(), cs.noiseSensitivityDb, 0f..24f, "dB", decimals = 1, default = dflt.noiseSensitivityDb) { v -> set { it.copy(noiseSensitivityDb = v) } }
        ValueSlider(smoothingT(), cs.noiseSmoothing.toFloat(), 0f..12f, bandsT(), default = dflt.noiseSmoothing.toFloat()) { v -> set { it.copy(noiseSmoothing = v.toInt()) } }
        FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = gap, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Btn(previewT(), enabled = cl.noiseProfile != null && !cl.busy, icon = Icons.play) { cl.previewNoise(scope ?: (ed.viewStart to ed.viewStart + ed.visibleDuration)) }
            Btn(applyT(), primary = true, enabled = cl.noiseProfile != null && !cl.busy, icon = Icons.check) { cl.reduceNoise(scope) }
        }
        SectionEnd()
    }

    Divider()
    FlowRow(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = gap, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Btn(undoT(), enabled = cl.canUndo && !cl.busy, icon = Icons.undo) { cl.undo() }
        Btn(originalT(), enabled = cl.hasOriginal() && !cl.busy, icon = Icons.restore) { cl.restoreOriginal() }
    }
}

private val brushT = L("Brush on the spectrogram", "Кисть по спектрограмме")
private val brushHint = L(
    "Paint over a sound on the spectrogram (a breath, a click, a hum) and press Delete: those frequencies go at those moments, the rest stays. Every stroke adds to the selection; Alt or the right button erases from it. Until the selection is removed, Ctrl+Z takes strokes back one by one and Esc clears it; after that Ctrl+Z undoes the change of the sound.",
    "Закрасьте звук на спектрограмме (вдох, щелчок, гул) и нажмите Delete: эти частоты в эти моменты уходят, остальное остаётся. Каждый мазок добавляется к выделению; Alt или правая кнопка стирают из него. Пока выделенное не убрано, Ctrl+Z отменяет мазки по одному, а Esc снимает всё выделение; после этого Ctrl+Z отменяет изменение звука.",
)
private val brushOnT = L("Paint with the brush", "Рисовать кистью")
private val brushSizeT = L("Size", "Размер")
private val brushSoftT = L("Soft edge", "Мягкость края")
private val brushDbT = L("Lower by", "Насколько убрать")
private val brushEraseT = L("Remove the painted (Delete)", "Убрать закрашенное (Delete)")
private val brushUndoT = L("Undo a stroke (Ctrl+Z)", "Отменить мазок (Ctrl+Z)")
private val brushClearT = L("Clear the brush selection (Esc)", "Снять выделение кистью (Esc)")

/** The spectrogram brush of sound editing mode: on and off, its size, edge and strength, and removing what it painted. */
@Composable
fun BrushTools(app: AppState, ed: mlabeler.app.state.EditorState) {
    val c = T.c
    val cs = app.settings.clean
    val dflt = CleanSettings()
    fun set(f: (CleanSettings) -> CleanSettings) = app.update { it.copy(clean = f(it.clean)) }
    Heading(brushT(), brushHint(), true)
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(brushOnT(), color = c.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Toggle(ed.brush, { v -> ed.brush = v; if (!v) ed.brushAt = null })
    }
    if (ed.brush) {
        ValueSlider(brushSizeT(), cs.brushSize, 4f..80f, "px", default = dflt.brushSize) { v -> set { it.copy(brushSize = v.toInt().toFloat()) } }
        ValueSlider(brushSoftT(), cs.brushSoftness * 100, 0f..100f, "%", default = dflt.brushSoftness * 100) { v -> set { it.copy(brushSoftness = v.toInt() / 100f) } }
        ValueSlider(brushDbT(), cs.brushReductionDb, 6f..80f, "dB", default = dflt.brushReductionDb) { v -> set { it.copy(brushReductionDb = v.toInt().toFloat()) } }
        ed.maskVersion // drawn again when the painting changes
        val painted = !ed.spectralMask.isEmpty()
        FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Btn(brushEraseT(), primary = true, enabled = painted && !ed.cleanup.busy, icon = Icons.eraser) { ed.cleanup.erasePainted() }
            // (these two go away when there is nothing left for them, and the keyboard would go with them)
            if (ed.canUndoBrush) Btn(brushUndoT(), icon = Icons.undo) { ed.undoBrushStroke(); ed.requestFocus() }
            if (painted) Btn(brushClearT(), icon = Icons.close) { ed.clearMask(); ed.requestFocus() }
        }
    }
}
