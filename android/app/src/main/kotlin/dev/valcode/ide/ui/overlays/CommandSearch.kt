package dev.valcode.ide.ui.overlays

import dev.valcode.ide.l10n.t

internal enum class CommandGroup { RECENT, COMMON, OTHER, SIMILAR }

/** Un comando de la paleta que casa con lo escrito. */
internal class FoundCommand(
    val item: PaletteActionItem,
    val matches: List<IntRange>,
    /** Su nombre en inglés, si es por ese por el que casa. */
    val alias: String,
    val group: CommandGroup,
)

/** Lo que se ofrece antes de haber usado nada. */
private val COMMON = listOf("quick_open", "open_folder", "termux", "lsp_fmt", "comment", "new_term", "themes")

/**
 * Los comandos que casan con [query], ordenados como en VS Code: los usados hace poco, y el resto por
 * su nombre. Los que solo casan a mitad de una palabra van al final. [used] empieza por el último, y
 * [english] da el nombre en inglés de cada uno: también vale buscar por él.
 */
internal fun findCommands(commands: List<PaletteActionItem>, query: String, used: List<String>, english: Map<String, String>): List<FoundCommand> {
    val isSearching = query.isNotBlank()
    val found = commands.mapNotNull { item ->
        val own = wordMatches(item.label, query)
        val alias = if (own == null) english[item.label] ?: return@mapNotNull null else ""
        val matches = own ?: wordMatches(alias, query) ?: return@mapNotNull null
        val text = if (own == null) alias else item.label
        val group = when {
            matches.any { !startsWord(text, it.first) } -> CommandGroup.SIMILAR
            item.id in used -> CommandGroup.RECENT
            !isSearching && item.id in COMMON -> CommandGroup.COMMON
            else -> CommandGroup.OTHER
        }
        FoundCommand(item, own.orEmpty(), alias, group)
    }
    return found.sortedWith(
        compareBy(
            { it.group },
            {
                when (it.group) {
                    CommandGroup.RECENT -> used.indexOf(it.item.id)
                    CommandGroup.COMMON -> COMMON.indexOf(it.item.id)
                    else -> 0
                }
            },
            { foldLetters(it.item.label) },
        ),
    )
}

internal fun commandItems(found: List<FoundCommand>, onPick: (PaletteActionItem) -> (() -> Unit)): List<QuickPickItem> {
    // Con un solo grupo no hay nada que distinguir.
    val hasGroups = found.distinctBy { it.group }.size > 1
    return found.map { command ->
        QuickPickItem(
            key = command.item.id,
            label = command.item.label,
            matches = command.matches,
            detail = command.alias,
            shortcut = command.item.shortcut,
            group = if (hasGroups) nameOf(command.group) else "",
            onPick = onPick(command.item),
        )
    }
}

private fun nameOf(group: CommandGroup) = when (group) {
    CommandGroup.RECENT -> t("usados recientemente")
    CommandGroup.COMMON -> t("usados habitualmente")
    CommandGroup.OTHER -> t("otros comandos")
    CommandGroup.SIMILAR -> t("comandos similares")
}
