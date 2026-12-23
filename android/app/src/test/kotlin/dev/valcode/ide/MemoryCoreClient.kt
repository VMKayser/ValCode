package dev.valcode.ide

import dev.valcode.ide.bridge.CoreDocumentBackup
import dev.valcode.ide.bridge.CoreDocumentMeta
import dev.valcode.ide.bridge.CoreEditorAction
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.rust.ValCodeException
import dev.valcode.ide.ui.editor.KeyCommand
import dev.valcode.ide.ui.workbench.WorkbenchController
import dev.valcode.ide.ui.workbench.WorkbenchUiState
import java.io.File

/** Motor de mentira que sí guarda texto: lee y escribe archivos de verdad en un directorio temporal. */
internal class MemoryCoreClient(
    private val base: ValCodeCoreClient = WorkbenchStateTest.FakeCoreClient(),
) : ValCodeCoreClient by base {
    data class Doc(val meta: CoreDocumentMeta, val text: String, val isRemote: Boolean, val mtimeNs: Long?)

    val docs = mutableMapOf<Long, Doc>()
    val closed = mutableListOf<Long>()
    private var seq = 1L

    private fun add(
        title: String,
        path: String?,
        text: String,
        dirty: Boolean,
        remote: Boolean = false,
        mtimeNs: Long? = null,
    ): CoreDocumentMeta {
        val meta = CoreDocumentMeta(seq++, title, path, "plaintext", dirty, text.lines().size, "LF")
        docs[meta.docId] = Doc(meta, text, remote, mtimeNs)
        return meta
    }

    private fun update(docId: Long, change: (Doc) -> Doc): CoreDocumentMeta {
        val next = change(docs.getValue(docId))
        docs[docId] = next
        return next.meta
    }

    fun type(docId: Long, text: String): CoreDocumentMeta =
        update(docId) { it.copy(text = text, meta = it.meta.copy(isDirty = true)) }

    fun addRemote(path: String, text: String, mtimeNs: Long): CoreDocumentMeta =
        add(path.substringAfterLast('/'), path, text, dirty = false, remote = true, mtimeNs = mtimeNs)

    private fun mtimeNs(path: String): Long = File(path).lastModified() * 1_000_000

    override fun openFile(path: String): CoreDocumentMeta =
        docs.values.find { it.meta.path == path }?.meta
            ?: add(path.substringAfterLast('/'), path, File(path).readText(), dirty = false, mtimeNs = mtimeNs(path))

    override fun openScratch(name: String, content: String, languageHint: String?): CoreDocumentMeta =
        add(name, null, content, dirty = false)

    override fun getDocumentMeta(docId: Long): CoreDocumentMeta = docs.getValue(docId).meta

    override fun applyAction(docId: Long, action: CoreEditorAction): Long {
        if (action == CoreEditorAction.ToggleWordWrap) update(docId) { it.copy(meta = it.meta.copy(wordWrap = !it.meta.wordWrap)) }
        return 1
    }

    override fun saveDocument(docId: Long): CoreDocumentMeta {
        val doc = docs.getValue(docId)
        val path = doc.meta.path ?: error("sin ruta")
        if (doc.mtimeNs != null && File(path).exists() && mtimeNs(path) != doc.mtimeNs) {
            throw ValCodeException.FileChanged("'$path' cambió en el disco")
        }
        return overwriteDocument(docId)
    }

    override fun overwriteDocument(docId: Long): CoreDocumentMeta {
        val doc = docs.getValue(docId)
        val path = doc.meta.path ?: error("sin ruta")
        File(path).writeText(doc.text)
        return update(docId) { it.copy(meta = it.meta.copy(isDirty = false), mtimeNs = mtimeNs(path)) }
    }

    override fun saveDocumentAs(docId: Long, path: String): CoreDocumentMeta {
        File(path).apply { parentFile?.mkdirs() }.writeText(docs.getValue(docId).text)
        return update(docId) {
            it.copy(meta = it.meta.copy(path = path, title = path.substringAfterLast('/'), isDirty = false))
        }
    }

    override fun closeDocument(docId: Long): Boolean {
        closed += docId
        return docs.remove(docId) != null
    }

    override fun backupDocument(docId: Long, targetPath: String): CoreDocumentBackup {
        val doc = docs.getValue(docId)
        File(targetPath).writeText(doc.text)
        return CoreDocumentBackup(1, doc.isRemote, doc.mtimeNs)
    }

    override fun restoreDocument(
        title: String,
        path: String?,
        backupPath: String,
        languageId: String?,
        isRemote: Boolean,
        diskMtimeNs: Long?,
    ): CoreDocumentMeta = add(title, path, File(backupPath).readText(), dirty = true, remote = isRemote, mtimeNs = diskMtimeNs)
}

internal fun WorkbenchController.run(state: WorkbenchUiState, cmd: KeyCommand): WorkbenchUiState =
    executeKeyCommand(state, cmd, clipboardTextProvider = { "" }, clipboardWriter = {})
