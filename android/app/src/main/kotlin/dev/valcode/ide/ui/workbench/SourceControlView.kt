package dev.valcode.ide.ui.workbench

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.valcode.ide.bridge.CoreGitAction
import dev.valcode.ide.bridge.CoreGitAvailability
import dev.valcode.ide.bridge.CoreGitFileChange
import dev.valcode.ide.bridge.CoreGitStatus
import dev.valcode.ide.git.SourceControl
import dev.valcode.ide.l10n.t
import dev.valcode.ide.theme.CodiconGlyph
import dev.valcode.ide.theme.Codicons
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.theme.buttonSurface
import dev.valcode.ide.ui.editor.InputMode
import dev.valcode.ide.ui.icons.FileIcon

/** Lo que el panel de Git necesita del resto de la app. */
class SourceControlActions(
    val git: SourceControl,
    val openFile: (path: String) -> Unit,
    val connectTermux: () -> Unit,
    val installGit: () -> Unit,
)

/** Las cuentas de lo que falta subir y bajar, como «2↓ 1↑»; vacío si nada. */
internal fun syncCounts(status: CoreGitStatus): String =
    listOfNotNull("${status.behind}↓".takeIf { status.behind > 0 }, "${status.ahead}↑".takeIf { status.ahead > 0 }).joinToString(" ")

/** Hay commits aquí y la rama no está en ningún servidor. */
internal val CoreGitStatus.canPublish: Boolean get() = isRepo && hasCommits && upstream.isEmpty() && branch != DETACHED

private const val DETACHED = "detached HEAD"

@Composable
internal fun SourceControlHeaderButtons(state: WorkbenchUiState, touch: Boolean, actions: SourceControlActions) {
    val size = if (touch) 34.dp else 22.dp
    val git = actions.git
    var isOpen by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconAction(Codicons.REFRESH, t("Actualizar"), size, onClick = git::refresh)
        Box {
            IconAction(Codicons.ELLIPSIS, t("Más acciones de Git"), size) { isOpen = true }
            if (isOpen) PointerMenu(Offset.Zero, moreActions(state.gitStatus, git), touch) { isOpen = false }
        }
    }
}

private fun moreActions(status: CoreGitStatus, git: SourceControl): List<TopMenuEntry> {
    val clone = TopMenuEntry.Action(t("Clonar repositorio...")) { git.ask(GitQuestion.CLONE_URL) }
    if (!status.isRepo) return listOf(clone)
    val hasServer = status.upstream.isNotEmpty()
    val changes = status.unstaged + status.untracked
    val isMerging = status.mergeMessage != null
    return listOf(
        TopMenuEntry.Action(t("Bajar cambios"), enabled = hasServer) { git.run(CoreGitAction.Pull) },
        TopMenuEntry.Action(t("Subir cambios"), enabled = hasServer) { git.run(CoreGitAction.Push) },
        TopMenuEntry.Action(t("Sincronizar cambios"), enabled = hasServer) { git.run(CoreGitAction.Sync) },
        TopMenuEntry.Action(t("Mirar si hay cambios en el servidor"), enabled = hasServer) { git.run(CoreGitAction.Fetch) },
        TopMenuEntry.Action(t("Publicar rama"), enabled = status.canPublish) { git.run(CoreGitAction.Publish) },
        TopMenuEntry.Divider,
        TopMenuEntry.Action(t("Cambiar de rama...")) { git.pickBranch() },
        TopMenuEntry.Action(t("Crear rama...")) { git.ask(GitQuestion.NEW_BRANCH) },
        TopMenuEntry.Action(t("Fusionar rama..."), enabled = !isMerging) { git.pickBranch(toMerge = true) },
        TopMenuEntry.Action(t("Anular la fusión"), enabled = isMerging) { git.run(CoreGitAction.AbortMerge) },
        TopMenuEntry.Divider,
        TopMenuEntry.Action(t("Preparar todos los cambios"), enabled = changes.isNotEmpty()) { git.stageAll() },
        TopMenuEntry.Action(t("Quitar todo lo preparado"), enabled = status.staged.isNotEmpty()) { git.run(CoreGitAction.UnstageAll) },
        TopMenuEntry.Action(t("Descartar todos los cambios..."), enabled = changes.isNotEmpty()) { git.askDiscard(changes) },
        TopMenuEntry.Divider,
        clone,
    )
}

