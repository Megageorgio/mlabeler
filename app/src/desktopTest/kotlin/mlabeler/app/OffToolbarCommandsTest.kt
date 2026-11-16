package mlabeler.app

import mlabeler.app.ui.Commands
import kotlin.test.*

/**
 * What left the default toolbar in UX C5 stays reachable: every one of those buttons is a command, so it is in the
 * command list (Ctrl+K) and keeps its key; the menus (MenuBar.kt menus()) list the same commands.
 */
class OffToolbarCommandsTest {
    @Test fun everyButtonOffTheDefaultToolbarIsACommand() {
        val off = listOf(
            Commands.save, Commands.loop, Commands.speed, Commands.merge, Commands.rename, Commands.soundMode,
            Commands.quickLabel, Commands.done, Commands.star, Commands.overlay, Commands.pitchLane,
            Commands.zoomIn, Commands.zoomOut, Commands.zoomFit, Commands.plugins, Commands.palette,
            Commands.otoDuplicate, Commands.autoOto,
        ) + listOfNotNull(Commands.autolabel.takeIf { AppInfo.TOOLKIT_ENABLED })
        for (c in off) assertTrue(c in Commands.all, "${c.id} is not in the command list")
        // the nine that stay
        for (c in listOf(Commands.prevFile, Commands.nextFile, Commands.undo, Commands.redo, Commands.togglePlay, Commands.split,
            Commands.delete, Commands.ripple, Commands.linked)) assertTrue(c in Commands.all)
    }
}
