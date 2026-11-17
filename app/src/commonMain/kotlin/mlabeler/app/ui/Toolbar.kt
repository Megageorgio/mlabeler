package mlabeler.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import mlabeler.app.theme.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import mlabeler.app.Platform
import mlabeler.app.i18n.L
import mlabeler.app.i18n.S
import mlabeler.app.state.AppState
import mlabeler.app.state.EditorState
import mlabeler.app.state.Mode
import mlabeler.app.state.ToolbarGroups
import mlabeler.app.state.panelsOn
import mlabeler.app.state.sideVisible
import mlabeler.app.theme.T

/** Short names under toolbar buttons. */
object ToolLabels {
    val prev = L("Back", "Назад")
    val next = L("Next", "Далее")
    val save = L("Save", "Сохранить")
    val undo = L("Undo", "Отменить")
    val redo = L("Redo", "Вернуть")
    val play = L("Play", "Играть")
    val stop = L("Stop", "Стоп")
    val loop = L("Loop", "Повтор")
    val speed = L("Speed", "Скорость")
    val split = L("Split", "Разрезать")
    val merge = L("Merge", "Склеить")
    val delete = L("Remove", "Убрать")
    val rename = L("Rename", "Текст")
    val ripple = L("Ripple", "Следом")
    val linked = L("Linked", "Связь")
    val sound = L("Sound", "Звук")
    val overlay = L("Overlay", "Наложить")
    val pitch = L("Pitch", "Высота")
    val zoomIn = L("Closer", "Ближе")
    val zoomOut = L("Farther", "Дальше")
    val fit = L("Whole", "Весь")
    val autolabel = L("Autolabel", "Авторазметка")
    val autoOto = L("Auto-oto", "Авто-ото")
    val quick = L("Quick", "Быстро")
    val done = L("Done", "Готово")
    val star = L("Star", "Отметка")
    val plugins = L("Plugins", "Плагины")
    val commands = L("Commands", "Команды")
    val add = L("Add", "Добавить")
    val duplicate = L("Copy", "Копия")
    val lock = L("Together", "Вместе")
    val record = L("Record", "Запись")
    val cut = L("Scissors", "Ножницы")
    val language = L("Language", "Язык")
    val size = L("Size", "Размер")
    val more = L("More", "Ещё")

    fun group(id: String): L = when (id) {
        ToolbarGroups.FILES -> L("Files", "Файлы")
        ToolbarGroups.SAVE -> L("Save", "Сохранение")
        ToolbarGroups.HISTORY -> L("Undo and redo", "Отмена и возврат")
        ToolbarGroups.PLAY -> L("Playback", "Воспроизведение")
        ToolbarGroups.LOOP -> L("Loop and speed", "Повтор и скорость")
        ToolbarGroups.EDIT -> L("Editing", "Правка")
        ToolbarGroups.EDIT_MORE -> L("Merging and names", "Склейка и названия")
        ToolbarGroups.MODES -> L("Editing modes", "Режимы правки")
        ToolbarGroups.SOUND -> L("Sound editing", "Правка звука")
        ToolbarGroups.VIEW -> L("View", "Вид")
        ToolbarGroups.ZOOM -> L("Zoom", "Масштаб")
        ToolbarGroups.AUTO -> L("Automatic", "Автоматика")
        ToolbarGroups.QUICK -> L("Quick labelling", "Быстрая разметка")
        ToolbarGroups.MARKS -> L("Marks", "Отметки")
        ToolbarGroups.EXTRAS -> L("Plugins and commands", "Плагины и команды")
        else -> L(id, id)
    }
}

/**
 * One thing on the toolbar: a button on the bar, a menu item when the window is too narrow for it. A few of them
 * are not buttons at all (the speed, the language of quick labelling): those draw themselves through [custom].
 */
