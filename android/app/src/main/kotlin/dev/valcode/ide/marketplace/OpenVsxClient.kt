package dev.valcode.ide.marketplace

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class MarketplaceExtension(
    val id: String,
    val namespace: String,
    val name: String,
    val displayName: String,
    val description: String,
    val version: String,
    val downloadCount: Long,
    val averageRating: Double?,
    val verified: Boolean,
    val downloadUrl: String,
    val iconUrl: String? = null,
    /** Fecha ISO de esta versión. */
    val updatedAt: String = "",
    val downloadSize: Long? = null,
    val readmeUrl: String? = null,
    val changelogUrl: String? = null,
) {
    /** Los archivos de dentro del paquete, sin tener que bajarlo. */
    val filesUrl: String get() = "https://open-vsx.org/vscode/unpkg/$namespace/$name/$version/extension/"
}

/**
 * Cliente ligero y 100% nativo (HTTP + JSONObject) para el registro abierto Open VSX (`open-vsx.org`).
 * Solo realiza red bajo demanda del usuario; cero telemetría o sondeo en segundo plano.
 */
object OpenVsxClient {
    private const val BASE_URL = "https://open-vsx.org/api"
    private const val MAX_VSIX_BYTES = 25 * 1024 * 1024
    private const val MAX_TEXT_BYTES = 4 * 1024 * 1024
    private const val USER_AGENT = "ValCode/0.1.0 (Android)"

    fun search(
        query: String,
        category: String? = null,
        size: Int = 25,
    ): List<MarketplaceExtension> {
        val encodedQ = URLEncoder.encode(query.trim(), Charsets.UTF_8.name())
        val catParam = category?.takeIf { it.isNotBlank() }?.let {
            "&category=${URLEncoder.encode(it, Charsets.UTF_8.name())}"
        }.orEmpty()
        // Con palabras manda el parecido; si no, lo más bajado.
        val order = if (query.isBlank()) "downloadCount" else "relevance"
        val url = "$BASE_URL/-/search?query=$encodedQ&size=${size.coerceIn(1, 50)}&sortBy=$order&sortOrder=desc$catParam"

        return parseSearchJson(getText(url))
    }

    /** La ficha de una extensión: lo mismo que da la búsqueda y además dónde está su README. */
    fun find(id: String): MarketplaceExtension {
        val (namespace, name) = id.split('.', limit = 2).map { URLEncoder.encode(it, Charsets.UTF_8.name()) }
        return parseExtension(JSONObject(getText("$BASE_URL/$namespace/$name")))
            ?: throw IOException("Open VSX no tiene descarga de $id")
    }

    fun getText(url: String): String = getBytes(url, MAX_TEXT_BYTES).toString(Charsets.UTF_8)

    /** Baja [url] a memoria; falla si pasa de [maxBytes]. */
    fun getBytes(url: String, maxBytes: Int): ByteArray {
        if (!url.startsWith("https://")) throw SecurityException("Solo se permiten direcciones HTTPS")
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 12_000
            setRequestProperty("User-Agent", USER_AGENT)
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("${conn.url.host} respondió HTTP $code")
            return conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > maxBytes) throw IOException("La respuesta de ${conn.url.host} es demasiado grande")
                }
                out.toByteArray()
            }
        } finally {
            conn.disconnect()
        }
    }

    fun parseSearchJson(rawJson: String): List<MarketplaceExtension> {
        val root = JSONObject(rawJson)
        val arr = root.optJSONArray("extensions") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::parseExtension) }
    }

    private fun parseExtension(obj: JSONObject): MarketplaceExtension? {
        val namespace = obj.optString("namespace").trim()
        val name = obj.optString("name").trim()
        if (namespace.isEmpty() || name.isEmpty()) return null
        val files = obj.optJSONObject("files")
        fun file(key: String) = files?.optString(key)?.takeIf { it.startsWith("https://") }
        return MarketplaceExtension(
            id = "$namespace.$name",
            namespace = namespace,
            name = name,
            displayName = obj.optString("displayName").ifBlank { name },
            description = obj.optString("description").trim(),
            version = obj.optString("version", "0.0.0"),
            downloadCount = obj.optLong("downloadCount", 0L),
            averageRating = obj.optDouble("averageRating").takeUnless { it.isNaN() },
            verified = obj.optBoolean("verified", false),
            downloadUrl = file("download") ?: obj.optString("downloadUrl").takeIf { it.startsWith("https://") } ?: return null,
            iconUrl = file("icon"),
            updatedAt = obj.optString("timestamp"),
            downloadSize = obj.optJSONObject("downloadSizes")?.let { sizes ->
                sizes.keys().asSequence().firstOrNull()?.let { sizes.optLong(it) }?.takeIf { it > 0 }
            },
            readmeUrl = file("readme"),
            changelogUrl = file("changelog"),
        )
    }

    fun downloadVsix(downloadUrl: String, destFile: File) {
        var currentUrl = downloadUrl
        var redirects = 0
        while (redirects <= 3) {
            if (!currentUrl.startsWith("https://")) {
                throw SecurityException("Solo se permiten descargas HTTPS para paquetes .vsix")
            }
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                // Llenaría la caché de iconos y capturas con algo que se baja una vez.
                useCaches = false
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 20_000
                setRequestProperty("User-Agent", USER_AGENT)
            }
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location")
                        ?: throw IOException("Redirección HTTP $code sin cabecera Location")
                    currentUrl = URL(URL(currentUrl), location).toString()
                    redirects++
                    continue
                }
                if (code !in 200..299) {
                    throw IOException("Error descargando .vsix (HTTP $code)")
                }
                val declaredLen = conn.contentLengthLong
                if (declaredLen > MAX_VSIX_BYTES) {
                    throw IOException("El paquete .vsix supera el límite máximo de 25 MiB")
                }

                destFile.parentFile?.mkdirs()
                BufferedInputStream(conn.inputStream).use { input ->
                    FileOutputStream(destFile).use { output ->
                        val buf = ByteArray(16 * 1024)
                        var total = 0
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > MAX_VSIX_BYTES) {
                                throw IOException("La descarga excedió el límite de seguridad de 25 MiB")
                            }
                            output.write(buf, 0, n)
                        }
                    }
                }
                return
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("Demasiadas redirecciones descargando .vsix")
    }
}
