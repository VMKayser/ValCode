package dev.valcode.ide.session

import dev.valcode.ide.bridge.CoreDocumentMeta
import dev.valcode.ide.bridge.CoreEditorAction
import dev.valcode.ide.bridge.CoreTextPosition
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.l10n.t
import dev.valcode.ide.ui.workbench.EditorPaneState
import dev.valcode.ide.ui.workbench.OpenTab
import dev.valcode.ide.ui.workbench.WorkbenchController
import dev.valcode.ide.ui.workbench.WorkbenchUiState
import java.io.File

/** Pestañas de Termux que no se pueden leer hasta que el agente vuelva a conectarse. */
data class PendingTermuxSession(
    val workspaceRoot: String?,
    val expandedDirs: List<String>,
    val tabs: List<SavedTab>,
    val activeDocKey: Long? = null,
    /** La pestaña que se enseña mientras tanto en el sitio de la activa, que es una de estas. */
    val standIn: StandIn? = null,
)

data class StandIn(val docId: Long, val cursor: CoreTextPosition?)

data class RestoredSession(
    val state: WorkbenchUiState,
    val pendingTermux: PendingTermuxSession?,
    /** La línea que había arriba del todo, por panel y documento. */
    val topLines: Map<Pair<Int, Long>, Int>,
)

/**
 * Guarda y recupera la sesión (proyecto, pestañas y cambios sin guardar), como el *hot exit* de
 * VS Code. Android cierra procesos en segundo plano sin avisar, y en un teléfono con poca RAM
 * pasa a diario: sin esto se perdía todo lo que no estuviera en disco.
 *
 * [dir] debe quedar fuera de las copias de seguridad en la nube (`noBackupFilesDir`): contiene
 * código del usuario. Las escrituras tienen que llegar de un solo hilo a la vez.
 */