@Composable
internal fun SourceControlView(state: WorkbenchUiState, touch: Boolean, actions: SourceControlActions) {
    val status = state.gitStatus
    if (!status.isRepo) return Welcome(state, actions)

    val git = actions.git
    val (conflicts, unstaged) = status.unstaged.partition { it.isConflict }
    val changes = unstaged + status.untracked
    var hasStaged by rememberSaveable { mutableStateOf(true) }
    var hasChanges by rememberSaveable { mutableStateOf(true) }
    LazyColumn(Modifier.fillMaxSize()) {
        item("commit") {
            Column(
                Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CommitMessage(state, touch, git)
                MainButton(state, touch, git)
                if (state.gitNotice != null) Notice(state.gitNotice, onClose = git::closeNotice)
            }
        }
        if (conflicts.isNotEmpty()) {
            group(t("Conflictos"), conflicts, isStaged = false, isOpen = true, onToggle = {}, touch, actions)
        }
        if (status.staged.isNotEmpty()) {
            group(t("Cambios preparados"), status.staged, isStaged = true, hasStaged, { hasStaged = !hasStaged }, touch, actions) { size ->
                IconAction(Codicons.REMOVE, t("Quitar todo lo preparado"), size) { git.run(CoreGitAction.UnstageAll) }
            }
        }
        group(t("Cambios"), changes, isStaged = false, hasChanges, { hasChanges = !hasChanges }, touch, actions) { size ->
            if (changes.isNotEmpty()) {
                IconAction(Codicons.DISCARD, t("Descartar todos los cambios"), size) { git.askDiscard(changes) }
                IconAction(Codicons.ADD, t("Preparar todos los cambios"), size) { git.stageAll() }
            }
        }
    }
}

private fun LazyListScope.group(
    title: String,
    changes: List<CoreGitFileChange>,
    isStaged: Boolean,
    isOpen: Boolean,
    onToggle: () -> Unit,
    touch: Boolean,
    actions: SourceControlActions,
    buttons: @Composable (size: Dp) -> Unit = {},
) {
    item("title:$title") {
        SideBarSectionHeader(title, isOpen, touch, onToggle, badge = { Badge(changes.size) }) { buttons(if (touch) 34.dp else 22.dp) }
    }
    if (isOpen) {
        items(changes, key = { "$title:${it.relPath}" }) { ChangeRow(it, isStaged, touch, actions) }
    }
}

