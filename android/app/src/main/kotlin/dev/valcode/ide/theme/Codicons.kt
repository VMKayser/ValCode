package dev.valcode.ide.theme

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import dev.valcode.ide.R

val CodiconFontFamily = FontFamily(Font(R.font.codicon))

/**
 * Unicode codepoints extracted directly from `@vscode/codicons@0.0.46-24` (`codicon.css`).
 */
object Codicons {
    const val FILES = "\uEAF0"
    const val SEARCH = "\uEA6D"
    const val SOURCE_CONTROL = "\uEA68"
    const val DEBUG_ALT = "\uEB91"
    const val EXTENSIONS = "\uEAE6"
    const val SETTINGS_GEAR = "\uEB51"
    const val TERMINAL = "\uEA85"
    const val REMOTE = "\uEB3A"
    const val SPLIT_HORIZONTAL = "\uEB56"
    const val CHEVRON_RIGHT = "\uEAB6"
    const val CHEVRON_LEFT = "\uEAB5"
    const val LIGHTBULB = "\uEA61"
    const val CHEVRON_DOWN = "\uEAB4"
    const val CLOSE = "\uEA76"
    const val BELL = "\uEAA2"
    const val COLOR_MODE = "\uEAC6"
    const val MENU = "\uEB94"
    const val ARROW_LEFT = "\uEA9B"
    const val ARROW_RIGHT = "\uEA9C"
    const val ARROW_UP = "\uEAA1"
    const val ARROW_DOWN = "\uEA9A"
    const val CASE_SENSITIVE = "\uEAB1"
    const val WHOLE_WORD = "\uEB7E"
    const val REGEX = "\uEB38"
    const val REPLACE = "\uEB3D"
    const val REPLACE_ALL = "\uEB3C"
    const val LAYOUT_SIDEBAR_LEFT = "\uEBF3"
    const val LAYOUT_PANEL = "\uEBF2"
    const val ERROR = "\uEA87"
    const val WARNING = "\uEA6C"
    const val GIT_BRANCH = "\uEC6F"
    const val CHECK = "\uEAB2"
    const val ELLIPSIS = "\uEA7C"
    const val CIRCLE_FILLED = "\uEA71"
    const val SETTINGS = "\uEB52"
    const val GO_TO_FILE = "\uEA94"
    const val OPEN_PREVIEW = "\uEB28"
    const val PREVIEW = "\uEB2F"
    const val SYMBOL_METHOD = "\uEA8C"
    const val SYMBOL_CLASS = "\uEB5B"
    const val SYMBOL_ENUM = "\uEA95"
    const val SYMBOL_INTERFACE = "\uEB61"
    const val SYMBOL_NAMESPACE = "\uEA8B"
    const val SYMBOL_STRUCTURE = "\uEA91"
    const val SYMBOL_VARIABLE = "\uEA88"
    const val SYMBOL_FIELD = "\uEB5F"
    const val SYMBOL_PROPERTY = "\uEB65"
    const val SYMBOL_CONSTANT = "\uEB5D"
    const val SYMBOL_ENUM_MEMBER = "\uEB5E"
    const val SYMBOL_EVENT = "\uEA86"
    const val SYMBOL_KEYWORD = "\uEB62"
    const val SYMBOL_OPERATOR = "\uEB64"
    const val SYMBOL_PARAMETER = "\uEA92"
    const val SYMBOL_SNIPPET = "\uEB66"
    const val SYMBOL_STRING = "\uEB8D"
    const val SYMBOL_RULER = "\uEA96"
    const val SYMBOL_COLOR = "\uEB5C"
    const val SYMBOL_FILE = "\uEB60"
    const val SYMBOL_ARRAY = "\uEA8A"
    const val SYMBOL_BOOLEAN = "\uEA8F"
    const val SYMBOL_NUMERIC = "\uEA90"
    const val FOLDER = "\uEA83"
    const val NEW_FILE = "\uEA7F"
    const val NEW_FOLDER = "\uEA80"
    const val REFRESH = "\uEB37"
    const val COLLAPSE_ALL = "\uEAC5"
    const val FILTER = "\uEAF1"
    const val INFO = "\uEA74"
    const val CLOUD_DOWNLOAD = "\uEAC2"
    const val STAR_FULL = "\uEB59"
    const val STAR_HALF = "\uEB5A"
    const val STAR_EMPTY = "\uEA6A"
    const val VERIFIED = "\uEBE9"
    const val ADD = "\uEA60"
    const val TRASH = "\uEA81"
    const val TERMINAL_BASH = "\uEBCA"
    const val KEYBOARD = "\uEA65"
    const val PASTE = "\uEAC0"
    const val COPY = "\uEBCC"
    const val DISCARD = "\uEAE2"
    const val REMOVE = "\uEB3B"
    const val SYNC = "\uEA77"
    const val CLOUD_UPLOAD = "\uEAC3"
    const val DIFF = "\uEAE1"
}

@Composable
fun CodiconGlyph(
    glyph: String,
    tint: Color,
    modifier: Modifier = Modifier,
    size: TextUnit = 16.sp,
) {
    Text(
        text = glyph,
        fontFamily = CodiconFontFamily,
        fontSize = size,
        color = tint,
        modifier = modifier,
    )
}
