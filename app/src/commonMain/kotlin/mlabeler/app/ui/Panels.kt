@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package mlabeler.app.ui

import androidx.compose.foundation.layout.fillMaxHeight
import mlabeler.app.theme.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import mlabeler.app.Platform
import mlabeler.app.i18n.S
import mlabeler.app.i18n.L
import mlabeler.app.state.EditorState
import mlabeler.app.fileDrop
import mlabeler.app.state.FileFilter
import mlabeler.app.state.Selection
import mlabeler.app.theme.T
import mlabeler.core.check.Problem
import mlabeler.core.edit.Edits
import mlabeler.core.edit.IntervalRef
import mlabeler.core.io.Paths
import mlabeler.core.model.IntervalTier
import mlabeler.core.model.name

@Composable
fun FilesPanel(ed: EditorState, modifier: Modifier = Modifier, onOpened: () -> Unit = {}) {
    val c = T.c
    var dropHover by remember { mutableStateOf(false) }
    // recordings dropped on the list are copied into this folder
    Box(modifier.fileDrop({ dropHover = it }) { ed.addFiles(it) > 0 }) {
    FilesList(ed, Modifier.fillMaxSize(), onOpened)
    if (dropHover) DropHint(dropAdd.format(Paths.name(ed.workspace.root)))
    }
}