internal class BarAction(
    val id: String,
    val icon: ImageVector,
    val label: L,
    val title: String,
    val keys: String = "",
    val enabled: Boolean = true,
    /** A setting that is on or off, not a one-off action: drawn as a toggle, listed with a check mark. */
    val toggle: Boolean = false,
    val on: Boolean = false,
    /** Play: the one button of the bar with a filled accent background. */
    val primary: Boolean = false,
    val custom: (@Composable (labels: Boolean, big: Boolean) -> Unit)? = null,
    /** In the overflow menu: a submenu instead of one item (the language of quick labelling). */
    val submenu: (() -> List<MenuEntry>)? = null,
    val onClick: () -> Unit = {},
)

/** The action as an entry of the overflow menu: toggles with their check mark, keys on the right. */
internal fun BarAction.menuEntry(): MenuEntry =
    submenu?.let { MSub(title, it()) } ?: MItem(title.substringBefore(" — "), keys, checked = if (toggle) on else null, enabled = enabled) { onClick() }

internal class BarGroup(val id: String, val actions: List<BarAction>)

/** Where the canvas is in the window, so the playback controls can sit over its middle. Read while laying out. */
internal object CanvasBounds {
    var left by mutableFloatStateOf(0f)
    var right by mutableFloatStateOf(0f)
    val middle: Float? get() = if (right > left) (left + right) / 2f else null
}

/** The actions of every group the user keeps, in the user's order; groups with nothing to show are left out. */
@Composable
internal fun barGroups(app: AppState, ed: EditorState): List<BarGroup> {
    val s = app.settings
    val oto = ed.mode == Mode.Oto
    fun a(
        id: String, icon: ImageVector, label: L, cmd: Command?, title: String = cmd?.title?.invoke() ?: label(),
        enabled: Boolean = cmd?.enabled?.invoke(ed) ?: true, toggle: Boolean = false, on: Boolean = false, primary: Boolean = false,
        onClick: () -> Unit = { ed.finishEditing(); cmd?.run(ed, app) },
    ): BarAction? {
        if (cmd?.available == false) return null
        return BarAction(id, icon, label, title, cmd?.keyLabel ?: "", enabled, toggle, on, primary, onClick = onClick)
    }
    return s.toolbar.groups.mapNotNull { g ->
        val actions: List<BarAction?> = when (g) {
            ToolbarGroups.FILES -> listOf(
                a("prev-file", Icons.prevFile, ToolLabels.prev, Commands.prevFile),
                a("next-file", Icons.nextFile, ToolLabels.next, Commands.nextFile),
            )
            ToolbarGroups.SAVE -> listOf(a("save", Icons.save, ToolLabels.save, Commands.save, enabled = ed.dirty || ed.item?.labelPath == null))
            ToolbarGroups.HISTORY -> listOf(
                a("undo", Icons.undo, ToolLabels.undo, Commands.undo),
                a("redo", Icons.redo, ToolLabels.redo, Commands.redo),
            )
            ToolbarGroups.PLAY -> listOf(
                a("play", if (ed.playing) Icons.stop else Icons.play, if (ed.playing) ToolLabels.stop else ToolLabels.play,
                    Commands.togglePlay, title = if (ed.playing) S.stop() else S.play(), primary = true),
            )
            ToolbarGroups.LOOP -> listOf(
                a("loop", Icons.loop, ToolLabels.loop, Commands.loop, toggle = true, on = s.edit.loop),
                speedAction(ed, s.edit.speed),
            )
            ToolbarGroups.EDIT -> if (oto) listOf(
                a("oto-add", Icons.plus, ToolLabels.add, Commands.otoAdd),
                a("oto-delete", Icons.trash, ToolLabels.delete, Commands.otoDelete, enabled = ed.oto.current() != null),
            ) else listOf(
                a("split", Icons.split, ToolLabels.split, Commands.split),
                a("delete", Icons.trash, ToolLabels.delete, Commands.delete),
            )
            ToolbarGroups.EDIT_MORE -> if (oto) listOf(
                a("oto-duplicate", Icons.merge, ToolLabels.duplicate, Commands.otoDuplicate, enabled = ed.oto.current() != null),
            ) else listOf(
                a("merge", Icons.merge, ToolLabels.merge, Commands.merge),
                a("rename", Icons.edit, ToolLabels.rename, Commands.rename),
            )
            ToolbarGroups.MODES -> if (oto) listOf(
                a("oto-lock", Icons.link, ToolLabels.lock, Commands.otoLock, toggle = true, on = s.edit.otoLockedDrag),
            ) else listOf(
                a("ripple", Icons.ripple, ToolLabels.ripple, Commands.ripple, title = S.ripple() + " — " + S.rippleHint(), toggle = true, on = s.edit.ripple),
                a("linked", Icons.link, ToolLabels.linked, Commands.linked, title = S.linked() + " — " + S.linkedHint(), toggle = true, on = s.edit.linked),
            )
            ToolbarGroups.SOUND -> if (oto) emptyList() else listOf(
                a("sound", Icons.soundEdit, ToolLabels.sound, Commands.soundMode, toggle = true, on = ed.soundMode),
            )
            ToolbarGroups.AUTO -> when {
                oto -> listOf(a("auto-oto", Icons.magic, ToolLabels.autoOto, Commands.autoOto))
                mlabeler.app.AppInfo.TOOLKIT_ENABLED -> listOf(a("autolabel", Icons.magic, ToolLabels.autolabel, Commands.autolabel))
                else -> emptyList()
            }
            ToolbarGroups.QUICK -> if (oto) emptyList() else listOf(
                a("quick", Icons.bolt, ToolLabels.quick, Commands.quickLabel, title = Commands.quickLabel.title() + " — " + quickHint()),
                quickLanguageAction(app),
            )
            ToolbarGroups.MARKS -> {
                val marks = if (oto) ed.oto.current()?.let { ed.oto.marks(it) } else ed.item?.let { ed.marks(it) }
                listOf(
                    a("done", Icons.check, ToolLabels.done, Commands.done, toggle = true, on = marks?.done == true),
                    a("star", if (marks?.star == true) Icons.starOn else Icons.starOff, ToolLabels.star, Commands.star, toggle = true, on = marks?.star == true),
                )
            }
            ToolbarGroups.VIEW -> listOf(
                a("overlay", Icons.layers, ToolLabels.overlay, Commands.overlay, toggle = true, on = s.layout.overlay),
                a("pitch", Icons.tag, ToolLabels.pitch, Commands.pitchLane, toggle = true, on = s.layout.showPitch),
            )
            ToolbarGroups.ZOOM -> listOf(
                a("zoom-out", Icons.zoomOut, ToolLabels.zoomOut, Commands.zoomOut),
                a("zoom-in", Icons.zoomIn, ToolLabels.zoomIn, Commands.zoomIn),
                a("zoom-fit", Icons.fit, ToolLabels.fit, Commands.zoomFit),
            )
            ToolbarGroups.EXTRAS -> listOf(
                a("plugins", Icons.plugin, ToolLabels.plugins, Commands.plugins),
                a("commands", Icons.command, ToolLabels.commands, Commands.palette),
            )
            else -> emptyList()
        }
        actions.filterNotNull().takeIf { it.isNotEmpty() }?.let { BarGroup(g, it) }
    }
}