@Composable
internal fun Badge(count: Int) {
    val colors = ValCodeTheme.colors
    Box(
        Modifier
            .padding(start = 4.dp)
            .heightIn(min = 16.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(colors.activityBarBadgeBg)
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text("$count", color = colors.activityBarBadgeFg, fontSize = 11.sp)
    }
}

@Composable
private fun CommitMessage(state: WorkbenchUiState, touch: Boolean, git: SourceControl) {
    val colors = ValCodeTheme.colors
    BasicTextField(
        value = state.gitCommitMessage,
        onValueChange = git::editMessage,
        maxLines = 8,
        textStyle = TextStyle(color = colors.inputFg, fontSize = 13.sp),
        cursorBrush = SolidColor(colors.editorCursorFg),
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = t("Mensaje del commit") }
            .onPreviewKeyEvent {
                val isCommit = it.isCtrlPressed && (it.key == Key.Enter || it.key == Key.NumPadEnter)
                if (isCommit && it.type == KeyEventType.KeyDown) git.commit(andSync = false)
                isCommit
            },
        decorationBox = { field ->
            Box(
                Modifier
                    .clip(RoundedCornerShape(3.dp))
                    .background(colors.inputBg)
                    .border(1.dp, colors.inputBorder, RoundedCornerShape(3.dp))
                    .padding(horizontal = 8.dp, vertical = if (touch) 10.dp else 5.dp),
            ) {
                if (state.gitCommitMessage.isEmpty()) {
                    val how = if (touch) "" else t(" (Ctrl+Intro)")
                    Text(
                        text = t("Mensaje para «{0}»{1}", state.gitStatus.branch, how),
                        color = colors.tabInactiveFg,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                field()
            }
        },
    )
}

/** Confirmar si hay algo que confirmar; si no, lo que falte con el servidor. */
@Composable
private fun MainButton(state: WorkbenchUiState, touch: Boolean, git: SourceControl) {
    val status = state.gitStatus
    val hasChanges = status.staged.isNotEmpty() || status.unstaged.isNotEmpty() || status.untracked.isNotEmpty() ||
        status.mergeMessage != null
    val task = state.gitTask
    val counts = syncCounts(status)
    when {
        task != null -> PanelButton(Codicons.SYNC, task, touch, enabled = false) {}
        !hasChanges && status.canPublish -> PanelButton(Codicons.CLOUD_UPLOAD, t("Publicar rama"), touch) { git.run(CoreGitAction.Publish) }
        !hasChanges && counts.isNotEmpty() ->
            PanelButton(Codicons.SYNC, t("Sincronizar cambios {0}", counts), touch) { git.run(CoreGitAction.Sync) }
        else -> {
            val label = if (status.staged.isEmpty() && hasChanges) t("Confirmar todo") else t("Confirmar")
            val andSync = if (status.upstream.isEmpty()) t("Confirmar y publicar la rama") else t("Confirmar y sincronizar")
            PanelButton(
                glyph = Codicons.CHECK,
                label = label,
                touch = touch,
                enabled = hasChanges,
                more = listOf(
                    TopMenuEntry.Action(label) { git.commit(andSync = false) },
                    TopMenuEntry.Action(andSync, enabled = status.branch != DETACHED) { git.commit(andSync = true) },
                ),
            ) { git.commit(andSync = false) }
        }
    }
}

@Composable
internal fun PanelButton(
    glyph: String?,
    label: String,
    touch: Boolean,
    enabled: Boolean = true,
    more: List<TopMenuEntry> = emptyList(),
    onClick: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    val alpha = if (enabled) 1f else 0.5f
    val height = if (touch) 40.dp else 28.dp
    Row(
        Modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(4.dp))
            .buttonSurface(colors, RoundedCornerShape(4.dp), strength = alpha),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).fillMaxHeight().clickable(enabled, role = Role.Button, onClick = onClick).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        ) {
            if (glyph != null) CodiconGlyph(glyph, colors.buttonFg.copy(alpha = alpha), size = 14.sp)
            Text(label, color = colors.buttonFg.copy(alpha = alpha), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (more.isNotEmpty() && enabled) {
            var isOpen by remember { mutableStateOf(false) }
            Box(Modifier.width(1.dp).height(height - 10.dp).background(colors.buttonFg.copy(alpha = 0.3f)))
            Box(
                Modifier
                    .width(if (touch) 40.dp else 26.dp)
                    .fillMaxHeight()
                    .clickable(role = Role.Button) { isOpen = true }
                    .semantics { contentDescription = t("Más formas de confirmar") },
                contentAlignment = Alignment.Center,
            ) {
                CodiconGlyph(Codicons.CHEVRON_DOWN, colors.buttonFg, size = 14.sp)
                if (isOpen) PointerMenu(Offset.Zero, more, touch) { isOpen = false }
            }
        }
    }
}

/** Por qué no se pudo hacer algo, con el color de los errores a un lado. */
@Composable
private fun Notice(text: String, onClose: () -> Unit) {
    val colors = ValCodeTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(RoundedCornerShape(3.dp))
            .background(colors.inputBg),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(colors.errorFg))
        Text(text, color = colors.sideBarFg, fontSize = 12.sp, modifier = Modifier.weight(1f).padding(8.dp))
        IconAction(Codicons.CLOSE, t("Cerrar el aviso"), 28.dp, onClick = onClose)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChangeRow(change: CoreGitFileChange, isStaged: Boolean, touch: Boolean, actions: SourceControlActions) {
    val colors = ValCodeTheme.colors
    val git = actions.git
    val interactions = remember { MutableInteractionSource() }
    val isHovered by interactions.collectIsHoveredAsState()
    var pressedAt by remember { mutableStateOf(Offset.Zero) }
    var menuAt by remember { mutableStateOf<Offset?>(null) }
    val mark = gitMarkOf(change.statusCode)
    val isDeleted = mark == GitMark.DELETED
    val name = change.relPath.substringAfterLast('/')
    val buttonSize = if (touch) 34.dp else 22.dp
    val toggleLabel = if (isStaged) t("Quitar {0} de lo preparado", name) else t("Preparar {0}", name)
    val toggle = {
        if (isStaged) git.run(CoreGitAction.Unstage(listOf(change.relPath))) else git.stage(listOf(change))
    }
    Row(
        Modifier
            .fillMaxWidth()
            .height(if (touch) 38.dp else 22.dp)
            .background(if (isHovered) colors.listHoverBg else Color.Transparent)
            .onContextMenu { menuAt = it }
            .onPointerDown { pressedAt = it }
            .combinedClickable(
                interactionSource = interactions,
                indication = null,
                onLongClickLabel = t("Más acciones"),
                onLongClick = { menuAt = pressedAt },
                onClick = { git.open(change, isStaged) },
            )
            .padding(start = 20.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FileIcon(name)
        Spacer(Modifier.width(6.dp))
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = name,
                color = mark.color(colors),
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textDecoration = if (isDeleted) TextDecoration.LineThrough else null,
            )
            // Lo que sobre: lo que se busca es el nombre.
            Text(
                text = change.relPath.substringBeforeLast('/', ""),
                color = colors.tabInactiveFg,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 6.dp),
            )
        }
        // Con el ratón salen al pasar por la fila; con el dedo no hay otra forma de verlos.
        if (isHovered || touch) {
            if (isHovered && !isDeleted) {
                IconAction(Codicons.GO_TO_FILE, t("Abrir {0}", name), buttonSize) { actions.openFile(change.fullPath) }
            }
            if (!isStaged && !change.isConflict) {
                IconAction(Codicons.DISCARD, t("Descartar los cambios de {0}", name), buttonSize) { git.askDiscard(listOf(change)) }
            }
            IconAction(if (isStaged) Codicons.REMOVE else Codicons.ADD, toggleLabel, buttonSize, onClick = toggle)
        }
        Text(mark.letter, color = mark.color(colors), fontSize = 12.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center, modifier = Modifier.padding(start = 4.dp).width(14.dp))
        menuAt?.let { at ->
            val entries = listOfNotNull(
                TopMenuEntry.Action(t("Abrir cambios")) { git.open(change, isStaged) }.takeUnless { change.isNew },
                TopMenuEntry.Action(t("Abrir archivo")) { actions.openFile(change.fullPath) }.takeUnless { isDeleted },
                TopMenuEntry.Divider,
                TopMenuEntry.Action(if (isStaged) t("Quitar de lo preparado") else t("Preparar cambios"), onClick = toggle),
                TopMenuEntry.Action(if (change.isNew) t("Borrar archivo...") else t("Descartar cambios...")) { git.askDiscard(listOf(change)) }
                    .takeUnless { isStaged || change.isConflict },
            )
            PointerMenu(at, entries, touch) { menuAt = null }
        }
    }
}