@Composable
private fun FilesList(ed: EditorState, modifier: Modifier, onOpened: () -> Unit) {
    val c = T.c
    val hasDirs = ed.items.any { '/' in it.id }
    var tree by remember(ed.workspace) { mutableStateOf(ed.workspace.state.tree) }
    var folded by remember(ed.workspace) { mutableStateOf(ed.workspace.state.folded) }
    // labels' last change, shown as "5 min" and refreshed every minute
    var now by remember { mutableStateOf(kotlin.time.Clock.System.now().toEpochMilliseconds()) }
    // a file's menu (right click or long press) and the dialogs it opens
    var menuFor by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(60_000); now = kotlin.time.Clock.System.now().toEpochMilliseconds() } }
    Column(modifier.background(c.panel)) {
        Column(Modifier.padding(start = 10.dp, end = 10.dp, top = 10.dp)) {
            Field(ed.query, { ed.query = it }, Modifier.fillMaxWidth(), placeholder = searchHint())
            // chips wrap onto more lines in a narrow panel (a sideways scroll can't be reached with a wheel)
            androidx.compose.foundation.layout.FlowRow(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Chip(S.all(), ed.filter == FileFilter.All) { ed.filter = FileFilter.All }
                Chip(S.notDone(), ed.filter == FileFilter.NotDone) { ed.filter = FileFilter.NotDone }
                Chip(S.starred(), ed.filter == FileFilter.Starred) { ed.filter = FileFilter.Starred }
                Chip(S.noLabels(), ed.filter == FileFilter.NoLabels) { ed.filter = FileFilter.NoLabels }
                if (hasDirs) Tip(treeHint()) {
                    Chip(treeT(), tree) { tree = !tree; ed.workspace.updateState { it.copy(tree = tree) } }
                }
            }
        }
        // worked out again only when the files, the search, the filter or a mark change (not on every redraw)
        val list by remember(ed) { androidx.compose.runtime.derivedStateOf { ed.filtered() } }
        // grouped by subfolder: a heading row per folder (click folds it), its files below
        val rows: List<FileRow> = remember(list, tree, folded, hasDirs) {
            if (!tree || !hasDirs) list.map { FileRow(it.first, it.second) }
            else buildList {
                val groups = list.groupBy { it.second.id.substringBeforeLast('/', "") }
                for (dir in groups.keys.sortedWith(compareBy(mlabeler.core.io.naturalOrder()) { it.lowercase() })) {
                    val g = groups.getValue(dir)
                    add(FileRow(-1, null, dir, g.size, g.count { ed.marks(it.second).done }))
                    if (dir !in folded) for ((i, item) in g) add(FileRow(i, item))
                }
            }
        }
        val state = rememberLazyListState()
        LaunchedEffect(ed.index) {
            // the open file's folder unfolds
            ed.item?.id?.substringBeforeLast('/', "")?.let { d -> if (tree && hasDirs && d in folded) { folded = folded - d; ed.workspace.updateState { it.copy(folded = folded) } } }
        }
        LaunchedEffect(ed.index, rows) {
            val pos = rows.indexOfFirst { it.index == ed.index && it.item != null }
            if (pos >= 0 && (pos < state.firstVisibleItemIndex || pos > state.firstVisibleItemIndex + state.layoutInfo.visibleItemsInfo.size - 2)) {
                state.animateScrollToItem(maxOf(0, pos - 3))
            }
        }
        // what can be done with the picked files
        if (ed.pickedFiles.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().background(c.panelAlt).padding(start = 10.dp, end = 4.dp, top = 2.dp, bottom = 6.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(pickedCountT.format(ed.pickedFiles.size), color = c.text, fontSize = 12.sp, maxLines = 1, softWrap = false,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    IconBtn(Icons.close, unpickT(), size = 28.dp) { ed.clearPicked() }
                }
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (ed.pickedFiles.size > 1) Btn(mergeBtnT()) { ed.app.mergingFiles = true }
                    Btn(trashBtnT()) { ed.app.trashingPicked = true }
                }
            }
        }
        if (ed.items.isEmpty()) {
            Text(S.noFiles(), color = c.muted, fontSize = 13.sp, modifier = Modifier.padding(14.dp))
        } else if (list.isEmpty()) {
            Text(S.nothingFound(), color = c.muted, fontSize = 13.sp, modifier = Modifier.padding(14.dp))
        }
        androidx.compose.foundation.layout.Box(Modifier.weight(1f).fillMaxWidth()) {
        LazyColumn(Modifier.fillMaxSize(), state = state) {
            items(rows, key = { r -> r.item?.id ?: ("dir:" + r.dir) }) { r ->
                if (r.item == null) {
                    // a folder heading
                    val open = r.dir !in folded
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = if (Platform.isMobile) 44.dp else 28.dp).background(c.panelAlt)
                            .clickable { folded = if (open) folded + r.dir else folded - r.dir; ed.workspace.updateState { it.copy(folded = folded) } }
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(if (open) Icons.down else Icons.right, null, Modifier.size(14.dp), tint = c.muted)
                        Spacer(Modifier.width(6.dp))
                        Text(r.dir.ifEmpty { Paths.name(ed.workspace.root) }.replace("/", " / "), color = c.text, fontSize = 13.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Text("${r.done}/${r.count}", color = c.muted, fontSize = 11.sp, modifier = Modifier.padding(start = 6.dp))
                    }
                    return@items
                }
                val i = r.index
                val item = r.item
                val marks = ed.marks(item)
                val current = i == ed.index
                Box {
                MenuPopup(menuFor == item.id, onDismiss = { menuFor = null }, focusable = true) {
                    FileMenu(ed, i, item, onOpened, onRename = { ed.app.renamingFile = i }, onTrash = { ed.app.trashingFile = i }) { menuFor = null }
                }
                Row(
                    Modifier.fillMaxWidth()
                        .heightIn(min = if (Platform.isMobile) 52.dp else 34.dp)
                        .background(if (current) c.accent.copy(alpha = if (c.square) 1f else 0.16f) else if (item.id in ed.pickedFiles) c.accent.copy(alpha = 0.09f) else if (menuFor == item.id) c.panelAlt else c.panel)
                        .withContextMenuMods(onMenu = { menuFor = item.id }) { ctrl, shift ->
                            when {
                                ctrl -> ed.togglePicked(item)
                                shift -> ed.pickRange(item)
                                // on phones, while files are picked a tap picks more
                                Platform.isMobile && ed.pickedFiles.isNotEmpty() -> ed.togglePicked(item)
                                else -> { ed.clearPicked(); ed.open(i); onOpened() }
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val fg = if (current && c.square) c.onAccent else c.text
                    // a finished file has a tick, not only a green dot (the colours alone are hard to tell apart for
                    // some people), and screen readers say it
                    // (Settings → Interface can bring the dot back)
                    val tick = marks.done && !ed.app.settings.layout.doneDot
                    if (tick) Icon(Icons.check, S.done(), Modifier.size(12.dp), tint = c.ok)
                    else Box(
                        Modifier.size(8.dp).clip(CircleShape).background(
                            when {
                                marks.done -> c.ok
                                item.labelPath != null -> c.muted.copy(alpha = 0.6f)
                                else -> c.muted.copy(alpha = 0.15f)
                            },
                        ),
                    )
                    Spacer(Modifier.width(if (tick) 6.dp else 10.dp))
                    if (item.id in ed.pickedFiles) { Icon(Icons.check, null, Modifier.size(14.dp), tint = if (current && c.square) c.onAccent else c.accent); Spacer(Modifier.width(6.dp)) }
                    Column(Modifier.weight(1f)) {
                        Text(Paths.name(item.id), color = fg, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val sub = buildList {
                            val dir = item.id.substringBeforeLast('/', "")
                            if (dir.isNotEmpty() && !(tree && hasDirs)) add(dir)
                            if (marks.tag.isNotEmpty()) add("#" + marks.tag)
                        }
                        if (sub.isNotEmpty()) Text(sub.joinToString("  "), color = if (current && c.square) c.onAccent else c.muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    ed.labelTimes[item.id]?.let { t ->
                        Tip(savedAt.format(mlabeler.app.formatDateTime(t))) {
                            Text(ago(now - t), color = if (current && c.square) c.onAccent else c.muted, fontSize = 10.sp, maxLines = 1, modifier = Modifier.padding(start = 6.dp))
                        }
                    }
                    if (marks.star) Icon(Icons.starOn, S.starred(), Modifier.size(14.dp), tint = c.warn)
                }
                }
            }
        }
        LazyScrollbar(state, Modifier.align(Alignment.CenterEnd).fillMaxHeight(), label = { n -> rows.getOrNull(n)?.let { r -> r.item?.let { Paths.name(it.id) } ?: r.dir.ifEmpty { Paths.name(ed.workspace.root) } } })
        }
        Divider()
        val done = ed.items.count { ed.marks(it).done }
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            // the count is already in the status bar when it shows it: here only the bar then
            val st = ed.app.settings
            val inStatus = st.statusBar && "done" in st.status.left + st.status.right
            if (!inStatus) Text(S.doneCount.format(done, ed.items.size), color = c.muted, fontSize = 12.sp)
            if (ed.items.isNotEmpty()) Box(Modifier.padding(top = if (inStatus) 0.dp else 5.dp).fillMaxWidth().height(4.dp).clip(mlabeler.app.theme.RoundedCornerShape(2.dp)).background(c.panelAlt)) {
                Box(Modifier.fillMaxWidth(done.toFloat() / ed.items.size).height(4.dp).background(c.ok))
            }
        }
    }
}

/** A row of the file list: a file ([item]) or, in the folder view, a folder heading ([dir] with its counts). */
private data class FileRow(val index: Int, val item: mlabeler.core.io.Item?, val dir: String = "", val count: Int = 0, val done: Int = 0)

private val treeT = L("Folders", "По папкам")
private val treeHint = L("Group the files by subfolder; a click on a folder folds it", "Сгруппировать файлы по подпапкам; щелчок по папке сворачивает её")
private val probLong = L("Too long", "Слишком длинная")
private val probLongPause = L("Pause too long", "Слишком длинная пауза")
private val probLongPhrase = L("Too long without a pause", "Слишком долго без паузы")
private val dropAdd = L("Drop to add to the folder {0}", "Отпустите — файлы добавятся в папку {0}")
private val agoNow = L("just now", "только что")
private val agoMin = L("{0} min ago", "{0} мин назад")
private val agoHour = L("{0} h ago", "{0} ч назад")
private val agoDay = L("{0} d ago", "{0} дн назад")
private val savedAt = L("Labels saved {0}", "Разметка сохранена {0}")

/** How long ago the labels were saved: "just now", "5 min ago", "3 h ago", "2 d ago". */
private fun ago(ms: Long): String {
    val m = ms / 60_000
    return when {
        m < 1 -> agoNow()
        m < 60 -> agoMin.format(m)
        m < 48 * 60 -> agoHour.format(m / 60)
        else -> agoDay.format(m / 1440)
    }
}

private val searchHint = L("Search by name or phonemes", "Поиск по имени или фонемам")
private val queueTitle = L("Phonemes in advance", "Фонемы заранее")
private val queueHint = L("e.g. SP k a sh i SP", "например: SP k a sh i SP")
private val queueHelp = L("Type the phonemes, then each new boundary names its part with the next one.",
    "Впишите фонемы — каждая новая граница подпишет свою часть следующей из них.")
private val queueNext = L("Next: {0} ({1} left)", "Следующая: {0} (осталось {1})")
private val queueFill = L("Spread over the selection", "Расставить по выделенному")

@Composable
fun Inspector(ed: EditorState, modifier: Modifier = Modifier) {
    if (ed.mode == mlabeler.app.state.Mode.Oto) return OtoInspector(ed, modifier)
    Recompositions.hit("Inspector")
    val c = T.c
    val item = ed.item
    // the labels as last committed: a boundary being dragged changes only the timeline until it is let go (UX spec A3)
    val doc = ed.settledDoc
    val sel = ed.selection
    Column(modifier.background(c.panel).scrollWithHint().padding(horizontal = 14.dp, vertical = 4.dp)) {
        for (id in inspectorOrder(ed.app.settings.layout.inspectorOrder)) when (id) {
            "file" -> if (item != null) InspectorSection(ed, id, S.file()) {
            Text(Paths.name(item.audioPath), color = c.text, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val a = ed.audio
            if (a != null) Text("${formatTime(a.duration)} · ${a.sampleRate} Hz", color = c.muted, fontSize = 12.sp)
            KeyValue(S.labels(), item.labelPath?.let { Paths.name(it) } ?: S.notSavedYet())
            val marks = ed.marks(item)
            androidx.compose.foundation.layout.FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Chip(S.done(), marks.done) { ed.setMarks(item) { it.copy(done = !it.done) } }
                Chip(S.star(), marks.star) { ed.setMarks(item) { it.copy(star = !it.star) } }
            }
            var tag by remember(item.id) { mutableStateOf(marks.tag) }
            Field(
                tag, { tag = it; ed.setMarks(item) { m -> m.copy(tag = it.trim()) } },
                Modifier.fillMaxWidth().padding(top = 6.dp), placeholder = S.tag(),
            )
        
            }
            "selection" -> InspectorSection(ed, id, when (sel) { is Selection.Bound -> S.boundary(); is Selection.Note -> S.note(); else -> S.interval() }) {
        when {
            doc == null -> Unit
            sel is Selection.Interval -> {
                val t = doc.tiers.getOrNull(sel.ref.tier) as? IntervalTier
                if (t != null && sel.ref.index < t.size) {
                    val i = sel.ref.index
                    var text by remember(sel, ed.docVersion) { mutableStateOf(t.texts[i]) }
                    Field(
                        text, { text = it }, Modifier.fillMaxWidth(), placeholder = S.text(),
                        onDone = { ed.setText(sel.ref, text.trim()) },
                    )
                    LaunchedEffect(text) {
                        kotlinx.coroutines.delay(600)
                        if (text.trim() != t.texts[i]) ed.setText(sel.ref, text.trim())
                    }
                    Spacer(Modifier.height(6.dp))
                    KeyValue(S.start(), formatTime(t.startOf(i)))
                    KeyValue(S.end(), formatTime(t.endOf(i)))
                    KeyValue(S.length(), formatMs(t.durationOf(i)))
                    t.confidenceOf(i)?.let { KeyValue(S.confidence(), "${(it * 100).toInt()}%") }
                }
            }
            sel is Selection.Bound -> {
                val t = doc.tiers.getOrNull(sel.ref.tier) as? IntervalTier
                if (t != null && sel.ref.bound < t.bounds.size) {
                    val time = t.bounds[sel.ref.bound]
                    var ms by remember(sel, ed.docVersion) { mutableStateOf(formatMsField(time)) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Field(ms, { ms = it }, Modifier.weight(1f), onDone = {
                            ms.replace(',', '.').toDoubleOrNull()?.let { v -> ed.moveSelectedBound(v / 1000.0) }
                        })
                        Text("  ms", color = c.muted, fontSize = 13.sp)
                    }
                    LiveBoundTime(ed, sel.ref, time)
                    val linked = Edits.linkedBounds(doc, sel.ref)
                    if (linked.isNotEmpty()) KeyValue(S.linked(), linked.joinToString { doc.tiers[it.tier].name })
                }
            }
            sel is Selection.Note -> {
                val t = doc.tiers.getOrNull(sel.tier) as? mlabeler.core.model.NoteTier
                val n = t?.notes?.getOrNull(sel.index)
                if (n != null) {
                    var name by remember(sel, ed.docVersion) { mutableStateOf(mlabeler.core.format.NoteNames.format(n.pitch)) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Field(name, { name = it }, Modifier.weight(1f), onDone = {
                            val v = name.trim()
                            if (v.equals("rest", true) || v.isEmpty()) ed.changeNote { tt, i -> mlabeler.core.edit.NoteEdits.setPitch(tt, i, null) }
                            else mlabeler.core.format.NoteNames.parse(v)?.let { p -> ed.changeNote { tt, i -> mlabeler.core.edit.NoteEdits.setPitch(tt, i, p) } }
                        })
                        Spacer(Modifier.width(6.dp))
                        IconBtn(Icons.down, "-1", size = 30.dp) { ed.nudgePitch(-1.0) }
                        IconBtn(Icons.up, "+1", size = 30.dp) { ed.nudgePitch(1.0) }
                    }
                    androidx.compose.foundation.layout.FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Chip(S.slur(), n.slur) { ed.changeNote { tt, i -> mlabeler.core.edit.NoteEdits.setSlur(tt, i, !n.slur) } }
                    }
                    KeyValue(S.start(), formatTime(n.start))
                    KeyValue(S.end(), formatTime(n.end))
                    KeyValue(S.length(), formatMs(n.end - n.start))
                    androidx.compose.foundation.layout.FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Btn(S.pitchFromAudioOne()) { ed.notePitchFromAudio(all = false) }
                        Btn(S.pitchFromAudioAll()) { ed.notePitchFromAudio(all = true) }
                    }
                }
            }
            else -> Text(S.nothingSelected(), color = c.muted, fontSize = 13.sp)
        }

            }
            "queue" -> if (doc != null) InspectorSection(ed, id, queueTitle()) {
            var queue by remember(ed.item?.id) { mutableStateOf(ed.phonemeQueue.joinToString(" ")) }
            // the field follows the queue as boundaries use it up
            LaunchedEffect(ed.phonemeQueue) {
                if (queue.split(Regex("[\\s,]+")).filter { it.isNotEmpty() } != ed.phonemeQueue) queue = ed.phonemeQueue.joinToString(" ")
            }
            Field(queue, { queue = it; ed.setQueueText(it) }, Modifier.fillMaxWidth(), placeholder = queueHint())
            val next = ed.phonemeQueue.firstOrNull()
            Text(if (next != null) queueNext.format(next, ed.phonemeQueue.size) else queueHelp(), color = c.muted, fontSize = 12.sp,
                modifier = Modifier.padding(top = 4.dp))
            if (next != null) androidx.compose.foundation.layout.FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Btn(queueFill(), modifier = Modifier.weight(1f)) { ed.fillWithQueue() }
                Btn(S.clear()) { ed.phonemeQueue = emptyList() }
            }
            }
            "notes" -> if (doc != null) InspectorSection(ed, id, S.notes()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Btn(Commands.groupPhonemes.title(), modifier = Modifier.fillMaxWidth()) { ed.groupPhonemes() }
                Btn(Commands.notesFromGroups.title(), modifier = Modifier.fillMaxWidth()) { ed.notesFromGroups() }
            }
        
            }
            "tiers" -> if (doc != null) InspectorSection(ed, id, S.tiers(), trailing = {
                IconBtn(Icons.plus, S.addTier(), size = 26.dp) {
                    ed.updateDoc { Edits.addTier(it, S.newTierName.format(it.tiers.size + 1), ed.duration) }
                    // Ctrl+Z goes to the editor again, not to the button
                    ed.backToEditor()
                }
            }) {
            for ((k, tier) in doc.tiers.withIndex()) {
                // a row's own state (being renamed) stays with its tier when one above is removed or moved
                key(k, tier.name) { TierRow(ed, k, tier.name, k == ed.activeTier, k, doc.tiers.size) }
            }
            }
            "compare" -> if (doc != null) InspectorSection(ed, id, compareTitle(), trailing = { CompareAddButton(ed) }) { CompareSection(ed) }
            "problems" -> if (doc != null) InspectorSection(ed, id, S.problems(), trailing = {
                // the checks' own settings one tap away, also when nothing was found
                IconBtn(Icons.settings, checkSettingsT(), size = 26.dp) { openCheckSettings(ed.app) }
            }) {
            if (ed.problems.isEmpty()) {
                Text(S.noProblems(), color = c.muted, fontSize = 13.sp)
            } else {
                // a problem's menu (right click or long press): skip it, or turn off its kind
                var menuFor by remember { mutableStateOf<Problem?>(null) }
                // the problems of the selected phoneme are lit, and the list scrolls to the first of them
                val shown = ed.problems.take(200)
                val lit = problemsAt(shown, ed.selectedInterval())
                for (p in shown) {
                    val t = doc.tiers.getOrNull(p.ref.tier) as? IntervalTier ?: continue
                    if (p.ref.index >= t.size) continue
                    val isLit = p in lit
                    // keyed: a row keeps its pointer handler (and the problem it opens a menu for) while the list changes
                    androidx.compose.runtime.key(p) { val reveal = remember { BringIntoViewRequester() }; Box(Modifier.bringIntoViewRequester(reveal)) {
                    if (isLit && p == lit.first()) LaunchedEffect(ed.selectedInterval()) { reveal.bringIntoView() }
                    MenuPopup(menuFor == p, onDismiss = { menuFor = null }, focusable = true) {
                        ProblemMenu(ed, p) { menuFor = null }
                    }
                    Row(
                        Modifier.fillMaxWidth()
                            .background(if (menuFor == p) c.panelAlt else if (isLit) c.accent.copy(alpha = 0.20f) else c.panel)
                            .then(if (isLit) Modifier.drawBehind { drawRect(c.accent, size = androidx.compose.ui.geometry.Size(3.dp.toPx(), size.height)) } else Modifier)
                            .withContextMenu(onMenu = { menuFor = p }) { ed.selectInterval(p.ref) }.padding(start = 6.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.warn, null, Modifier.size(14.dp), tint = if (p.severity == mlabeler.core.check.Severity.Error) c.danger else c.warn)
                        Spacer(Modifier.width(8.dp))
                        Text(problemTitle(p), fontSize = 13.sp, color = c.text, modifier = Modifier.weight(1f))
                        Text(
                            "${t.texts[p.ref.index].ifEmpty { "∅" }} · ${formatTime(t.startOf(p.ref.index))}",
                            fontSize = 12.sp, color = c.muted, maxLines = 1,
                        )
                    }
                    } }
                }
            }
            if (ed.skippedProblems > 0) Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(problemsSkippedT.format(ed.skippedProblems), color = c.muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Btn(problemsShowT()) { ed.resetSkippedProblems(all = false) }
            }
            }
        }
        Spacer(Modifier.height(20.dp))
    }
}

