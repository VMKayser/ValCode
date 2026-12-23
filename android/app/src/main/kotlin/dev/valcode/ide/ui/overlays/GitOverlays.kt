package dev.valcode.ide.ui.overlays

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.valcode.ide.bridge.CoreGitAction
import dev.valcode.ide.bridge.CoreGitBranch
import dev.valcode.ide.git.SourceControl
import dev.valcode.ide.theme.CodiconGlyph
import dev.valcode.ide.theme.Codicons
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.ui.workbench.GitQuestion
import dev.valcode.ide.ui.workbench.WorkbenchOverlay

/** Crear una rama, las que hay aquí y las que solo están en el servidor. */
internal fun branchItems(overlay: WorkbenchOverlay.BranchPicker, now: Long, git: SourceControl): List<QuickPickItem> {
    val typed = overlay.query.trim()
    fun item(branch: CoreGitBranch): QuickPickItem? {
        val age = DateUtils.getRelativeTimeSpanString(branch.lastCommitSeconds * 1_000, now, DateUtils.MINUTE_IN_MILLIS)
        return QuickPickItem(
            key = branch.name,
            label = branch.name,
            matches = wordMatches(branch.name, typed) ?: return null,
            detail = listOfNotNull(age, branch.subject).joinToString(" · "),
            icon = { CodiconGlyph(if (branch.isCurrent) Codicons.CHECK else Codicons.GIT_BRANCH, ValCodeTheme.colors.sideBarFg) },
            group = if (branch.isRemote) "en el servidor" else "ramas",
            onPick = { git.switchTo(branch) },
        )
    }
    val existing = overlay.branches.mapNotNull(::item)
    if (overlay.branches.any { it.name == typed }) return existing
    val create = QuickPickItem(
        key = "crear",
        label = if (typed.isEmpty()) "Crear rama..." else "Crear la rama «$typed»",
        icon = { CodiconGlyph(Codicons.ADD, ValCodeTheme.colors.sideBarFg) },
        onPick = { if (typed.isEmpty()) git.ask(GitQuestion.NEW_BRANCH) else git.answer(GitQuestion.NEW_BRANCH, typed) },
    )
    // Al escribir, lo primero es lo que ya existe: Intro no debe crear una rama por error.
    return if (typed.isEmpty()) listOf(create) + existing else existing + create
}

internal fun GitQuestion.placeholder(): String = when (this) {
    GitQuestion.NEW_BRANCH -> "Nombre de la rama nueva"
    GitQuestion.REMOTE_URL -> "Dirección del repositorio en internet (https://github.com/usuario/proyecto)"
    GitQuestion.CLONE_URL -> "Dirección del repositorio que quieres traer (https://github.com/usuario/proyecto)"
}

internal fun GitQuestion.emptyText(): String = when (this) {
    GitQuestion.NEW_BRANCH -> "Escribe un nombre y pulsa Intro"
    GitQuestion.REMOTE_URL -> "Este repositorio solo está aquí. Crea uno vacío en GitHub y pega su dirección"
    GitQuestion.CLONE_URL -> "Se guardará en la carpeta personal de Termux"
}

internal fun gitInputItems(overlay: WorkbenchOverlay.GitInput, git: SourceControl): List<QuickPickItem> {
    val text = overlay.text.trim()
    if (text.isEmpty()) return emptyList()
    val label = when (overlay.question) {
        GitQuestion.NEW_BRANCH -> "Crear la rama «$text»"
        GitQuestion.REMOTE_URL -> "Unir este repositorio a $text"
        GitQuestion.CLONE_URL -> "Clonar $text"
    }
    return listOf(QuickPickItem(key = "seguir", label = label, onPick = { git.answer(overlay.question, text) }))
}

private fun SourceControl.switchTo(branch: CoreGitBranch) = switchBranch(CoreGitAction.Switch(branch.name, branch.isRemote), branch.isCurrent)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GitPromptModal(prompt: WorkbenchOverlay.GitPrompt, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val colors = ValCodeTheme.colors
    GitModal(prompt.title, if (prompt.isDestructive) colors.errorFg else colors.focusBorder) {
        Text(prompt.text, color = colors.editorFg, fontSize = 13.sp)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
        ) {
            DialogButton("Cancelar", colors.tabInactiveFg, null, onDismiss)
            if (prompt.isDestructive) {
                DialogButton(prompt.confirmLabel, Color.White, colors.errorFg, onConfirm)
            } else {
                DialogButton(prompt.confirmLabel, colors.buttonFg, colors.buttonBg, onConfirm)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GitIdentityModal(onConfirm: (name: String, email: String) -> Unit, onDismiss: () -> Unit) {
    val colors = ValCodeTheme.colors
    var name by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    val nameFocus = remember { FocusRequester() }
    val emailFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { nameFocus.requestFocus() }
    val confirm = { if (name.isNotBlank() && email.isNotBlank()) onConfirm(name, email) }
    GitModal("¿Quién firma los commits?", colors.focusBorder) {
        Text(
            "Cada commit lleva un nombre y un correo, que verá quien mire el repositorio. Se pregunta una sola vez.",
            color = colors.editorFg,
            fontSize = 13.sp,
        )
        OverlaySearchField(name, "Tu nombre", nameFocus, { name = it }, onSubmit = { emailFocus.requestFocus() })
        OverlaySearchField(email, "tu@correo", emailFocus, { email = it }, onSubmit = confirm)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
        ) {
            DialogButton("Cancelar", colors.tabInactiveFg, null, onDismiss)
            DialogButton("Guardar y confirmar", colors.buttonFg, colors.buttonBg, confirm)
        }
    }
}

@Composable
private fun GitModal(title: String, border: Color, content: @Composable ColumnScope.() -> Unit) {
    val colors = ValCodeTheme.colors
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .modalWidth(440.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(colors.panelBg)
                .border(1.dp, border, RoundedCornerShape(6.dp))
                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = {})
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, color = colors.sideBarTitleFg, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}
