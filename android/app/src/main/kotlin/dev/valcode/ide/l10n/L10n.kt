package dev.valcode.ide.l10n

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Textos de la interfaz en otros idiomas. El código los lleva en español; la tabla de los demás la
 * trae el núcleo de `l10n/<idioma>.json`, la misma que usan los mensajes que vienen de Rust.
 */
object L10n {
    /** `valcode.displayLanguage` cuando no se eligió ninguno: el del dispositivo. */
    const val AUTO = "auto"

    /** El idioma en uso. Al cambiarlo se vuelve a pintar lo que esté a la vista. */
    var language by mutableStateOf("es")
        private set

    /** Vacía si se usa el idioma del código. */
    @Volatile
    internal var texts: Map<String, String> = emptyMap()
        private set

    fun use(language: String, texts: Map<String, String>) {
        this.texts = texts
        this.language = language
    }
}

private val PLACE = Regex("""\{(\d)\}""")

/**
 * [text] en el idioma en uso. Los huecos `{0}`, `{1}`… son los [args]. Lo que vaya detrás de `##` no se
 * enseña: distingue dos usos de una palabra que en otro idioma son dos palabras.
 */
fun t(text: String, vararg args: Any?): String {
    L10n.language // Quien enseñe este texto se vuelve a pintar si cambia.
    val shown = L10n.texts[text] ?: text.substringBefore("##")
    if (args.isEmpty()) return shown
    return PLACE.replace(shown) { hole -> args.getOrElse(hole.groupValues[1].toInt()) { hole.value }.toString() }
}

/** Marca un texto fijo que se traducirá con [t] al enseñarlo. */
fun tLater(text: String): String = text