/**
 * Counts how often each panel's body is composed. Off unless [enabled] (tests and the performance indicator of
 * UX spec A11 turn it on), so it costs one boolean read per composition otherwise.
 */
object Recompositions {
    var enabled = false
    private val counts = mutableMapOf<String, Int>()
    fun hit(name: String) { if (enabled) counts[name] = (counts[name] ?: 0) + 1 }
    fun count(name: String): Int = counts[name] ?: 0
    fun reset() = counts.clear()
}

/** Sections of the details panel, in their default order. */val INSPECTOR_SECTIONS = listOf("file", "selection", "queue", "notes", "tiers", "compare", "problems")

/** The user's order with sections it lacks (new ones) added at their default place. */
fun inspectorOrder(saved: List<String>): List<String> {
    val out = saved.filter { it in INSPECTOR_SECTIONS }.distinct().toMutableList()
    for ((k, id) in INSPECTOR_SECTIONS.withIndex()) if (id !in out) out.add(k.coerceAtMost(out.size), id)
    return out
}

/**
 * A section of the details panel: its title folds it; while panels are being arranged (View → Panels) arrows
 * move it up and down. Both are remembered.
 */
@Composable
private fun InspectorSection(
    ed: EditorState, id: String, title: String,
    trailing: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {},
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    val c = T.c
    val app = ed.app
    val l = app.settings.layout
    val folded = id in l.inspectorFolded
    Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).clip(RoundedCornerShape(c.radius))
                .clickable { app.update { st -> st.copy(layout = st.layout.copy(inspectorFolded = if (folded) st.layout.inspectorFolded - id else st.layout.inspectorFolded + id)) } }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(if (folded) "▸" else "▾", color = c.muted, fontSize = 11.sp, modifier = Modifier.width(14.dp))
            Text(if (c.square) title.uppercase() else title, color = c.muted, fontSize = 11.sp, letterSpacing = if (c.square) 1.sp else 0.3.sp)
        }
        if (app.arrangePanels) {
            fun move(step: Int) = app.update { st ->
                val o = inspectorOrder(st.layout.inspectorOrder).toMutableList()
                val i = o.indexOf(id)
                val j = (i + step).coerceIn(0, o.size - 1)
                o.removeAt(i); o.add(j, id)
                st.copy(layout = st.layout.copy(inspectorOrder = o))
            }
            IconBtn(Icons.up, sectionUp(), size = 24.dp) { move(-1) }
            IconBtn(Icons.down, sectionDown(), size = 24.dp) { move(1) }
        }
        if (!folded) trailing()
    }
    if (!folded) Column { content() }
}

