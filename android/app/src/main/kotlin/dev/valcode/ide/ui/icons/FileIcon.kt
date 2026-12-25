package dev.valcode.ide.ui.icons

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.valcode.ide.R
import dev.valcode.ide.bridge.CoreFileIcon
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.l10n.t
import dev.valcode.ide.theme.CodiconGlyph
import dev.valcode.ide.theme.Codicons
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.theme.ValCodeThemeTokens

private val SetiFontFamily = FontFamily(Font(R.font.seti))

/** VS Code dibuja la fuente de Seti a 19,5 px dentro de un hueco de 16. */
private const val SETI_GLYPH_SCALE = 1.22f

/** El tema de iconos activo. Cambia de instancia cuando cambian los iconos, para que se redibujen. */
class FileIcons(private val coreClient: ValCodeCoreClient) {
    /** Seti no dibuja carpetas: solo la flecha. Otros temas sí. */
    val hasFolders: Boolean by lazy { of("", isDir = true) != null }

    fun of(name: String, isDir: Boolean = false, isExpanded: Boolean = false, languageId: String = ""): CoreFileIcon? =
        coreClient.resolveFileIcon(name, isDir, isExpanded, languageId)
}

val LocalFileIcons = staticCompositionLocalOf<FileIcons> { error(t("Falta el tema de iconos")) }

@Composable
fun ProvideFileIcons(
    coreClient: ValCodeCoreClient,
    iconTheme: String,
    installedThemes: List<String>,
    content: @Composable () -> Unit,
) {
    // Seti tiene otros tonos para los temas claros.
    val isDark = ValCodeTheme.colors.isDark
    val icons = remember(coreClient, iconTheme, installedThemes, isDark) { FileIcons(coreClient) }
    CompositionLocalProvider(LocalFileIcons provides icons, content = content)
}

/** Icono de un archivo o carpeta según el tema de iconos; vacío si el tema no trae ninguno para él. */
@Composable
fun FileIcon(
    name: String,
    modifier: Modifier = Modifier,
    isDir: Boolean = false,
    isExpanded: Boolean = false,
    /** Vacío: se deduce del nombre. */
    languageId: String = "",
    size: Dp = 16.dp,
) {
    val icons = LocalFileIcons.current
    val icon = remember(icons, name, isDir, isExpanded, languageId) { icons.of(name, isDir, isExpanded, languageId) }
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        when (icon) {
            is CoreFileIcon.Seti -> Text(
                text = icon.glyph,
                fontFamily = SetiFontFamily,
                fontSize = with(LocalDensity.current) { (size * SETI_GLYPH_SCALE).toSp() },
                color = Color(icon.argb),
                softWrap = false,
                modifier = Modifier.wrapContentSize(unbounded = true),
            )
            is CoreFileIcon.Image -> remember(icon.path) { SvgIconCache.loadOrNull(icon.path) }?.let {
                Image(bitmap = it, contentDescription = null, modifier = Modifier.size(size))
            }
            null -> Unit
        }
    }
}

/** Icono, nombre y, más apagada, la carpeta: así lista VS Code los archivos fuera del árbol. */
@Composable
fun FileNameAndFolder(relPath: String, modifier: Modifier = Modifier) {
    val colors = ValCodeTheme.colors
    val name = relPath.substringAfterLast('/')
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        FileIcon(name)
        Spacer(Modifier.width(6.dp))
        Text(name, color = colors.sideBarFg, fontSize = 13.sp, maxLines = 1)
        Spacer(Modifier.width(6.dp))
        Text(
            text = relPath.substringBeforeLast('/', ""),
            color = colors.tabInactiveFg,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/** Nombre de un tema de iconos; los de fábrica no traen el suyo. */
fun iconThemeLabel(id: String): String = when (id) {
    "vs-seti" -> "Seti (Visual Studio Code)"
    "none" -> t("Ninguno")
    else -> id
}

/** Icono de un símbolo del código. [icon] es el nombre que le da VS Code, como `symbol-method`. */
@Composable
fun SymbolIcon(icon: String) {
    val (glyph, tint) = symbolGlyph(icon, ValCodeTheme.colors)
    CodiconGlyph(glyph, tint, size = 16.sp)
}

/** Los dibujos y colores que VS Code da a cada clase de símbolo. */
fun symbolGlyph(icon: String, colors: ValCodeThemeTokens): Pair<String, Color> = when (icon) {
    "symbol-method", "symbol-function", "symbol-constructor" -> Codicons.SYMBOL_METHOD to colors.symbolFunctionFg
    "symbol-field" -> Codicons.SYMBOL_FIELD to colors.symbolTypeFg
    "symbol-variable" -> Codicons.SYMBOL_VARIABLE to colors.symbolTypeFg
    "symbol-class" -> Codicons.SYMBOL_CLASS to colors.symbolClassFg
    "symbol-interface" -> Codicons.SYMBOL_INTERFACE to colors.symbolTypeFg
    "symbol-module", "symbol-namespace", "symbol-package" -> Codicons.SYMBOL_NAMESPACE to colors.sideBarFg
    "symbol-property" -> Codicons.SYMBOL_PROPERTY to colors.sideBarFg
    "symbol-unit" -> Codicons.SYMBOL_RULER to colors.sideBarFg
    "symbol-value" -> Codicons.SYMBOL_ENUM to colors.sideBarFg
    "symbol-enum" -> Codicons.SYMBOL_ENUM to colors.symbolClassFg
    "symbol-keyword" -> Codicons.SYMBOL_KEYWORD to colors.sideBarFg
    "symbol-snippet" -> Codicons.SYMBOL_SNIPPET to colors.sideBarFg
    "symbol-color" -> Codicons.SYMBOL_COLOR to colors.sideBarFg
    "symbol-file" -> Codicons.SYMBOL_FILE to colors.sideBarFg
    "symbol-reference" -> Codicons.GO_TO_FILE to colors.sideBarFg
    "symbol-folder" -> Codicons.FOLDER to colors.sideBarFg
    "symbol-enum-member" -> Codicons.SYMBOL_ENUM_MEMBER to colors.symbolTypeFg
    "symbol-constant" -> Codicons.SYMBOL_CONSTANT to colors.sideBarFg
    "symbol-structure" -> Codicons.SYMBOL_STRUCTURE to colors.sideBarFg
    "symbol-array" -> Codicons.SYMBOL_ARRAY to colors.sideBarFg
    "symbol-object" -> Codicons.SYMBOL_NAMESPACE to colors.sideBarFg
    "symbol-boolean", "symbol-null" -> Codicons.SYMBOL_BOOLEAN to colors.sideBarFg
    "symbol-number" -> Codicons.SYMBOL_NUMERIC to colors.sideBarFg
    "symbol-key" -> Codicons.SYMBOL_KEYWORD to colors.sideBarFg
    "symbol-event" -> Codicons.SYMBOL_EVENT to colors.symbolClassFg
    "symbol-operator" -> Codicons.SYMBOL_OPERATOR to colors.sideBarFg
    "symbol-type-parameter" -> Codicons.SYMBOL_PARAMETER to colors.sideBarFg
    else -> Codicons.SYMBOL_STRING to colors.sideBarFg
}
