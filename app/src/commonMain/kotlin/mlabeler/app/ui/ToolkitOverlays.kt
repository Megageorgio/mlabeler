package mlabeler.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import mlabeler.app.theme.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import mlabeler.app.i18n.L
import mlabeler.app.state.EditorState
import mlabeler.app.theme.T

private val working = L("Autolabel is running", "Идёт авторазметка")
private val waitHint = L("While autolabel runs, the labels can't be changed, so the result is placed exactly where it belongs.",
    "Пока идёт авторазметка, разметку изменить нельзя: так результат будет помещён точно на своё место.")
private val otherHint = L("The first time the toolkit may install what it needs; later this takes a moment.",
    "В первый раз тулкит может устанавливать нужное; потом это занимает мгновение.")
private val elapsed = L("{0} so far", "прошло {0}")
private val stopT = L("Stop", "Остановить")
private val modelResult = L("Model result", "Результат модели")
private val accept = L("Accept", "Принять")
private val acceptHint = L("Put it into your labels (can be undone with Ctrl+Z)", "Записать в вашу разметку (отменяется Ctrl+Z)")
private val discard = L("Remove", "Убрать")

/** Covers the editor while the toolkit works on this file. */
@Composable
fun AutolabelBusy(ed: EditorState) {
    if (ed.toolkitBusy == null) return
    val c = T.c
    Box(
        Modifier.fillMaxSize().background(c.bg.copy(alpha = 0.55f))
            .clickable(remember { MutableInteractionSource() }, null) { },
        contentAlignment = Alignment.Center,
    ) { ToolkitBusyCard(ed, ed.toolkitTitle ?: working(), if (ed.toolkitTitle != null) otherHint() else waitHint()) { ed.cancelToolkit() } }
}

/** What the toolkit is doing for [ed]: the steps so far, the current one with its numbers, the time, a stop button. */
@Composable
fun ToolkitBusyCard(ed: EditorState, title: String, hint: String, onStop: () -> Unit) {
    val stage = ed.toolkitBusy ?: return
    val c = T.c
    run {
        val shape = RoundedCornerShape(c.radius * 2)
        Column(
            Modifier.widthIn(max = 420.dp).padding(16.dp).clip(shape).background(c.panel).border(c.borderWidth, c.border, shape).padding(20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(20.dp), color = c.accent, strokeWidth = 2.dp)
                Text(title, color = c.text, fontSize = 16.sp, modifier = Modifier.padding(start = 12.dp))
            }
            // earlier steps, then the current one with its numbers
            for (s in ed.toolkitSteps) Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.Icon(Icons.check, null, Modifier.size(14.dp), tint = c.muted)
                Text(s, color = c.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 4.dp))
            }
            Text(stage, color = c.text, fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
            // the numbers of the step: which file is downloading, how much of it, how fast, how long still
            val job = ed.toolkitDetail
            job?.fileLine()?.let { Text(it, color = c.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp)) }
            job?.numbers()?.let { Text(it, color = c.text, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp)) }
            val p = ed.toolkitProgress
            if (p != null && p > 0) {
                LinearProgressIndicator(
                    progress = { p.toFloat().coerceIn(0f, 1f) }, color = c.accent, trackColor = c.border,
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(4.dp),
                )
            } else LinearProgressIndicator(color = c.accent, trackColor = c.border, modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(4.dp))
            var now by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(kotlin.time.Clock.System.now().toEpochMilliseconds()) }
            androidx.compose.runtime.LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(1000); now = kotlin.time.Clock.System.now().toEpochMilliseconds() } }
            val secs = ((now - ed.toolkitBusySince) / 1000).coerceAtLeast(0)
            val pct = if (p != null && p > 0) "${(p * 100).toInt()}%  ·  " else ""
            Text(pct + elapsed.format("${secs / 60}:${(secs % 60).toString().padStart(2, '0')}"), color = c.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            Text(hint, color = c.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp))
            Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.End) {
                Btn(stopT()) { onStop() }
            }
        }
    }
}

/** One line per model result of this file: accept it into the labels or remove it. */
@Composable
fun ModelResultsBar(ed: EditorState) {
    val results = ed.modelReferences.filter { !ed.isHidden(it) }
    if (results.isEmpty()) return
    val c = T.c
    Column(Modifier.fillMaxWidth().background(c.panelAlt)) {
        for (r in results) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(modelResult() + ": ", color = c.muted, fontSize = 13.sp)
                Text(r.name, color = c.text, fontSize = 13.sp, maxLines = 1)
                r.range?.let { (a, b) -> Text("${formatTime(a)} – ${formatTime(b)}", color = c.muted, fontSize = 12.sp) }
                Tip(acceptHint()) { Btn(accept(), primary = true, icon = Icons.check) { ed.acceptModelResult(r) } }
                Tip(addAsTierHint()) { Btn(addAsTierT(), icon = Icons.layers) { ed.referenceToTier(r) } }
                Btn(discard(), icon = Icons.close) { ed.dropModelResult(r) }
                Tip(hideHint()) { Btn(hideT(), icon = Icons.eyeOff) { ed.setHidden(r, true) } }
            }
        }
    }
}

private val hideT = mlabeler.app.i18n.L("Hide", "Скрыть")
private val addAsTierT = mlabeler.app.i18n.L("Add as a tier", "Добавить как слой")
private val addAsTierHint = mlabeler.app.i18n.L("Keep the labels as they are and add the result as a new tier (empty outside its part); Ctrl+Z undoes it",
    "Оставить разметку как есть и добавить результат новым слоем (вне его участка пустым); Ctrl+Z отменит")
private val hideHint = mlabeler.app.i18n.L("Keep it for later: it stays in Details → Compare, where it can be shown again or removed",
    "Отложить: результат останется в Подробности → Сравнение, где его можно снова показать или удалить")