private val sectionUp = mlabeler.app.i18n.L("Move up", "Выше")
private val sectionDown = mlabeler.app.i18n.L("Move down", "Ниже")

private fun formatMsField(seconds: Double): String {
    val v = kotlin.math.round(seconds * 1000 * 10) / 10.0
    return if (v == kotlin.math.floor(v)) v.toLong().toString() else v.toString()
}

/**
 * The selected boundary's time, following it while it is dragged. The only thing in the panel that reads the
 * labels being dragged: it is its own scope, so a move recomposes this line and not the panel (UX spec A3).
 */
@Composable
private fun LiveBoundTime(ed: EditorState, ref: mlabeler.core.edit.BoundRef, settled: Double) {
    Recompositions.hit("Inspector.boundTime")
    val live = (ed.doc?.tiers?.getOrNull(ref.tier) as? IntervalTier)?.bounds?.getOrNull(ref.bound) ?: settled
    KeyValue(S.time(), formatTime(live))
}

private val checkSettingsT = L("Check settings", "Настройки проверок")

/** The Settings page with the checks; it is found by this name (the name of the page in the settings dialog, any case). */
internal const val CHECKS_SETTINGS_PAGE = "Checks"

/** Opens Settings on the page of the checks, from the header of the problems section. */
internal fun openCheckSettings(app: mlabeler.app.state.AppState) {
    app.settingsPage = CHECKS_SETTINGS_PAGE
    app.showSettings = true
}

