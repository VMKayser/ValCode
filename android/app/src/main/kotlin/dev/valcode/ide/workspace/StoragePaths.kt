package dev.valcode.ide.workspace

import dev.valcode.ide.session.TERMUX_DATA_PREFIX

private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
private const val DOWNLOADS_AUTHORITY = "com.android.providers.downloads.documents"
private const val TERMUX_AUTHORITY = "com.termux.documents"

/**
 * Ruta real de lo elegido en el selector de Android, o null si no la tiene (Drive, correo…).
 * ValCode trabaja con rutas: git, la búsqueda y las terminales no entienden `content://`.
 */
fun documentRealPath(authority: String?, documentId: String, primaryRoot: String): String? {
    val path = when (authority) {
        EXTERNAL_STORAGE_AUTHORITY -> {
            val volume = documentId.substringBefore(':', missingDelimiterValue = "")
            val base = when {
                volume.isEmpty() || '/' in volume -> return null
                volume == "primary" -> primaryRoot
                volume == "home" -> "$primaryRoot/Documents"
                else -> "/storage/$volume"
            }
            val relative = documentId.substringAfter(':').trim('/')
            if (relative.isEmpty()) base else "$base/$relative"
        }
        DOWNLOADS_AUTHORITY -> when {
            documentId == "downloads" -> "$primaryRoot/Download"
            documentId.startsWith("raw:/") -> documentId.removePrefix("raw:")
            else -> return null
        }
        TERMUX_AUTHORITY -> documentId.takeIf { it.startsWith(TERMUX_DATA_PREFIX) } ?: return null
        else -> return null
    }
    return path.takeIf { candidate -> candidate.split('/').none { it == ".." } }
}
