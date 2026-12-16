package dev.valcode.ide.marketplace

import org.json.JSONObject
import java.io.BufferedInputStream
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
)

/**
 * Cliente ligero y 100% nativo (HTTP + JSONObject) para el registro abierto Open VSX (`open-vsx.org`).
 * Solo realiza red bajo demanda del usuario; cero telemetría o sondeo en segundo plano.
 */
object OpenVsxClient {
    private const val BASE_URL = "https://open-vsx.org/api"
    private const val MAX_VSIX_BYTES = 25 * 1024 * 1024

    fun search(
        query: String,
        category: String? = null,
        size: Int = 25,
    ): List<MarketplaceExtension> {
        val encodedQ = URLEncoder.encode(query.trim(), Charsets.UTF_8.name())
        val catParam = category?.takeIf { it.isNotBlank() }?.let {
            "&category=${URLEncoder.encode(it, Charsets.UTF_8.name())}"
        }.orEmpty()
        val url = "$BASE_URL/-/search?query=$encodedQ&size=${size.coerceIn(1, 50)}&sortBy=downloadCount&sortOrder=desc$catParam"

        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 12_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "ValCode/0.1.0 (Android)")
        }

        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("Open VSX respondió HTTP $code")
            }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            return parseSearchJson(body)
        } finally {
            conn.disconnect()
        }
    }

    fun parseSearchJson(rawJson: String): List<MarketplaceExtension> {
        val root = JSONObject(rawJson)
        val arr = root.optJSONArray("extensions") ?: return emptyList()
        val out = ArrayList<MarketplaceExtension>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val namespace = obj.optString("namespace").trim()
            val name = obj.optString("name").trim()
            if (namespace.isEmpty() || name.isEmpty()) continue

            val filesObj = obj.optJSONObject("files")
            val downloadUrl = filesObj?.optString("download")?.takeIf { it.startsWith("https://") }
                ?: obj.optString("downloadUrl").takeIf { it.startsWith("https://") }
                ?: continue

            val displayName = obj.optString("displayName").takeIf { it.isNotBlank() } ?: name
            val rating = if (obj.has("averageRating") && !obj.isNull("averageRating")) {
                obj.optDouble("averageRating")
            } else {
                null
            }

            out.add(
                MarketplaceExtension(
                    id = "$namespace.$name",
                    namespace = namespace,
                    name = name,
                    displayName = displayName,
                    description = obj.optString("description").trim(),
                    version = obj.optString("version", "0.0.0"),
                    downloadCount = obj.optLong("downloadCount", 0L),
                    averageRating = rating,
                    verified = obj.optBoolean("verified", false),
                    downloadUrl = downloadUrl,
                ),
            )
        }
        return out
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
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 20_000
                setRequestProperty("User-Agent", "ValCode/0.1.0 (Android)")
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