/** The problems that belong to the selected phoneme [ref] (none when no phoneme is selected), in the list's order. */
internal fun problemsAt(problems: List<Problem>, ref: IntervalRef?): List<Problem> =
    if (ref == null) emptyList() else problems.filter { it.ref == ref }

private val problemsSkippedT = L("Skipped here: {0}", "Пропущено здесь: {0}")
private val problemsShowT = L("Show again", "Показать снова")
private val skipProblemT = L("Skip this check", "Пропустить эту проверку")
private val disableKindT = L("Turn off all such checks ({0})", "Отключить все такие проверки ({0})")
private val probEdge = L("No pause at the start or end", "Нет паузы в начале или в конце")
private val probScripts = L("Own checks (scripts)", "Свои проверки (скрипты)")

/** The menu of a found problem: skip just it (in this file, kept), or turn off its whole kind (Settings → Checks). */
@Composable
fun ProblemMenu(ed: EditorState, p: Problem, close: () -> Unit) {
    MenuItems(listOf(
        MItem(skipProblemT()) { ed.skipProblem(p) },
        MItem(disableKindT.format(problemKindTitle(p.kind))) { ed.disableProblemKind(p.kind) },
    ), close)
}

/** Name of a kind of problem, without the details of one. */
@Composable
fun problemKindTitle(kind: Problem.Kind): String = when (kind) {
    Problem.Kind.Short -> S.probShort()
    Problem.Kind.Empty -> S.probEmpty()
    Problem.Kind.UnknownPhoneme -> S.probUnknown()
    Problem.Kind.LowConfidence -> S.probConfidence()
    Problem.Kind.NoPauseAtEdge -> probEdge()
    Problem.Kind.Long -> probLong()
    Problem.Kind.LongPause -> probLongPause()
    Problem.Kind.LongPhrase -> probLongPhrase()
    Problem.Kind.Script -> probScripts()
    Problem.Kind.ZeroLength -> probZero()
    Problem.Kind.BelowFrame -> probFrame()
    Problem.Kind.SpaceInPhoneme -> probSpace()
    Problem.Kind.TwoPauses -> probTwoPauses()
    Problem.Kind.NotesLength -> probNotes()
}

