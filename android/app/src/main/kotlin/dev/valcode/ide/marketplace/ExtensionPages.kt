package dev.valcode.ide.marketplace

import dev.valcode.ide.bridge.CoreExtensionDetails
import dev.valcode.ide.bridge.CoreInstalledExtension
import dev.valcode.ide.bridge.CoreMarkdownBlock
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.l10n.L10n
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.File

/** Lo que muestra la página de una extensión. */
data class ExtensionPageContent(
    val store: MarketplaceExtension?,
    val details: CoreExtensionDetails,
    val readme: List<CoreMarkdownBlock>,
    val changelog: List<CoreMarkdownBlock>,
)

/** Reúne la página de una extensión: lo instalado manda y la tienda completa lo que falte. */
object ExtensionPages {
    private val manifestStrings get() = listOf("package.nls.${L10n.language}.json", "package.nls.json")

    suspend fun load(id: String, installed: CoreInstalledExtension?, core: ValCodeCoreClient): ExtensionPageContent =
        withContext(Dispatchers.IO) {
            val found = runCatching { OpenVsxClient.find(id) }
            // Sin red, una extensión instalada se puede consultar igual.
            val store = if (installed == null) found.getOrThrow() else found.getOrNull()
            coroutineScope {
                val details = async { loadDetails(store, installed, core) }
                val readme = async { core.parseMarkdown(document("readme", store?.readmeUrl, installed)) }
                val changelog = async { core.parseMarkdown(document("changelog", store?.changelogUrl, installed)) }
                ExtensionPageContent(store, details.await(), readme.await(), changelog.await())
            }
        }

    /** Solo la descripción, para saber si vale la pena bajar el paquete. */
    fun loadDetails(store: MarketplaceExtension?, installed: CoreInstalledExtension?, core: ValCodeCoreClient): CoreExtensionDetails {
        val read: (String) -> String = if (installed != null) {
            { name -> File(installed.filesDir, name).readText() }
        } else {
            { name -> OpenVsxClient.getText(checkNotNull(store).filesUrl + name) }
        }
        val manifest = read("package.json")
        // Casi todas traen sus textos en el propio manifiesto.
        val strings = if ("\"%" in manifest) manifestStrings.mapNotNull { runCatching { read(it) }.getOrNull() } else emptyList()
        return core.describeExtension(manifest, strings)
    }

    private fun document(name: String, url: String?, installed: CoreInstalledExtension?): String {
        val local = installed?.let { File(it.filesDir).listFiles() }?.find { it.name.equals("$name.md", ignoreCase = true) }
        return runCatching { local?.readText() ?: url?.let(OpenVsxClient::getText) }.getOrNull().orEmpty()
    }
}
