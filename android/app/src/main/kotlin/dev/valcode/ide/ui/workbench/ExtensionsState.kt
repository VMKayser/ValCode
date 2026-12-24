package dev.valcode.ide.ui.workbench

import dev.valcode.ide.bridge.CoreExtensionCall
import dev.valcode.ide.bridge.CoreInstalledExtension
import dev.valcode.ide.marketplace.ExtensionPageContent
import dev.valcode.ide.marketplace.MarketplaceExtension
import java.io.File

data class ExtensionsState(
    val query: String = "",
    val installed: List<CoreInstalledExtension> = emptyList(),
    /** Las más bajadas entre las que ValCode sí aprovecha. */
    val recommended: List<MarketplaceExtension> = emptyList(),
    val popular: List<MarketplaceExtension> = emptyList(),
    /** Lo que encontró la tienda para [query]. */
    val results: List<MarketplaceExtension> = emptyList(),
    val isLoading: Boolean = false,
    /** Por qué falló la última consulta. */
    val error: String? = null,
    /** Lo que se está instalando o quitando; vacío si es un archivo sin identificar. */
    val busyId: String? = null,
    val pages: Map<String, ExtensionPageState> = emptyMap(),
) {
    fun installedById(id: String): CoreInstalledExtension? = installed.find { it.id.equals(id, ignoreCase = true) }

    fun installedItems(words: String = ""): List<ExtensionItem> = installed
        .filter { ext -> words.split(' ').all { "${ext.name} ${ext.id} ${ext.description}".contains(it, ignoreCase = true) } }
        .map { ext -> ExtensionItem(ext.id, storeById(ext.id), ext) }

    fun storeItems(found: List<MarketplaceExtension>): List<ExtensionItem> =
        found.map { ExtensionItem(it.id, it, installedById(it.id)) }

    fun item(id: String): ExtensionItem = ExtensionItem(id, storeById(id), installedById(id))

    private fun storeById(id: String): MarketplaceExtension? {
        val loaded = (pages[id] as? ExtensionPageState.Ready)?.content?.store
        return loaded ?: (results + recommended + popular).find { it.id.equals(id, ignoreCase = true) }
    }
}

sealed interface ExtensionPageState {
    data object Loading : ExtensionPageState
    data class Failed(val reason: String) : ExtensionPageState
    data class Ready(val content: ExtensionPageContent) : ExtensionPageState
}

/** Una extensión vista desde la tienda, desde las instaladas o desde las dos. */
data class ExtensionItem(val id: String, val store: MarketplaceExtension?, val installed: CoreInstalledExtension?) {
    val name: String get() = installed?.name ?: store?.displayName ?: id
    val publisher: String get() = installed?.publisher?.ifEmpty { null } ?: store?.namespace ?: id.substringBefore('.')
    val description: String get() = installed?.description?.ifEmpty { null } ?: store?.description.orEmpty()
    val version: String get() = installed?.version ?: store?.version.orEmpty()

    /** Archivo o dirección de su icono. */
    val icon: String? get() = store?.iconUrl ?: installed?.let { File(it.filesDir, "icon.png").path }
}

/** Lo que se escribe en el buscador: palabras y filtros con `@`, como en VS Code. */
internal data class ExtensionQuery(val words: String, val onlyInstalled: Boolean, val category: String?) {
    companion object {
        private val CATEGORY = Regex("@category:(?:\"([^\"]*)\"?|(\\S*))")

        fun parse(text: String): ExtensionQuery {
            val category = CATEGORY.find(text)
            val rest = text.replace(CATEGORY, "")
            return ExtensionQuery(
                words = rest.split(' ').filter { it.isNotEmpty() && !it.startsWith('@') }.joinToString(" "),
                onlyInstalled = "@installed" in rest,
                category = category?.groupValues?.drop(1)?.firstOrNull { it.isNotBlank() },
            )
        }
    }
}

/** Lo que la vista y la página de extensiones le piden al resto de la app. */
class ExtensionActions(
    val search: (query: String) -> Unit,
    val loadPopular: () -> Unit,
    val open: (id: String) -> Unit,
    val reload: (id: String) -> Unit,
    val install: (ExtensionItem) -> Unit,
    val uninstall: (CoreInstalledExtension) -> Unit,
    /** Los ajustes que declara, en la pestaña de configuración. */
    val openSettings: (id: String) -> Unit,
    val importVsix: () -> Unit,
    /** Ejecutar o no el programa que trae. */
    val trust: (CoreInstalledExtension, isTrusted: Boolean) -> Unit,
    val run: (CoreExtensionCall) -> Unit,
    val pickTheme: (CoreInstalledExtension) -> Unit,
    val pickIconTheme: (CoreInstalledExtension) -> Unit,
    val installWasm: () -> Unit,
    val uninstallWasm: (pluginId: String) -> Unit,
    val runWasm: (pluginId: String, commandId: String) -> Unit,
    val probeTools: () -> Unit,
    val installTool: (command: String) -> Unit,
)
