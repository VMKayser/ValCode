package dev.valcode.ide.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import dev.valcode.ide.R
import dev.valcode.ide.bridge.CoreSliderColors
import dev.valcode.ide.bridge.CoreTheme

val JetBrainsMonoFamily = FontFamily(
    Font(R.font.jetbrains_mono_regular, FontWeight.Normal, FontStyle.Normal),
    Font(R.font.jetbrains_mono_bold, FontWeight.Bold, FontStyle.Normal),
    Font(R.font.jetbrains_mono_italic, FontWeight.Normal, FontStyle.Italic),
)

/** El control de una barra: quieto, con el ratón encima y al arrastrarlo. */
data class SliderColors(val idle: Color, val hovered: Color, val dragged: Color) {
    companion object {
        fun from(colors: CoreSliderColors) = SliderColors(Color(colors.idle.toInt()), Color(colors.hovered.toInt()), Color(colors.dragged.toInt()))
    }
}

/**
 * Complete VS Code Workbench + Editor color tokens resolved by Rust (Rule R-09).
 * UI composables must read exclusively from `ValCodeTheme.colors` with zero hardcoded hex literals.
 */
@Immutable
data class ValCodeThemeTokens(
    val name: String,
    val isDark: Boolean,
    val titleBarBg: Color,
    val titleBarFg: Color,
    val titleBarBorder: Color,
    val activityBarBg: Color,
    val activityBarFg: Color,
    val activityBarInactiveFg: Color,
    val activityBarBorder: Color,
    val activityBarActiveBorder: Color,
    val activityBarBadgeBg: Color,
    val activityBarBadgeFg: Color,
    val sideBarBg: Color,
    val sideBarFg: Color,
    val sideBarBorder: Color,
    val sideBarTitleFg: Color,
    val editorBg: Color,
    val editorFg: Color,
    val editorLineHighlightBg: Color,
    val editorSelectionBg: Color,
    val editorCursorFg: Color,
    val editorLineNumberFg: Color,
    val editorLineNumberActiveFg: Color,
    val editorGutterAddedBg: Color,
    val editorGutterModifiedBg: Color,
    val editorGutterDeletedBg: Color,
    val tabsBg: Color,
    val tabsBorder: Color,
    val tabActiveBg: Color,
    val tabActiveFg: Color,
    val tabInactiveBg: Color,
    val tabInactiveFg: Color,
    val tabBorder: Color,
    val tabActiveBorderTop: Color,
    val breadcrumbBg: Color,
    val breadcrumbFg: Color,
    val panelBg: Color,
    val panelBorder: Color,
    val terminalBg: Color,
    val terminalCursorBg: Color,
    val terminalCursorFg: Color,
    val terminal: TerminalPalette,
    val panelTitleActiveBorder: Color,
    val panelTitleActiveFg: Color,
    val panelTitleInactiveFg: Color,
    val statusBarBg: Color,
    val statusBarFg: Color,
    val statusBarBorder: Color,
    val statusBarRemoteBg: Color,
    val statusBarRemoteFg: Color,
    val listHoverBg: Color,
    val listActiveSelectionBg: Color,
    val listActiveSelectionFg: Color,
    val listInactiveSelectionBg: Color,
    val treeIndentGuideFg: Color,
    val inputBg: Color,
    val inputFg: Color,
    val inputBorder: Color,
    val focusBorder: Color,
    val errorFg: Color,
    val warningFg: Color,
    val gitAddedFg: Color,
    val gitModifiedFg: Color,
    val gitDeletedFg: Color,
    val gitUntrackedFg: Color,
    val gitIgnoredFg: Color,
    val diffInsertedLineBg: Color,
    val diffRemovedLineBg: Color,
    val diffInsertedTextBg: Color,
    val diffRemovedTextBg: Color,
    val diffDiagonalFill: Color,
    val quickInputBg: Color,
    val listHighlightFg: Color,
    val textLinkFg: Color,

    /** Separadores y bordes de menús, cuadros y páginas. */
    val widgetBorder: Color,
    val snippetStopBg: Color,
    val symbolFunctionFg: Color,
    val symbolClassFg: Color,
    val symbolTypeFg: Color,
    val buttonBg: Color,
    val buttonFg: Color,
    /** Transparente si el botón no lleva borde. */
    val buttonBorder: Color,
    val progressBarBg: Color,
    val overviewRulerBorder: Color,
    val scrollbarSlider: SliderColors,
    val minimapSlider: SliderColors,
    val isHighContrast: Boolean,
    /** Los bordes de un tema de alto contraste: el de cada parte y el de lo elegido. */
    val contrastBorder: Color,
    val contrastActiveBorder: Color,
    /** Transparente si basta con el fondo. */
    val editorLineHighlightBorder: Color,
    /** Transparente si lo seleccionado conserva sus colores. */
    val editorSelectionFg: Color,
) {
    companion object {
        fun fromCoreTheme(t: CoreTheme): ValCodeThemeTokens = ValCodeThemeTokens(
            name = t.name,
            isDark = t.isDark,
            titleBarBg = Color(t.titleBarBg.toInt()),
            titleBarFg = Color(t.titleBarFg.toInt()),
            titleBarBorder = Color(t.titleBarBorder.toInt()),
            activityBarBg = Color(t.activityBarBg.toInt()),
            activityBarFg = Color(t.activityBarFg.toInt()),
            activityBarInactiveFg = Color(t.activityBarInactiveFg.toInt()),
            activityBarBorder = Color(t.activityBarBorder.toInt()),
            activityBarActiveBorder = Color(t.activityBarActiveBorder.toInt()),
            activityBarBadgeBg = Color(t.activityBarBadgeBg.toInt()),
            activityBarBadgeFg = Color(t.activityBarBadgeFg.toInt()),
            sideBarBg = Color(t.sideBarBg.toInt()),
            sideBarFg = Color(t.sideBarFg.toInt()),
            sideBarBorder = Color(t.sideBarBorder.toInt()),
            sideBarTitleFg = Color(t.sideBarTitleFg.toInt()),
            editorBg = Color(t.editorBg.toInt()),
            editorFg = Color(t.editorFg.toInt()),
            editorLineHighlightBg = Color(t.editorLineHighlightBg.toInt()),
            editorSelectionBg = Color(t.editorSelectionBg.toInt()),
            editorCursorFg = Color(t.editorCursorFg.toInt()),
            editorLineNumberFg = Color(t.editorLineNumberFg.toInt()),
            editorLineNumberActiveFg = Color(t.editorLineNumberActiveFg.toInt()),
            editorGutterAddedBg = Color(t.editorGutterAddedBg.toInt()),
            editorGutterModifiedBg = Color(t.editorGutterModifiedBg.toInt()),
            editorGutterDeletedBg = Color(t.editorGutterDeletedBg.toInt()),
            tabsBg = Color(t.tabsBg.toInt()),
            tabsBorder = Color(t.tabsBorder.toInt()),
            tabActiveBg = Color(t.tabActiveBg.toInt()),
            tabActiveFg = Color(t.tabActiveFg.toInt()),
            tabInactiveBg = Color(t.tabInactiveBg.toInt()),
            tabInactiveFg = Color(t.tabInactiveFg.toInt()),
            tabBorder = Color(t.tabBorder.toInt()),
            tabActiveBorderTop = Color(t.tabActiveBorderTop.toInt()),
            breadcrumbBg = Color(t.breadcrumbBg.toInt()),
            breadcrumbFg = Color(t.breadcrumbFg.toInt()),
            panelBg = Color(t.panelBg.toInt()),
            panelBorder = Color(t.panelBorder.toInt()),
            terminalBg = Color(t.terminalBg.toInt()),
            terminalCursorBg = Color(t.terminalCursorBg.toInt()),
            terminalCursorFg = Color(t.terminalCursorFg.toInt()),
            terminal = TerminalPalette(t.terminalAnsi.map { it.toInt() }, t.terminalFg.toInt(), t.terminalBg.toInt()),
            panelTitleActiveBorder = Color(t.panelTitleActiveBorder.toInt()),
            panelTitleActiveFg = Color(t.panelTitleActiveFg.toInt()),
            panelTitleInactiveFg = Color(t.panelTitleInactiveFg.toInt()),
            statusBarBg = Color(t.statusBarBg.toInt()),
            statusBarFg = Color(t.statusBarFg.toInt()),
            statusBarBorder = Color(t.statusBarBorder.toInt()),
            statusBarRemoteBg = Color(t.statusBarRemoteBg.toInt()),
            statusBarRemoteFg = Color(t.statusBarRemoteFg.toInt()),
            listHoverBg = Color(t.listHoverBg.toInt()),
            listActiveSelectionBg = Color(t.listActiveSelectionBg.toInt()),
            listActiveSelectionFg = Color(t.listActiveSelectionFg.toInt()),
            listInactiveSelectionBg = Color(t.listInactiveSelectionBg.toInt()),
            treeIndentGuideFg = Color(t.treeIndentGuideFg.toInt()),
            inputBg = Color(t.inputBg.toInt()),
            inputFg = Color(t.inputFg.toInt()),
            inputBorder = Color(t.inputBorder.toInt()),
            focusBorder = Color(t.focusBorder.toInt()),
            errorFg = Color(t.errorFg.toInt()),
            warningFg = Color(t.warningFg.toInt()),
            gitAddedFg = Color(t.gitAddedFg.toInt()),
            gitModifiedFg = Color(t.gitModifiedFg.toInt()),
            gitDeletedFg = Color(t.gitDeletedFg.toInt()),
            gitUntrackedFg = Color(t.gitUntrackedFg.toInt()),
            gitIgnoredFg = Color(t.gitIgnoredFg.toInt()),
            diffInsertedLineBg = Color(t.diffInsertedLineBg.toInt()),
            diffRemovedLineBg = Color(t.diffRemovedLineBg.toInt()),
            diffInsertedTextBg = Color(t.diffInsertedTextBg.toInt()),
            diffRemovedTextBg = Color(t.diffRemovedTextBg.toInt()),
            diffDiagonalFill = Color(t.diffDiagonalFill.toInt()),
            quickInputBg = Color(t.quickInputBg.toInt()),
            listHighlightFg = Color(t.listHighlightFg.toInt()),
            textLinkFg = Color(t.textLinkFg.toInt()),
            widgetBorder = Color(t.widgetBorder.toInt()),
            snippetStopBg = Color(t.snippetStopBg.toInt()),
            symbolFunctionFg = Color(t.symbolFunctionFg.toInt()),
            symbolClassFg = Color(t.symbolClassFg.toInt()),
            symbolTypeFg = Color(t.symbolTypeFg.toInt()),
            buttonBg = Color(t.buttonBg.toInt()),
            buttonFg = Color(t.buttonFg.toInt()),
            isHighContrast = t.isHighContrast,
            overviewRulerBorder = Color(t.overviewRulerBorder.toInt()),
            scrollbarSlider = SliderColors.from(t.scrollbarSlider),
            minimapSlider = SliderColors.from(t.minimapSlider),
            buttonBorder = Color(t.buttonBorder.toInt()),
            progressBarBg = Color(t.progressBarBg.toInt()),
            contrastBorder = Color(t.contrastBorder.toInt()),
            contrastActiveBorder = Color(t.contrastActiveBorder.toInt()),
            editorLineHighlightBorder = Color(t.editorLineHighlightBorder.toInt()),
            editorSelectionFg = Color(t.editorSelectionFg.toInt()),
        )
    }
}

val LocalValCodeTheme = staticCompositionLocalOf<ValCodeThemeTokens> {
    error("ValCodeThemeTokens must be provided via ValCodeTheme")
}

object ValCodeTheme {
    val colors: ValCodeThemeTokens
        @Composable
        get() = LocalValCodeTheme.current
}

@Composable
fun ValCodeTheme(
    tokens: ValCodeThemeTokens,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalValCodeTheme provides tokens) {
        content()
    }
}
