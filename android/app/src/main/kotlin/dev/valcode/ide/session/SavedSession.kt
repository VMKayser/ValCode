package dev.valcode.ide.session

import org.json.JSONArray
import org.json.JSONObject

/** Una pestaña tal como quedó. [backupFile] solo existe si tenía cambios sin guardar. */
data class SavedTab(
    val docKey: Long,
    val title: String,
    val path: String?,
    val languageId: String,
    val isRemote: Boolean = false,
    /** Fecha del archivo del que salió el texto: detecta que otro programa lo cambió entre tanto. */
    val diskMtimeNs: Long? = null,
    val backupFile: String? = null,
    /** El cursor, desde 0. */
    val line: Int = 0,
    val colUtf16: Int = 0,
    /** Lo que había arriba del todo en su panel. */
    val topLine: Int = 0,
    val wordWrap: Boolean? = null,
)

data class SavedPane(
    val tabs: List<SavedTab> = emptyList(),
    val activeDocKey: Long? = null,
)

/** Lo que ValCode necesita para volver a donde estaba, aunque Android haya cerrado el proceso. */
data class SavedSession(
    val workspaceRoot: String,
    val isTermuxWorkspace: Boolean = false,
    val expandedDirs: List<String> = emptyList(),
    val primary: SavedPane = SavedPane(),
    val secondary: SavedPane? = null,
    val focusedPaneId: Int = 1,
    val sidebarVisible: Boolean = true,
    val untitledSeq: Int = 1,
    /** Los comandos elegidos en la paleta, el último primero. */
    val usedCommands: List<String> = emptyList(),
) {
    fun allTabs(): List<SavedTab> = primary.tabs + secondary?.tabs.orEmpty()

    fun toJson(): String = JSONObject().apply {
        put("version", FORMAT_VERSION)
        put("workspaceRoot", workspaceRoot)
        put("isTermuxWorkspace", isTermuxWorkspace)
        put("expandedDirs", JSONArray(expandedDirs))
        put("primary", primary.toJsonObject())
        secondary?.let { put("secondary", it.toJsonObject()) }
        put("focusedPaneId", focusedPaneId)
        put("sidebarVisible", sidebarVisible)
        put("untitledSeq", untitledSeq)
        put("usedCommands", JSONArray(usedCommands))
    }.toString()

    companion object {
        private const val FORMAT_VERSION = 1

        /** Devuelve null si el archivo está dañado o es de un formato que no conocemos. */
        fun fromJson(raw: String): SavedSession? = runCatching {
            val o = JSONObject(raw)
            if (o.getInt("version") != FORMAT_VERSION) return null
            SavedSession(
                workspaceRoot = o.getString("workspaceRoot"),
                isTermuxWorkspace = o.optBoolean("isTermuxWorkspace"),
                expandedDirs = o.optJSONArray("expandedDirs").orEmptyList { getString(it) },
                primary = paneFrom(o.getJSONObject("primary")),
                secondary = o.optJSONObject("secondary")?.let(::paneFrom),
                focusedPaneId = o.optInt("focusedPaneId", 1),
                sidebarVisible = o.optBoolean("sidebarVisible", true),
                untitledSeq = o.optInt("untitledSeq", 1),
                usedCommands = o.optJSONArray("usedCommands").orEmptyList { getString(it) },
            )
        }.getOrNull()

        private fun paneFrom(o: JSONObject) = SavedPane(
            tabs = o.optJSONArray("tabs").orEmptyList { tabFrom(getJSONObject(it)) },
            activeDocKey = o.longOrNull("activeDocKey"),
        )

        private fun tabFrom(o: JSONObject) = SavedTab(
            docKey = o.getLong("docKey"),
            title = o.getString("title"),
            path = o.stringOrNull("path"),
            languageId = o.optString("languageId", "plaintext"),
            isRemote = o.optBoolean("isRemote"),
            diskMtimeNs = o.longOrNull("diskMtimeNs"),
            backupFile = o.stringOrNull("backupFile"),
            line = o.optInt("line"),
            colUtf16 = o.optInt("colUtf16"),
            topLine = o.optInt("topLine"),
            wordWrap = if (o.has("wordWrap")) o.getBoolean("wordWrap") else null,
        )

        private fun SavedPane.toJsonObject() = JSONObject().apply {
            put("tabs", JSONArray().also { arr -> tabs.forEach { arr.put(it.toJsonObject()) } })
            activeDocKey?.let { put("activeDocKey", it) }
        }

        private fun SavedTab.toJsonObject() = JSONObject().apply {
            put("docKey", docKey)
            put("title", title)
            path?.let { put("path", it) }
            put("languageId", languageId)
            put("isRemote", isRemote)
            diskMtimeNs?.let { put("diskMtimeNs", it) }
            backupFile?.let { put("backupFile", it) }
            put("line", line)
            put("colUtf16", colUtf16)
            put("topLine", topLine)
            wordWrap?.let { put("wordWrap", it) }
        }

        private fun <T> JSONArray?.orEmptyList(read: JSONArray.(Int) -> T): List<T> =
            if (this == null) emptyList() else (0 until length()).map { read(it) }

        private fun JSONObject.longOrNull(key: String): Long? = if (has(key)) getLong(key) else null
        private fun JSONObject.stringOrNull(key: String): String? = if (has(key)) getString(key) else null
    }
}