/** Lo que sale cuando no hay un repositorio que enseñar: qué falta y el botón que lo arregla. */
@Composable
private fun Welcome(state: WorkbenchUiState, actions: SourceControlActions) {
    val colors = ValCodeTheme.colors
    val touch = state.effectiveInputMode == InputMode.TOUCH
    val git = actions.git
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        @Composable
        fun say(text: String) = Text(text, color = colors.sideBarFg, fontSize = 13.sp)

        val busy = state.gitTask
        when {
            busy != null -> PanelButton(Codicons.SYNC, busy, touch, enabled = false) {}
            !state.agentStatus.connected -> {
                say(t("Git funciona dentro de Termux. Conéctalo para ver tus cambios, confirmarlos y subirlos."))
                PanelButton(null, t("Conectar Termux"), touch, onClick = actions.connectTermux)
            }
            else -> when (state.gitStatus.availability) {
                CoreGitAvailability.UNKNOWN, CoreGitAvailability.READY -> say(t("Mirando la carpeta…"))
                CoreGitAvailability.NO_REPOSITORY -> {
                    say(t("La carpeta abierta no tiene un repositorio de Git. Con uno puedes guardar versiones de tu trabajo y subirlas."))
                    PanelButton(null, t("Inicializar repositorio"), touch) { git.run(CoreGitAction.Init) }
                    say(t("O trae uno que ya exista en GitHub o en otro servidor."))
                    PanelButton(null, t("Clonar repositorio"), touch) { git.ask(GitQuestion.CLONE_URL) }
                }
                CoreGitAvailability.UNTRUSTED -> {
                    say(
                        t("Git no se fía de esta carpeta porque su dueño es otro usuario del sistema. Es lo normal en el almacenamiento compartido. Confía en ella solo si sabes de dónde salió lo que tiene dentro."),
                    )
                    PanelButton(null, t("Confiar en esta carpeta"), touch) { git.run(CoreGitAction.TrustFolder) }
                }
                CoreGitAvailability.NOT_INSTALLED -> {
                    say(t("Falta Git en Termux."))
                    PanelButton(null, t("Instalar Git"), touch, onClick = actions.installGit)
                }
                CoreGitAvailability.OUT_OF_REACH -> {
                    say(
                        t("Este proyecto está guardado dentro de ValCode, donde Termux no puede entrar. Para usar Git, trabaja en una carpeta de Termux o del almacenamiento compartido."),
                    )
                    PanelButton(null, t("Clonar repositorio"), touch) { git.ask(GitQuestion.CLONE_URL) }
                }
                CoreGitAvailability.UNREACHABLE -> {
                    say(t("Termux no contesta."))
                    PanelButton(null, t("Reintentar"), touch, onClick = git::refresh)
                }
            }
        }
        state.gitNotice?.let { Notice(it, onClose = git::closeNotice) }
    }
}