/** The previous and next file arrows sit on both sides of the file's name. */
private val leftGroups = setOf(ToolbarGroups.FILES)

/** Playback controls sit over the middle of the canvas, with the time readout. */
private val centreGroups = setOf(ToolbarGroups.PLAY, ToolbarGroups.LOOP)

/**
 * Which group gives way first when the window is narrow: the ones at the front of this list go into the overflow
 * menu before the editing tools that are used all the time.
 */
internal val collapseOrder = listOf(
    ToolbarGroups.EXTRAS, ToolbarGroups.ZOOM, ToolbarGroups.VIEW, ToolbarGroups.MARKS, ToolbarGroups.QUICK,
    ToolbarGroups.AUTO, ToolbarGroups.SOUND, ToolbarGroups.SAVE, ToolbarGroups.EDIT_MORE, ToolbarGroups.FILES,
    ToolbarGroups.HISTORY, ToolbarGroups.MODES, ToolbarGroups.EDIT,
)

/** Height of the one toolbar row: the labelled style needs two lines inside a button, icons alone do not. */
internal fun barHeight(big: Boolean, labels: Boolean): Dp = when {
    labels -> labelledHeight(big) + 4.dp
    Platform.isMobile -> 44.dp
    big -> 46.dp
    else -> 40.dp
}