private val probEdgeStart = mlabeler.app.i18n.L("No pause at the start", "Нет паузы в начале")
private val probEdgeEnd = mlabeler.app.i18n.L("No pause at the end", "Нет паузы в конце")

@Composable
private fun problemTitle(p: Problem) = when (p.kind) {
    Problem.Kind.Short -> S.probShort() + " (${p.detail})"
    Problem.Kind.Empty -> S.probEmpty()
    Problem.Kind.UnknownPhoneme -> S.probUnknown()
    Problem.Kind.LowConfidence -> S.probConfidence() + " (${p.detail})"
    Problem.Kind.NoPauseAtEdge -> (if (p.ref.index == 0) probEdgeStart() else probEdgeEnd()) + if (p.detail.isNotEmpty()) " (${p.detail})" else ""
    Problem.Kind.Long -> probLong() + " (${p.detail})"
    Problem.Kind.LongPause -> probLongPause() + " (${p.detail})"
    Problem.Kind.LongPhrase -> probLongPhrase() + " (${p.detail})"
    Problem.Kind.Script -> p.detail
    Problem.Kind.ZeroLength -> probZero()
    Problem.Kind.BelowFrame -> probFrame() + " (${p.detail})"
    Problem.Kind.SpaceInPhoneme -> probSpace() + " «${p.detail}»"
    Problem.Kind.TwoPauses -> probTwoPauses() + " (${p.detail})"
    Problem.Kind.NotesLength -> probNotes() + " (${p.detail})"
}

private val probZero = L("Zero length", "Нулевая длина")
private val probFrame = L("Shorter than one DiffSinger frame", "Короче одного кадра DiffSinger")
private val probSpace = L("Space inside the phoneme", "Пробел внутри фонемы")
private val probNotes = L("Notes don't last as long as the phonemes of this sentence", "Ноты не совпадают по длине с фонемами этого предложения")
private val probTwoPauses = L("Two same pauses in a row", "Две одинаковые паузы подряд")

/**
 * After a button of the Tiers or Compare panel, keys go to the editor again: Ctrl+Z undoes what the button did
 * instead of going to the button (or to a text field that had the focus).
 */
private fun EditorState.backToEditor() {
    runCatching { requestFocus() }
}

