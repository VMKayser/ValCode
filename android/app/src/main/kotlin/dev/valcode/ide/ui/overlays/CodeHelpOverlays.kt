package dev.valcode.ide.ui.overlays

import dev.valcode.ide.bridge.CoreCodeAction
import dev.valcode.ide.code.CodeHelp
import dev.valcode.ide.l10n.t
import dev.valcode.ide.l10n.tLater
import dev.valcode.ide.theme.CodiconGlyph
import dev.valcode.ide.theme.Codicons
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.ui.workbench.WorkbenchOverlay

/** Dónde se usa algo, por archivos. Se busca tanto en la línea como en el nombre del archivo. */
internal fun referenceItems(overlay: WorkbenchOverlay.References, help: CodeHelp): List<QuickPickItem> =
    overlay.places.mapIndexedNotNull { index, place ->
        val found = wordMatches(place.preview, overlay.query)
        if (found == null && wordMatches(place.relativePath, overlay.query) == null) return@mapIndexedNotNull null
        QuickPickItem(
            key = "$index",
            // Un archivo que no se pudo leer no tiene línea que enseñar.
            label = place.preview.ifEmpty { t("Línea {0}", place.line + 1) },
            matches = if (overlay.query.isBlank()) listOf(place.nameStart until place.nameEnd) else found.orEmpty(),
            detail = "${place.line + 1}",
            group = place.relativePath,
            onPick = { help.goTo(place) },
        )
    }

internal fun renameItems(overlay: WorkbenchOverlay.RenameSymbol, help: CodeHelp): List<QuickPickItem> {
    val name = overlay.name.trim()
    if (name.isEmpty() || name == overlay.oldName) return emptyList()
    return listOf(QuickPickItem(key = "cambiar", label = t("Cambiar «{0}» por «{1}» en todo el proyecto", overlay.oldName, name), onPick = { help.rename(overlay) }))
}

internal fun codeActionItems(overlay: WorkbenchOverlay.CodeActions, help: CodeHelp): List<QuickPickItem> =
    overlay.actions.withIndex().sortedBy { (_, action) -> action.group.ordinal }.mapNotNull { (index, action) ->
        QuickPickItem(
            key = "$index",
            label = action.title,
            matches = wordMatches(action.title, overlay.query) ?: return@mapNotNull null,
            icon = {
                val colors = ValCodeTheme.colors
                CodiconGlyph(action.group.glyph, if (action.isFix) colors.warningFg else colors.sideBarFg)
            },
            group = action.group.label,
            onPick = { help.apply(overlay, index) },
        )
    }

private enum class ActionGroup(private val text: String, val glyph: String) {
    FIX(tLater("correcciones"), Codicons.LIGHTBULB),
    REFACTOR(tLater("reorganizar el código"), Codicons.SYMBOL_STRUCTURE),
    FILE(tLater("todo el archivo"), Codicons.SYMBOL_FILE),
    OTHER(tLater("otras"), Codicons.SYMBOL_EVENT),
    ;

    val label get() = t(text)
}

private val CoreCodeAction.group: ActionGroup
    get() = when {
        isFix -> ActionGroup.FIX
        kind.startsWith("refactor") -> ActionGroup.REFACTOR
        kind.startsWith("source") -> ActionGroup.FILE
        else -> ActionGroup.OTHER
    }