/**
 * The whole top bar: one continuous row on the panel colour, no box around any group. Three zones - the file on
 * the left, playback over the middle of the canvas, the editing tools and the window controls on the right.
 */
@Composable
fun TopToolbar(app: AppState, ed: EditorState, wc: WidthClass, overlayDetails: Boolean, toggleOverlay: () -> Unit) {
    val c = T.c
    val s = app.settings
    val labels = s.toolbar.labels
    val big = s.toolbar.big
    Recompositions.hit("Toolbar")
    val groups = barGroups(app, ed)
    val room = remember { BarRoom() }
    BarLayout(
        barHeight(big, labels), Modifier.background(c.panel), room,
        left = { LeftZone(app, ed, groups.filter { it.id in leftGroups }) },
        centre = { CentreZone(app, ed, groups.filter { it.id in centreGroups }, labels, big) },
        time = { Box(Modifier.barProbe("time")) { TimeReadout(ed) } },
        right = { RightZone(app, ed, wc, rightOrder(groups.filter { it.id !in centreGroups && it.id !in leftGroups }, s.toolbar.order.isEmpty()), labels, big, room, overlayDetails, toggleOverlay) },
    )
}

private val fileTipT = L("{0}\nFolder: {1}\nLabelled: {2}\nFile {3} of {4}", "{0}\nПапка: {1}\nРазметка: {2}\nФайл {3} из {4}")
private val unsavedT = L("Unsaved changes", "Есть несохранённые изменения")
private val doneT = L("Marked done", "Отмечен готовым")

/**
 * The panel on the left, then the file as one element: "‹ name ›" with the previous and next file attached, an
 * unsaved dot and a done tick by the name, its place in the folder muted after it. The folder and what is labelled
 * there are in its tooltip (and in the window title and the details panel); a click opens the folder settings.
 */
@Composable
private fun LeftZone(app: AppState, ed: EditorState, groups: List<BarGroup>) {
    val c = T.c
    val s = app.settings
    val item = ed.item
    val files = groups.firstOrNull { it.id == ToolbarGroups.FILES }?.actions.orEmpty()
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (s.layout.panelsOn("left").isNotEmpty()) {
            BarBtn(BarAction("left-side", Icons.panelLeft, ToolLabels.more, Commands.leftSide.title(), Commands.leftSide.keyLabel,
                toggle = true, on = s.layout.sideVisible("left")) { Commands.leftSide.run(ed, app) }, labels = false, big = false)
            Spacer(Modifier.width(4.dp))
        }
        files.firstOrNull()?.let { Box(Modifier.barProbe(it.id)) { BarIcon(it, big = false) } }
        val name = item?.let { mlabeler.core.io.Paths.name(it.audioPath) } ?: mlabeler.core.io.Paths.name(ed.workspace.root)
        val folder = mlabeler.core.io.Paths.name(ed.workspace.root)
        val n = ed.index + 1
        val total = ed.items.size
        Tip(fileTipT.format(name, folder, kindTitle(ed.mode), if (n > 0) n else "–", total)) {
            Row(
                Modifier.barProbe("file").widthIn(max = 280.dp).clip(RoundedCornerShape(c.radius)).clickable { app.showWorkspace = true }.padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(name, color = c.text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (ed.dirty) Tip(unsavedT()) { Text(" •", color = c.accent, fontSize = 14.sp) }
                if (item != null && ed.marks(item).done) Tip(doneT()) {
                    Icon(Icons.check, doneT(), tint = c.accent, modifier = Modifier.padding(start = 4.dp).size(14.dp))
                }
                if (total > 0) Text("  $n/$total".replace(" 0/", " –/"), color = c.muted, fontSize = 12.sp, maxLines = 1, softWrap = false,
                    style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"))
            }
        }
        files.getOrNull(1)?.let { Box(Modifier.barProbe(it.id)) { BarIcon(it, big = false) } }
    }
}

/**
 * Playback: the primary Play button, the loop and (while playback is slowed) the speed. The time readout after
 * them is laid out by [BarLayout] on its own, so that it can give its room to the editing tools on a narrow bar.
 */
@Composable
private fun CentreZone(app: AppState, ed: EditorState, groups: List<BarGroup>, labels: Boolean, big: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (g in groups) for (act in g.actions) BarBtn(act, labels, big)
    }
}