class SessionManager(
    private val coreClient: ValCodeCoreClient,
    private val dir: File,
    /** Distingue las copias de este proceso: los docId vuelven a empezar en 1 en cada arranque. */
    private val processTag: String = System.currentTimeMillis().toString(36),
) {
    private val sessionFile = File(dir, "session.json")

    fun load(): SavedSession? =
        runCatching { sessionFile.readText() }.getOrNull()?.let(SavedSession::fromJson)

    /**
     * Primero las copias, después el índice y al final la limpieza: un corte en cualquier punto
     * deja una sesión anterior completa y utilizable.
     */
    fun persist(state: WorkbenchUiState, pending: PendingTermuxSession? = null, topLines: Map<Pair<Int, Long>, Int> = emptyMap()) {
        dir.mkdirs()
        val saved = mutableMapOf<Long, SavedTab>()
        fun savePane(pane: EditorPaneState) = SavedPane(
            tabs = pane.tabs.filter { it.page == null }.map { tab ->
                saved.getOrPut(tab.docId) { saveTab(tab) }.copy(topLine = topLines[pane.paneId to tab.docId] ?: 0)
            },
            activeDocKey = pane.activeTab()?.docId,
        )

        var primary = savePane(state.primaryPane)
        val secondary = state.secondaryPane?.let(::savePane)
        var root = state.workspaceRoot
        var isTermux = state.isTermuxWorkspace
        var expanded = state.expandedDirs.toList()
        if (pending != null) {
            // Aún no se pudieron abrir: se conservan para el próximo intento.
            val openPaths = saved.values.mapNotNull { it.path }.toSet()
            // Su docKey es de otro proceso y puede repetir el de una pestaña de este: los negativos no chocan.
            val waiting = pending.tabs.filter { it.path !in openPaths }
            val renamed = waiting.mapIndexed { i, tab -> tab.copy(docKey = -(i + 1L)) }
            val active = renamed.getOrNull(waiting.indexOfFirst { it.docKey == pending.activeDocKey })
            val returning = active?.docKey?.takeIf { isWaiting(pending, state.activeTab()) }
            primary = primary.copy(tabs = primary.tabs + renamed, activeDocKey = returning ?: primary.activeDocKey)
            if (pending.workspaceRoot != null) {
                root = pending.workspaceRoot
                isTermux = true
                expanded = pending.expandedDirs
            }
        }

        val session = SavedSession(
            workspaceRoot = root,
            isTermuxWorkspace = isTermux,
            expandedDirs = expanded,
            primary = primary,
            secondary = secondary,
            focusedPaneId = state.focusedPaneId,
            sidebarVisible = if (state.sidebarIsDrawer) state.dockedSidebarVisible else state.isSidebarVisible,
            untitledSeq = state.untitledSeq,
            usedCommands = state.usedCommands,
        )
        val tmp = File(dir, "session.json.tmp")
        tmp.writeText(session.toJson())
        check(tmp.renameTo(sessionFile)) { t("no se pudo escribir {0}", sessionFile.path) }

        val inUse = session.allTabs().mapNotNull { it.backupFile }.toSet()
        dir.listFiles { f -> f.name.endsWith(BACKUP_SUFFIX) && f.name !in inUse }?.forEach { it.delete() }
    }

    private fun saveTab(tab: OpenTab): SavedTab {
        val cursor = coreClient.cursorPosition(tab.docId)
        val base = SavedTab(
            docKey = tab.docId,
            title = tab.title,
            path = tab.path,
            languageId = tab.languageId,
            isRemote = isTermuxPath(tab.path),
            line = cursor?.line ?: 0,
            colUtf16 = cursor?.colUtf16 ?: 0,
            wordWrap = tab.wordWrap,
        )
        if (!tab.isDirty) return base
        val name = "$processTag-${tab.docId}$BACKUP_SUFFIX"
        val info = coreClient.backupDocument(tab.docId, File(dir, name).absolutePath)
        return base.copy(
            isRemote = info.isRemote,
            diskMtimeNs = info.diskMtimeNs,
            backupFile = name,
        )
    }

    /** Reabre [session] sobre [base], que ya tiene abierto el proyecto pero ninguna pestaña. */
    fun restore(
        controller: WorkbenchController,
        base: WorkbenchUiState,
        session: SavedSession,
    ): RestoredSession {
        val opened = mutableMapOf<Long, OpenTab>()
        val pendingTabs = mutableListOf<SavedTab>()
        var recovered = 0
        fun open(tab: SavedTab, meta: CoreDocumentMeta) {
            opened[tab.docKey] = controller.tabFromMeta(returnTo(tab, meta))
        }
        for (tab in session.allTabs().distinctBy { it.docKey }) {
            val backup = tab.backupFile?.let { File(dir, it) }?.takeIf { it.isFile }
            when {
                backup != null -> restoreFromBackup(tab, backup)?.let {
                    open(tab, it)
                    recovered++
                }
                tab.isRemote -> pendingTabs += tab
                tab.path != null && File(tab.path).isFile ->
                    runCatching { coreClient.openFile(tab.path) }.getOrNull()?.let { open(tab, it) }
            }
        }

        val topLines = mutableMapOf<Pair<Int, Long>, Int>()
        fun rebuild(paneId: Int, pane: SavedPane): EditorPaneState {
            pane.tabs.forEach { tab -> opened[tab.docKey]?.let { topLines[paneId to it.docId] = tab.topLine } }
            val tabs = pane.tabs.mapNotNull { opened[it.docKey] }.distinctBy { it.docId }
            val active = pane.activeDocKey?.let { opened[it] } ?: tabs.lastOrNull()
            return EditorPaneState(paneId = paneId, tabs = tabs, activeDocId = active?.docId)
        }

        val secondary = session.secondary?.let { rebuild(2, it) }?.takeIf { it.tabs.isNotEmpty() }
        var state = base.copy(
            primaryPane = rebuild(1, session.primary),
            secondaryPane = secondary,
            focusedPaneId = if (secondary != null) session.focusedPaneId else 1,
            untitledSeq = maxOf(base.untitledSeq, session.untitledSeq),
        )
        state.activeTab()?.let { coreClient.cursorPosition(it.docId) }?.let { cursor ->
            state = state.copy(cursorLine = cursor.line + 1, cursorCol = cursor.visualCol + 1)
        }

        val pending = if (session.isTermuxWorkspace || pendingTabs.isNotEmpty()) {
            val active = (if (session.focusedPaneId == 2) session.secondary else session.primary)?.activeDocKey
            PendingTermuxSession(
                workspaceRoot = session.workspaceRoot.takeIf { session.isTermuxWorkspace },
                expandedDirs = session.expandedDirs,
                tabs = pendingTabs,
                activeDocKey = active,
                standIn = state.activeTab()?.takeIf { pendingTabs.any { it.docKey == active } }?.let(::standInOf),
            )
        } else {
            null
        }
        val message = when {
            recovered > 0 && pending != null ->
                t("Recuperado(s) {0} archivo(s) sin guardar. Conecta Termux para reabrir el resto", recovered)
            recovered > 0 -> t("Recuperado(s) {0} archivo(s) sin guardar", recovered)
            pending != null -> t("Conecta Termux para reabrir tu proyecto")
            else -> state.statusMessage
        }
        return RestoredSession(state.copy(statusMessage = message), pending, topLines)
    }

    private fun standInOf(tab: OpenTab) = StandIn(tab.docId, coreClient.cursorPosition(tab.docId))

    /** Si [active] sigue delante solo por esperar a la otra: nadie eligió una pestaña ni escribió desde entonces. */
    fun isWaiting(pending: PendingTermuxSession, active: OpenTab?): Boolean =
        active == null || pending.standIn == standInOf(active)

    /** Deja un documento recién abierto como en la sesión: el cursor en su sitio y las líneas ajustadas o no. */
    fun returnTo(tab: SavedTab, meta: CoreDocumentMeta): CoreDocumentMeta = runCatching {
        coreClient.jumpToLocation(meta.docId, tab.line, tab.colUtf16)
        if (tab.wordWrap != null && tab.wordWrap != meta.wordWrap) {
            coreClient.applyAction(meta.docId, CoreEditorAction.ToggleWordWrap)
        }
        coreClient.getDocumentMeta(meta.docId)
    }.getOrDefault(meta)

    /** Si el archivo cambió después de la copia, guardar no lo pisa: se pregunta qué versión queda. */
    private fun restoreFromBackup(tab: SavedTab, backup: File): CoreDocumentMeta? =
        runCatching {
            coreClient.restoreDocument(
                title = tab.title,
                path = tab.path,
                backupPath = backup.absolutePath,
                languageId = tab.languageId,
                isRemote = tab.isRemote,
                diskMtimeNs = tab.diskMtimeNs,
            )
        }.getOrNull()

    companion object {
        private const val BACKUP_SUFFIX = ".bak"
    }
}

const val TERMUX_DATA_PREFIX = "/data/data/com.termux/"

fun isTermuxPath(path: String?): Boolean = path?.startsWith(TERMUX_DATA_PREFIX) == true
