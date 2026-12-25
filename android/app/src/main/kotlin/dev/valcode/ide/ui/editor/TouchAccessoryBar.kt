package dev.valcode.ide.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.valcode.ide.bridge.CoreEditorAction
import dev.valcode.ide.bridge.CoreMoveDir
import dev.valcode.ide.l10n.t
import dev.valcode.ide.theme.JetBrainsMonoFamily
import dev.valcode.ide.theme.ValCodeTheme

/**
 * Barra accesoria compacta visible únicamente cuando `effectiveInputMode == InputMode.TOUCH`.
 * Ocupa 0px cuando el usuario trabaja con teclado físico y ratón (`InputMode.DESKTOP`).
 */
@Composable
fun TouchAccessoryBar(
    onInsertText: (String) -> Unit,
    onMoveCursor: (CoreMoveDir) -> Unit,
    onKeyCommand: (KeyCommand) -> Unit,
    onToggleKeyboard: () -> Unit,
    onEscape: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    val keys = listOf(
        "Tab" to { onKeyCommand(KeyCommand.INDENT) },
        "←" to { onMoveCursor(CoreMoveDir.LEFT) },
        "↓" to { onMoveCursor(CoreMoveDir.DOWN) },
        "↑" to { onMoveCursor(CoreMoveDir.UP) },
        "→" to { onMoveCursor(CoreMoveDir.RIGHT) },
        t("Deshacer") to { onKeyCommand(KeyCommand.UNDO) },
        t("Rehacer") to { onKeyCommand(KeyCommand.REDO) },
        "{" to { onInsertText("{") },
        "}" to { onInsertText("}") },
        "(" to { onInsertText("(") },
        ")" to { onInsertText(")") },
        "[" to { onInsertText("[") },
        "]" to { onInsertText("]") },
        ";" to { onInsertText(";") },
        ":" to { onInsertText(":") },
        "=" to { onInsertText("=") },
        "\"" to { onInsertText("\"") },
        "'" to { onInsertText("'") },
        "<" to { onInsertText("<") },
        ">" to { onInsertText(">") },
        "/" to { onInsertText("/") },
        "\\" to { onInsertText("\\") },
        "|" to { onInsertText("|") },
        "&" to { onInsertText("&") },
        "Esc" to onEscape,
        t("Teclado") to onToggleKeyboard,
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(46.dp)
            .background(colors.tabsBg)
            .border(0.5.dp, colors.widgetBorder)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        keys.forEach { (label, action) ->
            Box(
                modifier = Modifier
                    .height(38.dp)
                    .widthIn(min = 40.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(colors.inputBg)
                    .border(1.dp, colors.widgetBorder, RoundedCornerShape(4.dp))
                    .clickable(role = Role.Button, onClick = action)
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    color = colors.editorFg,
                    fontSize = 12.sp,
                    fontWeight = if (label.length > 2) FontWeight.SemiBold else FontWeight.Medium,
                    fontFamily = JetBrainsMonoFamily,
                )
            }
        }
    }
}

fun buildMoveCursorAction(dir: CoreMoveDir): CoreEditorAction.MoveCursor =
    CoreEditorAction.MoveCursor(dir = dir, extend = false, byWord = false, pageLines = 20)