/** Undo and redo close the editing tools, by the window's controls, unless the user ordered the groups. */
private fun rightOrder(groups: List<BarGroup>, byDefault: Boolean): List<BarGroup> =
    if (!byDefault) groups else groups.sortedBy { if (it.id == ToolbarGroups.HISTORY) 1 else 0 }

/** The editing tools in the user's order, then the window's own controls (settings, menus, the right panel). */
@Composable
private fun RightZone(
    app: AppState,
    ed: EditorState,
    wc: WidthClass,
    groups: List<BarGroup>,
    labels: Boolean,
    big: Boolean,
    room: BarRoom,
    overlayDetails: Boolean,
    toggleOverlay: () -> Unit,
) {
    val c = T.c
    val s = app.settings
    Row(verticalAlignment = Alignment.CenterVertically) {
        GroupsRow(app, ed, groups, labels, big, room, Modifier.weight(1f, fill = false))
        if (s.toolbar.scaleButton ?: Platform.isMobile) {
            BarDivider()
            ScaleTool(app, s.scale, labels, big)
        }
        BarDivider()
        BarBtn(BarAction("settings", Icons.settings, ToolLabels.more, S.settings(), Commands.settings.keyLabel) { app.showSettings = true }, labels = false, big = false)
        if (!s.menuBar || Platform.isMobile) Box(Modifier.barProbe("menu")) { MenuButton(app, ed) }
        if (wc == WidthClass.Medium) {
            BarBtn(BarAction("details", Icons.panelRight, ToolLabels.more, S.toggleInspector(), toggle = true, on = overlayDetails) { toggleOverlay() }, labels = false, big = false)
        } else if (s.layout.panelsOn("right").isNotEmpty()) {
            BarBtn(BarAction("right-side", Icons.panelRight, ToolLabels.more, Commands.rightSide.title(), Commands.rightSide.keyLabel,
                toggle = true, on = s.layout.sideVisible("right")) { Commands.rightSide.run(ed, app) }, labels = false, big = false)
        }
    }
}

/**
 * Groups of buttons, separated by spacing and a hairline instead of a box around each. When they do not fit, the
 * least important ones ([collapseOrder]) give way into one "⋯" menu at the end: the bar never scrolls sideways
 * and never wraps. The groups keep off the room [BarRoom.spare] the time readout can give up; they take it only
 * when without it not even the menu would fit, so that what gave way can always be reached from the bar.
 */