@Composable
private fun TierRow(ed: EditorState, k: Int, name: String, active: Boolean, index: Int, count: Int) {
    val c = T.c
    var editing by remember { mutableStateOf(false) }
    var value by remember(name) { mutableStateOf(name) }
    Row(
        Modifier.fillMaxWidth().clip(mlabeler.app.theme.RoundedCornerShape(c.radius))
            .background(if (active) c.panelAlt else c.panel)
            .clickable { ed.activeTier = k }.padding(start = 6.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(width = 3.dp, height = 18.dp).background(c.tierColors[k % c.tierColors.size]))
        Spacer(Modifier.width(8.dp))
        val shown = !ed.isTierHidden(k)
        if (editing) {
            Field(value, { value = it }, Modifier.weight(1f), onDone = {
                editing = false
                if (value.isNotBlank()) { ed.updateDoc { Edits.renameTier(it, k, value.trim()) }; ed.renameHiddenTier(name, value.trim()) }
            })
        } else {
            Text(name, color = if (shown) c.text else c.muted, fontSize = 13.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val small = if (Platform.isMobile) 36.dp else 24.dp
        IconBtn(Icons.edit, S.renameTier(), size = small) { editing = !editing }
        IconBtn(Icons.up, S.moveUp(), enabled = index > 0, size = small) { ed.updateDoc { Edits.moveTier(it, k, k - 1) }; ed.activeTier = k - 1; ed.backToEditor() }
        IconBtn(Icons.down, S.moveDown(), enabled = index < count - 1, size = small) { ed.updateDoc { Edits.moveTier(it, k, k + 1) }; ed.activeTier = k + 1; ed.backToEditor() }
        IconBtn(Icons.trash, S.deleteTier(), enabled = count > 1, size = small) { ed.removeTier(k); ed.backToEditor() }
        val hidden = ed.isTierHidden(k)
        IconBtn(if (hidden) Icons.eyeOff else Icons.eye, if (hidden) showTierT() else hideTierT(), enabled = hidden || ed.hiddenTierIndices.size < count - 1, size = small) {
            ed.setTierHidden(k, !hidden); ed.backToEditor()
        }
        IconBtn(Icons.right, toCompareT(), enabled = count > 1 && ed.settledDoc?.tiers?.getOrNull(k) is IntervalTier, size = small) {
            ed.tierToReference(k); ed.backToEditor()
        }
    }
}

private val showTierT = mlabeler.app.i18n.L("Show this tier", "Показать слой")
private val hideTierT = mlabeler.app.i18n.L("Hide this tier (it stays in the labels; Up/Down between tiers pass it by)",
    "Скрыть слой (в разметке он остаётся; переход между слоями его пропускает)")
private val toCompareT = mlabeler.app.i18n.L("Move to Compare: out of the labels, shown read-only under them (Ctrl+Z puts it back)",
    "Перенести в сравнение: слой уйдёт из разметки и будет показан под ней только для чтения (Ctrl+Z вернёт)")

@Suppress("unused")
private fun refText(ed: EditorState, r: IntervalRef) = (ed.settledDoc?.tiers?.getOrNull(r.tier) as? IntervalTier)?.texts?.getOrNull(r.index)

@Composable
fun EmptyNote(text: String) {
    val c = T.c
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(text, color = c.muted, fontSize = 14.sp)
    }
}

private val compareTitle = mlabeler.app.i18n.L("Compare", "Сравнение")
private val compareHint = mlabeler.app.i18n.L(
    "Show other labels under these, with the differences marked: of the same files from another folder (another model, another person), a labels file for this file, a tier moved here with → in Tiers.",
    "Показать под этой разметкой другую и отметить различия: тех же файлов из другой папки (другая модель, другой человек), файл разметки для этого файла, слой, перенесённый сюда кнопкой → в «Слоях».")
private val addFolder = mlabeler.app.i18n.L("Add folder…", "Добавить папку…")
private val addCompareT = mlabeler.app.i18n.L("Add to the comparison", "Добавить в сравнение")
private val folderItemT = mlabeler.app.i18n.L("Folder… (the same names, for every file)", "Папка… (те же имена, для всех файлов)")
private val fileItemT = mlabeler.app.i18n.L("Labels file… (for this file only)", "Файл разметки… (только для этого файла)")
private val pickLabelsT = mlabeler.app.i18n.L("Labels file to compare with", "Файл разметки для сравнения")
private val replaceT = mlabeler.app.i18n.L("Replace", "Заменить")
private val replaceHint = mlabeler.app.i18n.L("Put these labels in place of the tier of the same name (or the phoneme tier); the comparison stays",
    "Поставить эту разметку вместо слоя с тем же именем (или фонемного); сравнение останется")
private val makeTierT = mlabeler.app.i18n.L("Make a tier", "Сделать слоем")
private val makeTierHint = mlabeler.app.i18n.L("Move into the labels as a new tier: it leaves the comparison (a folder only for this file). Ctrl+Z undoes it",
    "Перенести в разметку новым слоем: из сравнения оно уйдёт (папка — только для этого файла). Ctrl+Z отменит")
private val kindFolderT = mlabeler.app.i18n.L("folder", "папка")
private val kindFileT = mlabeler.app.i18n.L("file", "файл")
private val kindTierT = mlabeler.app.i18n.L("tier", "слой")
private val kindModelT = mlabeler.app.i18n.L("model", "модель")
private val unreadableT = mlabeler.app.i18n.L("can't be read (moved or removed?)", "не читается (перенесён или удалён?)")
private val prevDiff = mlabeler.app.i18n.L("Previous place where they differ", "Предыдущее место, где они расходятся")
private val nextDiff = mlabeler.app.i18n.L("Next place where they differ (a boundary 30 ms or more away, or an incorrect label)",
    "Следующее место, где они расходятся (граница дальше 30 мс или некорректная метка)")
private val diffCount = mlabeler.app.i18n.L("{0} places differ", "мест с расхождениями: {0}")
private val noDiff = mlabeler.app.i18n.L("no differences", "расхождений нет")
private val wholeFolder = mlabeler.app.i18n.L("Whole folder", "Вся папка")
private val wholeFolderHint = mlabeler.app.i18n.L("The same numbers over every file that has labels in this folder, and the files that differ most",
    "Те же числа по всем файлам, у которых есть разметка в этой папке, и файлы с самыми большими расхождениями")
private val folderLine = mlabeler.app.i18n.L("{0} files: {1}", "файлов: {0}; {1}")
private val worstFiles = mlabeler.app.i18n.L("Differ most:", "Сильнее всего расходятся:")
private val counting = mlabeler.app.i18n.L("Counting…", "Подсчёт…")
private val showRef = mlabeler.app.i18n.L("Show under the labels", "Показать под разметкой")
private val hideRef = mlabeler.app.i18n.L("Hide (stays in this list)", "Скрыть (останется в этом списке)")
private val noMatch = mlabeler.app.i18n.L("no labels for this file", "для этого файла разметки нет")
private val statsLine = mlabeler.app.i18n.L("{0} ms average, {1} ms median, {2}% under 20 ms, {3} incorrect",
    "в среднем {0} мс, медиана {1} мс, {2}% ближе 20 мс, некорректно: {3}")

/** The "+" of the Compare panel: a menu of what to add (a folder for every file, a labels file for this one). */
@Composable
private fun CompareAddButton(ed: EditorState) {
    var open by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val folderTitle = addFolder()
    val fileTitle = pickLabelsT()
    Box {
        IconBtn(Icons.plus, addCompareT(), size = 26.dp) { open = !open }
        MenuPopup(open, onDismiss = { open = false }, focusable = true) {
            val start = ed.item?.audioPath?.let { Paths.parent(it) }
            val folderItem = MItem(folderItemT()) { ed.app.pickFolder(folderTitle) { ed.addCompareFolder(it); ed.backToEditor() } }
            // without a system file dialog (phones): the labels files next to the recording
            val fileItem = if (Platform.hasNativeFolderPicker) MItem(fileItemT()) {
                scope.launch {
                    val f = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                        Platform.pickFileNative(fileTitle, compareFileExts, start)
                    }
                    if (f != null) ed.addCompareFile(f)
                    ed.backToEditor()
                }
            } else {
                val own = ed.item?.labelPath
                val files = remember(start, own) {
                    if (start == null) emptyList()
                    else runCatching { mlabeler.core.io.PlatformFs.list(start) }.getOrDefault(emptyList())
                        .filter { p -> p != own && compareFileExts.any { x -> x.equals(Paths.ext(p), ignoreCase = true) } }.sorted()
                }
                MSub(fileItemT(), if (files.isEmpty()) listOf(MItem(noLabelsFilesT(), enabled = false) {})
                    else files.map { p -> MItem(Paths.name(p)) { ed.addCompareFile(p); ed.backToEditor() } })
            }
            MenuItems(listOf(folderItem, fileItem)) { open = false }
        }
    }
}

private val compareFileExts = listOf("TextGrid", "lab", "txt", "ds", "seg", "inf", "csv")
private val noLabelsFilesT = L("No labels files next to the recording", "Рядом с записью нет файлов разметки")