@Composable
private fun GroupsRow(app: AppState, ed: EditorState, groups: List<BarGroup>, labels: Boolean, big: Boolean, room: BarRoom, modifier: Modifier = Modifier) {
    androidx.compose.ui.layout.SubcomposeLayout(modifier) { cs ->
        val loose = Constraints(0, Constraints.Infinity, 0, cs.maxHeight)
        // each group with the line before it, measured on its own
        val parts = groups.mapIndexed { i, g ->
            subcompose(g.id) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // a group split off another (save off the files…) stays next to it without a line between
                    if (i > 0) { if (ToolbarGroups.splitFrom[groups[i - 1].id] == g.id) Spacer(Modifier.width(2.dp)) else BarDivider() }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (labels) 2.dp else 1.dp)) {
                        for (act in g.actions) BarBtn(act, labels, big)
                    }
                }
            }.first().measure(loose)
        }
        // the menu's real width (its line and a button of the bar's style, the same whatever went into it), measured
        // before deciding what gives way: a guess narrower than the button let "⋯ More" spill over the size dropdown
        val moreW = subcompose("more-width") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BarDivider()
                BarBtn(BarAction("more-width", Icons.more, ToolLabels.more, S.more()) {}, labels, big)
            }
        }.first().measure(loose).width
        val hidden = mutableSetOf<String>()
        fun width() = parts.withIndex().filter { groups[it.index].id !in hidden }.sumOf { it.value.width } + (if (hidden.isEmpty()) 0 else moreW)
        val order = collapseOrder.filter { id -> groups.any { it.id == id } } + groups.map { it.id }.filter { it !in collapseOrder }
        fun collapse(limit: Int) { hidden.clear(); for (id in order) { if (width() <= limit) break; hidden.add(id) } }
        collapse((cs.maxWidth - room.spare).coerceAtLeast(0))
        // the menu does not fit in the groups' own room: they take the readout's spare room too, rather than leave
        // the bar with neither the groups nor the menu while the readout is mostly empty
        if (width() > cs.maxWidth - room.spare) collapse(cs.maxWidth)
        // what the right zone needs at least: its own controls (the rest of its room) and the menu; the file's name
        // gives way to that on the next layout (a value that changes only with the bar's style)
        val need = (room.rightMax - cs.maxWidth).coerceAtLeast(0) + (if (groups.isEmpty()) 0 else moreW)
        if (room.need != need) room.need = need
        // not even the menu fits: nothing is drawn rather than drawn over the next control (☰ keeps every command)
        val noRoom = width() > cs.maxWidth
        EditorProbe.collapsed = hidden.size
        if (EditorProbe.recordBar) {
            for (g in groups) if (g.id in hidden) for (a in g.actions) EditorProbe.bar.remove(a.id)
            if (hidden.isEmpty() || noRoom) EditorProbe.bar.remove("more")
        }
        val more = if (hidden.isEmpty() || noRoom) null else subcompose("more") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BarDivider()
                OverflowMenu(groups.filter { it.id in hidden }, labels, big)
            }
        }.first().measure(loose)
        val shown = parts.withIndex().filter { groups[it.index].id !in hidden }.map { it.value }
        val w = (shown.sumOf { it.width } + (more?.width ?: 0)).coerceAtMost(cs.maxWidth)
        val h = cs.maxHeight.takeIf { it != Constraints.Infinity } ?: (shown.maxOfOrNull { it.height } ?: 0)
        layout(w, h) {
            var x = 0
            for (p in shown) { p.place(x, (h - p.height) / 2); x += p.width }
            more?.place(x, (h - more.height) / 2)
        }
    }
}

/** "⋯": the groups that gave way, in their order, built only while open. */
@Composable
private fun OverflowMenu(groups: List<BarGroup>, labels: Boolean, big: Boolean) {
    var open by remember { mutableStateOf(false) }
    if (open) MenuCatcher({ open = false })
    Box {
        BarBtn(BarAction("more", Icons.more, ToolLabels.more, S.more()) { open = true }, labels, big)
        MenuPopup(open) {
            MenuItems(buildList {
                for ((i, g) in groups.withIndex()) {
                    if (i > 0) add(MSep)
                    for (a in g.actions) add(a.menuEntry())
                }
            }) { open = false }
        }
    }
}

/** The hairline between two groups, with the spacing that separates them. */
@Composable
internal fun BarDivider() {
    val c = T.c
    Box(Modifier.padding(horizontal = 6.dp).width(c.borderWidth).height(18.dp).background(c.border.copy(alpha = 0.5f)))
}

/**
 * The three zones. The middle one (playback and the time readout after it) is placed over the middle of the canvas
 * (not of the window), so the playback controls stand above the recording; it moves aside when a zone would
 * overlap it.
 *
 * The readout asks for [TimeReadoutWidth], room for a whole selection, though most of the time it shows one time
 * or "–". When the right zone would otherwise have no room even for the overflow menu, the readout gives it up to
 * the part above [TimeReadoutMin] ([BarRoom.spare]); elsewhere the bar is laid out as before. Its width follows the
 * bar only, never what it shows, so nothing moves when a selection appears or playback starts.
 */
@Composable
private fun BarLayout(
    height: Dp,
    modifier: Modifier,
    room: BarRoom,
    left: @Composable () -> Unit,
    centre: @Composable () -> Unit,
    time: @Composable () -> Unit,
    right: @Composable () -> Unit,
) {
    // the bar's own place in the window: the canvas bounds are in window coordinates
    val barLeft = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    Layout({ Box { left() }; Box { centre() }; Box { time() }; Box { right() } }, modifier.fillMaxWidth().height(height)
        .onGloballyPositioned { barLeft.floatValue = it.positionInRoot().x }) { measurables, cs ->
        val gap = 8.dp.roundToPx()
        val w = cs.maxWidth
        val h = cs.maxHeight
        fun loose(max: Int) = Constraints(0, max.coerceAtLeast(0), 0, h)
        val cen = measurables[1].measure(loose(w - 2 * gap))
        // the space between the playback buttons and the time (it was 4 + 6 + 4 dp inside one row)
        val timeGap = if (cen.width > 0) 14.dp.roundToPx() else 0
        // the file takes up to half the bar, but leaves the right zone its own controls and the overflow menu:
        // a long name is cut short rather than the editing tools leaving the bar with no menu for them
        val l = measurables[0].measure(loose(minOf(w / 2, w - cen.width - timeGap - 2 * gap - TimeReadoutMin.roundToPx() - room.need)))
        val free = w - l.width - cen.width - timeGap - 2 * gap
        // the right zone is measured with the readout's spare room in, the groups keep off it unless they need it
        room.spare = (TimeReadoutWidth - TimeReadoutMin).roundToPx()
        room.rightMax = (free - TimeReadoutMin.roundToPx()).coerceAtLeast(0)
        val r = measurables[3].measure(loose(room.rightMax))
        val tw = (free - r.width).coerceIn(0, TimeReadoutWidth.roundToPx())
        val t = measurables[2].measure(Constraints(tw, tw, 0, h))
        layout(w, h) {
            fun y(ph: Int) = ((h - ph) / 2).coerceAtLeast(0)
            l.place(gap / 2, y(l.height))
            r.place(w - r.width - gap / 2, y(r.height))
            // over the canvas when it fits there, otherwise as close to it as the other zones allow
            val middle = CanvasBounds.middle?.let { (it - barLeft.floatValue).toInt() } ?: (w / 2)
            val zone = cen.width + timeGap + t.width
            val lo = l.width + gap
            val hi = (w - r.width - zone - gap).coerceAtLeast(lo)
            val x = (middle - zone / 2).coerceIn(lo, hi)
            cen.place(x, y(cen.height))
            // the time on the playback buttons' middle line, as in their row
            t.place(x + cen.width + timeGap, if (cen.height > 0) y(cen.height) + kotlin.math.round((cen.height - t.height) / 2f).toInt() else y(t.height))
        }
    }
}

/**
 * How [BarLayout] and [GroupsRow] share the bar, in pixels. [spare]: room the time readout can give up on a
 * narrow bar; [rightMax]: the room given to the right zone. Both written by [BarLayout] just before it measures the
 * right zone, read by [GroupsRow] there. [need]: what the right zone needs at least (its controls and the overflow
 * menu), written by [GroupsRow]; [BarLayout] keeps the file's room under it, so a change lays the bar out again.
 */
internal class BarRoom {
    var spare = 0
    var rightMax = 0
    var need by androidx.compose.runtime.mutableIntStateOf(0)
}

/** One toolbar button: an icon, or an icon with its name under it (the labelled style). */
@Composable
internal fun BarBtn(a: BarAction, labels: Boolean, big: Boolean) {
    Box(Modifier.barProbe(a.id)) {
        val custom = a.custom
        when {
            custom != null -> custom(labels, big)
            a.primary && !labels -> PlayButton(a, big)
            !labels -> IconBarBtn(a, big)
            else -> LabelledBtn(a, big)
        }
    }
}

/** An icon alone. */
@Composable
private fun IconBarBtn(a: BarAction, big: Boolean) {
    BarIcon(a, big)
}

/** An icon with its name under it (the labelled style). */
@Composable
private fun LabelledBtn(a: BarAction, big: Boolean) {
    BarLabelled(a, big)
}

private val scaleHint = L("Interface size", "Размер интерфейса")