@Composable
private fun CompareSection(ed: EditorState) {
    val c = T.c
    val doc = ed.settledDoc ?: return
    // folders (each may have labels for this file), labels files of this file, tiers moved here, results of models
    val entries = ed.compareEntries
    if (entries.isEmpty()) {
        Text(compareHint(), color = c.muted, fontSize = 12.sp)
        return
    }
    for (e in entries) key(e.key) {
        val r = e.ref
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val kind = when (e.kind) {
                    EditorState.RefKind.Folder -> kindFolderT()
                    EditorState.RefKind.File -> kindFileT()
                    EditorState.RefKind.Snapshot -> kindTierT()
                    EditorState.RefKind.Model -> kindModelT()
                }
                val name = e.title + (r?.range?.let { (a, b) -> "  ${formatTime(a)}–${formatTime(b)}" } ?: "")
                val hidden = r != null && ed.isHidden(r)
                Text(name, color = if (hidden) c.muted else c.text, fontSize = 13.sp, modifier = Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(" · $kind", color = c.muted, fontSize = 11.sp, maxLines = 1, modifier = Modifier.weight(1f))
                if (r != null) IconBtn(if (hidden) Icons.eyeOff else Icons.eye, if (hidden) showRef() else hideRef(), size = 24.dp) { ed.setHidden(r, !hidden); ed.backToEditor() }
                IconBtn(Icons.close, S.removeFromList(), size = 24.dp) {
                    ed.removeComparison(e.key)
                    ed.backToEditor()
                }
            }
            if (r == null) {
                Text(if (e.kind == EditorState.RefKind.Folder) noMatch() else unreadableT(), color = c.muted, fontSize = 12.sp)
            } else {
                // worked out once per committed change of the labels, not on every redraw of the panel
                val stats = remember(doc, r) {
                    r.doc.tiers.filterIsInstance<IntervalTier>().mapNotNull { t ->
                        mlabeler.core.check.Compare.counterpart(doc, t)?.let { main -> t.name to mlabeler.core.check.Compare.stats(main, t) }
                    }
                }
                for ((tierName, st) in stats) {
                    Text(
                        tierName + ": " + statsLine.format(
                            kotlin.math.round(st.meanMs * 10) / 10, kotlin.math.round(st.medianMs * 10) / 10,
                            kotlin.math.round(st.within20 * 100).toInt(), st.textMismatches,
                        ),
                        color = c.muted, fontSize = 12.sp,
                    )
                }
                // walking through the places where they differ
                var places by remember(r) { mutableStateOf<Int?>(null) }
                Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconBtn(Icons.nudgeLeft, prevDiff(), size = 26.dp) { places = ed.goToDifference(r, forward = false) }
                    IconBtn(Icons.nudgeRight, nextDiff(), size = 26.dp) { places = ed.goToDifference(r, forward = true) }
                    places?.let { Text(if (it == 0) noDiff() else diffCount.format(it), color = c.muted, fontSize = 12.sp) }
                    Spacer(Modifier.weight(1f))
                }
                var folderShown by remember(e.key) { mutableStateOf(false) }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Tip(makeTierHint()) { Btn(makeTierT()) { ed.referenceToTier(r); ed.backToEditor() } }
                    Tip(replaceHint()) { Btn(replaceT()) { ed.takeReference(r); ed.backToEditor() } }
                    if (e.kind == EditorState.RefKind.Folder) Tip(wholeFolderHint()) { Btn(wholeFolder()) { folderShown = !folderShown } }
                }
                if (folderShown) FolderCompare(ed, e.source)
            }
        }
    }
}

/** "Whole folder": the comparison with [dir] over all files, and the files that differ most. */
@Composable
private fun FolderCompare(ed: EditorState, dir: String) {
    val c = T.c
    var result by remember(dir) { mutableStateOf<Pair<mlabeler.core.check.CompareStats, List<Pair<mlabeler.core.io.Item, Double>>>?>(null) }
    var files by remember(dir) { mutableStateOf(0) }
    androidx.compose.runtime.LaunchedEffect(dir, ed.docVersion) {
        result = null
        result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val pairs = mutableListOf<Pair<IntervalTier, IntervalTier>>()
            val perFile = mutableListOf<Pair<mlabeler.core.io.Item, Double>>()
            for (item in ed.items) {
                val own = ed.currentLabels(item) ?: continue
                val ref = runCatching { ed.workspace.readLabelsIn(dir, item.name, own.end) }.getOrNull() ?: continue
                val these = ref.tiers.filterIsInstance<IntervalTier>().mapNotNull { t -> mlabeler.core.check.Compare.counterpart(own, t)?.let { it to t } }
                if (these.isEmpty()) continue
                pairs += these
                perFile += item to mlabeler.core.check.Compare.pooled(these).meanMs
            }
            files = perFile.size
            mlabeler.core.check.Compare.pooled(pairs) to perFile.sortedByDescending { it.second }.take(8)
        }
    }
    val r = result
    androidx.compose.foundation.layout.Column(Modifier.padding(top = 6.dp)) {
        if (r == null) { Text(counting(), color = c.muted, fontSize = 12.sp); return@Column }
        val st = r.first
        Text(
            folderLine.format(files, statsLine.format(
                kotlin.math.round(st.meanMs * 10) / 10, kotlin.math.round(st.medianMs * 10) / 10,
                kotlin.math.round(st.within20 * 100).toInt(), st.textMismatches,
            )),
            color = c.text, fontSize = 12.sp,
        )
        if (r.second.isNotEmpty()) Text(worstFiles(), color = c.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
        for ((item, ms) in r.second) {
            Row(
                Modifier.fillMaxWidth().clickable { ed.items.indexOfFirst { it.id == item.id }.takeIf { it >= 0 }?.let { ed.open(it) } }.padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(item.name, color = c.text, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text("${kotlin.math.round(ms * 10) / 10} ms", color = if (ms >= 30) c.danger else if (ms >= 10) c.warn else c.ok, fontSize = 12.sp)
            }
        }
    }
}