/** The interface scale in percent; a tap opens the list of sizes. */
@Composable
fun ScaleTool(app: AppState, scale: Float, labels: Boolean, big: Boolean) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.barProbe("scale")) {
        BarDropdown("${kotlin.math.round(scale * 100).toInt()}%", ToolLabels.size(), scaleHint(), labels, big) { open = true }
        MenuPopup(open, onDismiss = { open = false }, focusable = true) {
            for (p in listOf(50, 60, 70, 80, 90, 100, 115, 130, 150, 175)) {
                androidx.compose.material3.DropdownMenuItem(
                    { CheckedLabel("$p%", kotlin.math.abs(scale * 100 - p) < 1, fontSize = 14.sp) },
                    onClick = { open = false; app.update { it.copy(scale = p / 100f) } },
                )
            }
        }
    }
}

private val quickHint = L("the model that comes with mLabeler, in the language next to the button; no toolkit needed",
    "встроенная модель mLabeler, на языке рядом с кнопкой; тулкит не нужен")
private val quickPhonemesT = L("Place the phonemes already there (only their boundaries are found)", "Расставлять уже записанные фонемы (ищутся только границы)")
private val quickLanguageHint = L("Language of the singing for quick labelling", "Язык пения для быстрой разметки")

/** The language of quick labelling: its code; a tap opens the list of the model's languages. */
private fun quickLanguageAction(app: AppState) = BarAction("quick-language", Icons.tag, ToolLabels.language, quickLanguageHint(), submenu = {
    val lang = mlabeler.app.state.QuickLabel.language(app.settings)
    val use = app.settings.quick.usePhonemes
    listOf<MenuEntry>(MItem(quickPhonemesT(), checked = use) { app.update { it.copy(quick = it.quick.copy(usePhonemes = !use)) } }, MSep) +
        mlabeler.app.state.QuickLabel.languages().map { (code, name) -> MItem("$name  ·  $code", checked = code == lang) { app.update { it.copy(quick = it.quick.copy(language = code)) } } }
}, custom = { labels, big ->
    QuickLanguageTool(app, labels, big)
})

@Composable
private fun QuickLanguageTool(app: AppState, labels: Boolean, big: Boolean) {
    var open by remember { mutableStateOf(false) }
    val lang = mlabeler.app.state.QuickLabel.language(app.settings)
    val name = mlabeler.app.state.QuickLabel.languages().firstOrNull { it.first == lang }?.second ?: lang
    Box {
        BarDropdown(lang.uppercase(), ToolLabels.language(), quickLanguageHint() + "  ·  " + name, labels, big) { open = true }
        MenuPopup(open, onDismiss = { open = false }, focusable = true) {
            val use = app.settings.quick.usePhonemes
            androidx.compose.material3.DropdownMenuItem(
                { CheckedLabel(quickPhonemesT(), use, fontSize = 14.sp, color = T.c.accent) },
                onClick = { app.update { it.copy(quick = it.quick.copy(usePhonemes = !use)) } },
            )
            Divider()
            for ((code, title) in mlabeler.app.state.QuickLabel.languages()) {
                androidx.compose.material3.DropdownMenuItem(
                    { CheckedLabel(title + "  ·  " + code, code == lang, fontSize = 14.sp) },
                    onClick = { open = false; app.update { it.copy(quick = it.quick.copy(language = code)) } },
                )
            }
        }
    }
}

/** The playback speed: shown only while it is slowed, a tap cycles it (the key and the Go menu always work). */
private fun speedAction(ed: EditorState, speed: Float): BarAction? {
    if (speed >= 1f) return null
    return BarAction("speed", Icons.play, ToolLabels.speed, Commands.speed.title(), Commands.speed.keyLabel, onClick = { ed.cycleSpeed() }, custom = { labels, big ->
        SpeedTool(ed, speed, labels, big)
    })
}

@Composable
private fun SpeedTool(ed: EditorState, speed: Float, labels: Boolean, big: Boolean) {
    val text = if (speed >= 1f) "1×" else "$speed×".removePrefix("0")
    BarDropdown(text, ToolLabels.speed(), Commands.speed.title() + "  ·  " + Commands.speed.keyLabel, labels, big, accent = speed < 1f) { ed.cycleSpeed() }
}