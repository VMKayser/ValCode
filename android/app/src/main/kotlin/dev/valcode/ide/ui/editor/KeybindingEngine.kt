package dev.valcode.ide.ui.editor

import android.view.KeyEvent
import dev.valcode.ide.bridge.CoreExtensionKeyAnswer
import dev.valcode.ide.l10n.t

/** Pure-Kotlin key stroke descriptor enabling JVM unit testing without Android framework mocks. */
data class KeyStroke(
    val keyCode: Int,
    val ctrl: Boolean = false,
    val shift: Boolean = false,
    val alt: Boolean = false,
    val meta: Boolean = false,
    /** Con `AltGr` se escribe `@` o `[`: no es un atajo con `Alt`. */
    val isTyping: Boolean = false,
) {
    /** Como las escriben las extensiones, `ctrl+shift+a`, o null si no es una tecla de atajo. */
    val written: String?
        get() {
            val key = keyName(keyCode).takeUnless { isTyping } ?: return null
            val modifiers = listOf("ctrl+" to ctrl, "shift+" to shift, "alt+" to alt, "meta+" to meta)
            return modifiers.filter { it.second }.joinToString("") { it.first } + key
        }
}

private fun keyName(keyCode: Int): String? = when (keyCode) {
    in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z -> ('a' + (keyCode - KeyEvent.KEYCODE_A)).toString()
    in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> ('0' + (keyCode - KeyEvent.KEYCODE_0)).toString()
    in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> "f${keyCode - KeyEvent.KEYCODE_F1 + 1}"
    in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> "numpad${keyCode - KeyEvent.KEYCODE_NUMPAD_0}"
    KeyEvent.KEYCODE_NUMPAD_ADD -> "numpad_add"
    KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> "numpad_subtract"
    KeyEvent.KEYCODE_NUMPAD_MULTIPLY -> "numpad_multiply"
    KeyEvent.KEYCODE_NUMPAD_DIVIDE -> "numpad_divide"
    KeyEvent.KEYCODE_NUMPAD_DOT -> "numpad_decimal"
    KeyEvent.KEYCODE_GRAVE -> "`"
    KeyEvent.KEYCODE_MINUS -> "-"
    KeyEvent.KEYCODE_EQUALS -> "="
    KeyEvent.KEYCODE_LEFT_BRACKET -> "["
    KeyEvent.KEYCODE_RIGHT_BRACKET -> "]"
    KeyEvent.KEYCODE_BACKSLASH -> "\\"
    KeyEvent.KEYCODE_SEMICOLON -> ";"
    KeyEvent.KEYCODE_APOSTROPHE -> "'"
    KeyEvent.KEYCODE_COMMA -> ","
    KeyEvent.KEYCODE_PERIOD -> "."
    KeyEvent.KEYCODE_SLASH -> "/"
    KeyEvent.KEYCODE_DPAD_LEFT -> "left"
    KeyEvent.KEYCODE_DPAD_UP -> "up"
    KeyEvent.KEYCODE_DPAD_RIGHT -> "right"
    KeyEvent.KEYCODE_DPAD_DOWN -> "down"
    KeyEvent.KEYCODE_PAGE_UP -> "pageup"
    KeyEvent.KEYCODE_PAGE_DOWN -> "pagedown"
    KeyEvent.KEYCODE_MOVE_HOME -> "home"
    KeyEvent.KEYCODE_MOVE_END -> "end"
    KeyEvent.KEYCODE_INSERT -> "insert"
    KeyEvent.KEYCODE_FORWARD_DEL -> "delete"
    KeyEvent.KEYCODE_DEL -> "backspace"
    KeyEvent.KEYCODE_TAB -> "tab"
    KeyEvent.KEYCODE_SPACE -> "space"
    KeyEvent.KEYCODE_ESCAPE -> "escape"
    KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> "enter"
    else -> null
}

fun KeyEvent.toStroke() = KeyStroke(
    keyCode = keyCode,
    ctrl = isCtrlPressed,
    shift = isShiftPressed,
    alt = isAltPressed,
    meta = isMetaPressed,
    isTyping = metaState and KeyEvent.META_ALT_RIGHT_ON != 0 && getUnicodeChar(metaState) != 0,
)

enum class KeyCommand {
    OPEN_FOLDER,
    SAVE,
    SAVE_AS,
    SAVE_ALL,
    NEW_UNTITLED_FILE,
    REOPEN_CLOSED_TAB,
    UNDO,
    REDO,
    COPY,
    CUT,
    PASTE,
    SELECT_ALL,
    SELECT_LINE,
    SELECT_NEXT_OCCURRENCE,
    SELECT_ALL_OCCURRENCES,
    ADD_CURSOR_ABOVE,
    ADD_CURSOR_BELOW,
    TOGGLE_COMMENT,
    TOGGLE_BLOCK_COMMENT,
    MOVE_LINE_UP,
    MOVE_LINE_DOWN,
    DUPLICATE_LINE_UP,
    DUPLICATE_LINE_DOWN,
    DELETE_LINE,
    INSERT_LINE_BELOW,
    INSERT_LINE_ABOVE,
    FIND,
    FIND_NEXT,
    FIND_PREVIOUS,
    REPLACE,
    QUICK_OPEN,
    COMMAND_PALETTE,
    GOTO_LINE,
    GOTO_SYMBOL,
    JUMP_TO_BRACKET,
    FOLD,
    UNFOLD,
    FOLD_ALL,
    UNFOLD_ALL,
    NAVIGATE_BACK,
    NAVIGATE_FORWARD,
    NEXT_PROBLEM,
    PREV_PROBLEM,
    TOGGLE_SIDEBAR,
    SHOW_EXPLORER,
    SHOW_SOURCE_CONTROL,
    SHOW_RUN_DEBUG,
    SHOW_EXTENSIONS,
    TOGGLE_PANEL,
    SHOW_PROBLEMS,
    SHOW_DEBUG_CONSOLE,
    NEW_TERMINAL,
    SPLIT_EDITOR,
    MARKDOWN_PREVIEW,
    MARKDOWN_PREVIEW_BESIDE,
    TOGGLE_ZEN_MODE,
    TOGGLE_WORD_WRAP,
    CLOSE_TAB,
    NEXT_TAB,
    PREV_TAB,
    INDENT,
    INDENT_LINE,
    OUTDENT,
    ZOOM_IN,
    ZOOM_OUT,
    ZOOM_RESET,
    OPEN_SETTINGS,
    OPEN_SETTINGS_JSON,
    CONFIGURE_SNIPPETS,
    OPEN_KEYBINDINGS,
    OPEN_THEME_PICKER,
    OPEN_ICON_THEME_PICKER,
    OPEN_ABOUT,
    OPEN_LICENSES,
    TOGGLE_TERMUX,
    CLOSE_ALL_TABS,
    GLOBAL_SEARCH,
    TRIGGER_COMPLETION,
    GOTO_DEFINITION,
    SHOW_HOVER,
    FORMAT_DOCUMENT,
    FIND_REFERENCES,
    RENAME_SYMBOL,
    QUICK_FIX,
    TRIGGER_PARAMETER_HINTS,
    CHANGE_LANGUAGE_MODE,
    CONFIGURE_DISPLAY_LANGUAGE,
    CHANGE_INDENTATION,
    ACCEPT_CURRENT_CHANGE,
    ACCEPT_INCOMING_CHANGE,
    ACCEPT_BOTH_CHANGES,
    ACCEPT_ALL_CURRENT,
    ACCEPT_ALL_INCOMING,
    ACCEPT_ALL_BOTH,
    NEXT_CONFLICT,
    PREV_CONFLICT,
    COMPARE_CONFLICTS,
    DEBUG_START_OR_CONTINUE,
    DEBUG_STOP,
    TOGGLE_BREAKPOINT,
    DEBUG_STEP_OVER,
    DEBUG_STEP_INTO,
    DEBUG_STEP_OUT,
}

data class ShortcutDescriptor(
    val category: String,
    val label: String,
    val shortcut: String,
    val command: KeyCommand,
)

object KeybindingCatalog {
    val all: List<ShortcutDescriptor> get() = listOf(
        ShortcutDescriptor(t("Archivo"), t("Nuevo archivo sin título"), "Ctrl+N", KeyCommand.NEW_UNTITLED_FILE),
        ShortcutDescriptor(t("Archivo"), t("Abrir archivo (Quick Open)"), "Ctrl+P", KeyCommand.QUICK_OPEN),
        ShortcutDescriptor(t("Archivo"), t("Abrir carpeta..."), "Ctrl+K Ctrl+O", KeyCommand.OPEN_FOLDER),
        ShortcutDescriptor(t("Archivo"), t("Guardar"), "Ctrl+S", KeyCommand.SAVE),
        ShortcutDescriptor(t("Archivo"), t("Guardar como..."), "Ctrl+Shift+S", KeyCommand.SAVE_AS),
        ShortcutDescriptor(t("Archivo"), t("Guardar todo"), "Ctrl+K S", KeyCommand.SAVE_ALL),
        ShortcutDescriptor(t("Archivo"), t("Reabrir pestaña cerrada"), "Ctrl+Shift+T", KeyCommand.REOPEN_CLOSED_TAB),
        ShortcutDescriptor(t("Archivo"), t("Cerrar pestaña"), "Ctrl+W", KeyCommand.CLOSE_TAB),
        ShortcutDescriptor(t("Archivo"), t("Cerrar todas las pestañas"), "Ctrl+K Ctrl+W", KeyCommand.CLOSE_ALL_TABS),
        ShortcutDescriptor(t("Archivo"), t("Abrir configuración"), "Ctrl+,", KeyCommand.OPEN_SETTINGS),

        ShortcutDescriptor(t("Editar"), t("Deshacer"), "Ctrl+Z", KeyCommand.UNDO),
        ShortcutDescriptor(t("Editar"), t("Rehacer"), "Ctrl+Y", KeyCommand.REDO),
        ShortcutDescriptor(t("Editar"), t("Cortar selección o línea"), "Ctrl+X", KeyCommand.CUT),
        ShortcutDescriptor(t("Editar"), t("Copiar selección o línea"), "Ctrl+C", KeyCommand.COPY),
        ShortcutDescriptor(t("Editar"), t("Pegar"), "Ctrl+V", KeyCommand.PASTE),
        ShortcutDescriptor(t("Editar"), t("Buscar en archivo"), "Ctrl+F", KeyCommand.FIND),
        ShortcutDescriptor(t("Editar"), t("Coincidencia siguiente"), "F3", KeyCommand.FIND_NEXT),
        ShortcutDescriptor(t("Editar"), t("Coincidencia anterior"), "Shift+F3", KeyCommand.FIND_PREVIOUS),
        ShortcutDescriptor(t("Editar"), t("Reemplazar en archivo"), "Ctrl+H", KeyCommand.REPLACE),
        ShortcutDescriptor(t("Editar"), t("Buscar en archivos"), "Ctrl+Shift+F", KeyCommand.GLOBAL_SEARCH),
        ShortcutDescriptor(t("Editar"), t("Alternar comentario de línea"), "Ctrl+/", KeyCommand.TOGGLE_COMMENT),
        ShortcutDescriptor(t("Editar"), t("Alternar comentario de bloque"), "Shift+Alt+A", KeyCommand.TOGGLE_BLOCK_COMMENT),
        ShortcutDescriptor(t("Editar"), t("Eliminar línea"), "Ctrl+Shift+K", KeyCommand.DELETE_LINE),
        ShortcutDescriptor(t("Editar"), t("Insertar línea debajo"), "Ctrl+Enter", KeyCommand.INSERT_LINE_BELOW),
        ShortcutDescriptor(t("Editar"), t("Insertar línea encima"), "Ctrl+Shift+Enter", KeyCommand.INSERT_LINE_ABOVE),
        ShortcutDescriptor(t("Editar"), t("Aplicar sangría a la línea"), "Ctrl+]", KeyCommand.INDENT_LINE),
        ShortcutDescriptor(t("Editar"), t("Quitar sangría a la línea"), "Ctrl+[", KeyCommand.OUTDENT),
        ShortcutDescriptor(t("Editar"), t("Formatear documento (LSP)"), "Alt+Shift+F", KeyCommand.FORMAT_DOCUMENT),

        ShortcutDescriptor(t("Editar"), t("Plegar bloque"), "Ctrl+Shift+[", KeyCommand.FOLD),
        ShortcutDescriptor(t("Editar"), t("Desplegar bloque"), "Ctrl+Shift+]", KeyCommand.UNFOLD),
        ShortcutDescriptor(t("Editar"), t("Plegar todo"), "Ctrl+K Ctrl+0", KeyCommand.FOLD_ALL),
        ShortcutDescriptor(t("Editar"), t("Desplegar todo"), "Ctrl+K Ctrl+J", KeyCommand.UNFOLD_ALL),

        ShortcutDescriptor(t("Selección"), t("Seleccionar todo"), "Ctrl+A", KeyCommand.SELECT_ALL),
        ShortcutDescriptor(t("Selección"), t("Expandir selección de línea"), "Ctrl+L", KeyCommand.SELECT_LINE),
        ShortcutDescriptor(t("Selección"), t("Añadir cursor encima"), "Ctrl+Alt+↑", KeyCommand.ADD_CURSOR_ABOVE),
        ShortcutDescriptor(t("Selección"), t("Añadir cursor debajo"), "Ctrl+Alt+↓", KeyCommand.ADD_CURSOR_BELOW),
        ShortcutDescriptor(t("Selección"), t("Añadir siguiente ocurrencia"), "Ctrl+D", KeyCommand.SELECT_NEXT_OCCURRENCE),
        ShortcutDescriptor(t("Selección"), t("Seleccionar todas las ocurrencias"), "Ctrl+Shift+L", KeyCommand.SELECT_ALL_OCCURRENCES),
        ShortcutDescriptor(t("Selección"), t("Mover línea hacia arriba"), "Alt+↑", KeyCommand.MOVE_LINE_UP),
        ShortcutDescriptor(t("Selección"), t("Mover línea hacia abajo"), "Alt+↓", KeyCommand.MOVE_LINE_DOWN),
        ShortcutDescriptor(t("Selección"), t("Duplicar línea hacia arriba"), "Shift+Alt+↑", KeyCommand.DUPLICATE_LINE_UP),
        ShortcutDescriptor(t("Selección"), t("Duplicar línea hacia abajo"), "Shift+Alt+↓", KeyCommand.DUPLICATE_LINE_DOWN),

        ShortcutDescriptor(t("Ver"), t("Paleta de comandos"), "Ctrl+Shift+P", KeyCommand.COMMAND_PALETTE),
        ShortcutDescriptor(t("Ver"), t("Alternar barra lateral"), "Ctrl+B", KeyCommand.TOGGLE_SIDEBAR),
        ShortcutDescriptor(t("Ver"), t("Alternar panel inferior"), "Ctrl+J", KeyCommand.TOGGLE_PANEL),
        ShortcutDescriptor(t("Ver"), t("Dividir editor"), "Ctrl+\\", KeyCommand.SPLIT_EDITOR),
        ShortcutDescriptor(t("Ver"), t("Vista previa de Markdown"), "Ctrl+Shift+V", KeyCommand.MARKDOWN_PREVIEW),
        ShortcutDescriptor(t("Ver"), t("Vista previa de Markdown en el lateral"), "Ctrl+K V", KeyCommand.MARKDOWN_PREVIEW_BESIDE),
        ShortcutDescriptor(t("Ver"), t("Explorador"), "Ctrl+Shift+E", KeyCommand.SHOW_EXPLORER),
        ShortcutDescriptor(t("Ver"), t("Control de código fuente (Git)"), "Ctrl+Shift+G", KeyCommand.SHOW_SOURCE_CONTROL),
        ShortcutDescriptor(t("Ver"), t("Ejecutar y depurar"), "Ctrl+Shift+D", KeyCommand.SHOW_RUN_DEBUG),
        ShortcutDescriptor(t("Ver"), t("Extensiones"), "Ctrl+Shift+X", KeyCommand.SHOW_EXTENSIONS),
        ShortcutDescriptor(t("Ver"), t("Panel de problemas"), "Ctrl+Shift+M", KeyCommand.SHOW_PROBLEMS),
        ShortcutDescriptor(t("Ver"), t("Consola de depuración"), "Ctrl+Shift+Y", KeyCommand.SHOW_DEBUG_CONSOLE),
        ShortcutDescriptor(t("Ver"), t("Modo Zen"), "Ctrl+K Z", KeyCommand.TOGGLE_ZEN_MODE),
        ShortcutDescriptor(t("Ver"), t("Alternar ajuste de línea"), "Alt+Z", KeyCommand.TOGGLE_WORD_WRAP),
        ShortcutDescriptor(t("Ver"), t("Aumentar fuente"), "Ctrl++", KeyCommand.ZOOM_IN),
        ShortcutDescriptor(t("Ver"), t("Reducir fuente"), "Ctrl+-", KeyCommand.ZOOM_OUT),
        ShortcutDescriptor(t("Ver"), t("Restablecer fuente"), "Ctrl+0", KeyCommand.ZOOM_RESET),
        ShortcutDescriptor(t("Ver"), t("Tema de color"), "Ctrl+K Ctrl+T", KeyCommand.OPEN_THEME_PICKER),
        ShortcutDescriptor(t("Ver"), t("Cambiar lenguaje"), "Ctrl+K M", KeyCommand.CHANGE_LANGUAGE_MODE),

        ShortcutDescriptor(t("Ir"), t("Atrás"), "Alt+←", KeyCommand.NAVIGATE_BACK),
        ShortcutDescriptor(t("Ir"), t("Adelante"), "Alt+→", KeyCommand.NAVIGATE_FORWARD),
        ShortcutDescriptor(t("Ir"), t("Siguiente pestaña"), t("Ctrl+AvPág"), KeyCommand.NEXT_TAB),
        ShortcutDescriptor(t("Ir"), t("Pestaña anterior"), t("Ctrl+RePág"), KeyCommand.PREV_TAB),
        ShortcutDescriptor(t("Ir"), t("Ir a símbolo en el editor"), "Ctrl+Shift+O", KeyCommand.GOTO_SYMBOL),
        ShortcutDescriptor(t("Ir"), t("Ir a línea / columna"), "Ctrl+G", KeyCommand.GOTO_LINE),
        ShortcutDescriptor(t("Ir"), t("Ir al paréntesis pareja"), "Ctrl+Shift+\\", KeyCommand.JUMP_TO_BRACKET),
        ShortcutDescriptor(t("Ir"), t("Ir a definición (LSP)"), "F12", KeyCommand.GOTO_DEFINITION),
        ShortcutDescriptor(t("Ir"), t("Siguiente problema"), "F8", KeyCommand.NEXT_PROBLEM),
        ShortcutDescriptor(t("Ir"), t("Problema anterior"), "Shift+F8", KeyCommand.PREV_PROBLEM),

        ShortcutDescriptor(t("Editar"), t("Desencadenar sugerencia"), "Ctrl+Space", KeyCommand.TRIGGER_COMPLETION),
        ShortcutDescriptor(t("Editar"), t("Cambiar el nombre del símbolo"), "F2", KeyCommand.RENAME_SYMBOL),
        ShortcutDescriptor(t("Editar"), t("Corrección rápida"), "Ctrl+.", KeyCommand.QUICK_FIX),
        ShortcutDescriptor(t("Editar"), t("Mostrar los parámetros"), "Ctrl+Shift+Space", KeyCommand.TRIGGER_PARAMETER_HINTS),
        ShortcutDescriptor(t("Ir"), t("Ir a referencias"), "Shift+F12", KeyCommand.FIND_REFERENCES),
        ShortcutDescriptor("LSP", t("Mostrar documentación Hover"), "Ctrl+K Ctrl+I", KeyCommand.SHOW_HOVER),

        ShortcutDescriptor(t("Depurar"), t("Iniciar / Continuar depuración"), "F5", KeyCommand.DEBUG_START_OR_CONTINUE),
        ShortcutDescriptor(t("Depurar"), t("Detener depuración"), "Shift+F5", KeyCommand.DEBUG_STOP),
        ShortcutDescriptor(t("Depurar"), t("Alternar punto de interrupción"), "F9", KeyCommand.TOGGLE_BREAKPOINT),
        ShortcutDescriptor(t("Depurar"), t("Paso por encima (Step Over)"), "F10", KeyCommand.DEBUG_STEP_OVER),
        ShortcutDescriptor(t("Depurar"), t("Paso dentro (Step Into)"), "F11", KeyCommand.DEBUG_STEP_INTO),
        ShortcutDescriptor(t("Depurar"), t("Salir de función (Step Out)"), "Shift+F11", KeyCommand.DEBUG_STEP_OUT),

        ShortcutDescriptor(t("Terminal"), t("Nueva terminal integrada"), "Ctrl+Shift+`", KeyCommand.NEW_TERMINAL),
        ShortcutDescriptor(t("Ayuda"), t("Métodos abreviados de teclado"), "Ctrl+K Ctrl+S", KeyCommand.OPEN_KEYBINDINGS),
    )
}

sealed interface KeyMatchResult {
    data class Matched(val command: KeyCommand) : KeyMatchResult
    data class PendingChord(val hint: String) : KeyMatchResult

    /** Eran de una extensión, y ya lo está haciendo. */
    data object OfExtension : KeyMatchResult
    data object Unmatched : KeyMatchResult
}

/**
 * VS Code-compatible shortcut matcher supporting single chords and 2-step chords (`Ctrl+K ...`).
 */
class KeybindingEngine(
    private val chordTimeoutMs: Long = 1500L,
) {
    private var pendingPrefix: KeyStroke? = null
    private var pendingTimestampMs: Long = 0L

    /** Pregunta a las extensiones por unas teclas; si son de alguna, al volver ya lo está haciendo. */
    var askExtensions: (keys: String) -> CoreExtensionKeyAnswer = { CoreExtensionKeyAnswer.Nothing }
    private var pendingKeys: String? = null
    private var pendingKeysMs: Long = 0L

    fun hasPendingChord(nowMs: Long): Boolean {
        val active = pendingPrefix != null && (nowMs - pendingTimestampMs) <= chordTimeoutMs
        if (!active) pendingPrefix = null
        return active
    }

    fun clearPending() {
        pendingPrefix = null
    }

    fun match(stroke: KeyStroke, nowMs: Long): KeyMatchResult {
        if (isModifierOnlyKey(stroke.keyCode)) {
            return KeyMatchResult.Unmatched
        }
        // Si las quieren los dos, ganan ellas: por algo se instalaron.
        val own = matchOwn(stroke, nowMs)
        return when (matchTheirs(stroke, nowMs)) {
            CoreExtensionKeyAnswer.Nothing -> own
            CoreExtensionKeyAnswer.Waits -> KeyMatchResult.PendingChord(t("Se presionó {0}. Esperando segunda tecla...", shownKeys(pendingKeys.orEmpty())))
            is CoreExtensionKeyAnswer.Runs -> {
                pendingPrefix = null
                KeyMatchResult.OfExtension
            }
        }
    }

    private fun matchTheirs(stroke: KeyStroke, nowMs: Long): CoreExtensionKeyAnswer {
        val before = pendingKeys?.takeIf { nowMs - pendingKeysMs <= chordTimeoutMs }
        pendingKeys = null
        val pressed = stroke.written ?: return CoreExtensionKeyAnswer.Nothing
        val keys = if (before == null) pressed else "$before $pressed"
        val answer = askExtensions(keys)
        if (answer == CoreExtensionKeyAnswer.Waits) {
            pendingKeys = keys
            pendingKeysMs = nowMs
        }
        return answer
    }

    private fun shownKeys(keys: String): String = keys.split('+').joinToString("+") { it.replaceFirstChar(Char::uppercase) }

    private fun matchOwn(stroke: KeyStroke, nowMs: Long): KeyMatchResult {
        if (pendingPrefix != null && (nowMs - pendingTimestampMs) <= chordTimeoutMs) {
            val first = pendingPrefix!!
            pendingPrefix = null
            if (first.ctrl && first.keyCode == KeyEvent.KEYCODE_K) {
                val secondCmd = when {
                    stroke.ctrl && stroke.keyCode == KeyEvent.KEYCODE_S -> KeyCommand.OPEN_KEYBINDINGS
                    !stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_S -> KeyCommand.SAVE_ALL
                    stroke.ctrl && stroke.keyCode == KeyEvent.KEYCODE_R -> KeyCommand.OPEN_KEYBINDINGS
                    stroke.ctrl && stroke.keyCode == KeyEvent.KEYCODE_O -> KeyCommand.OPEN_FOLDER
                    !stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_Z -> KeyCommand.TOGGLE_ZEN_MODE
                    stroke.ctrl && stroke.keyCode == KeyEvent.KEYCODE_T -> KeyCommand.OPEN_THEME_PICKER
                    stroke.ctrl && stroke.keyCode == KeyEvent.KEYCODE_W -> KeyCommand.CLOSE_ALL_TABS
                    stroke.ctrl && stroke.keyCode == KeyEvent.KEYCODE_C -> KeyCommand.TOGGLE_COMMENT
                    stroke.ctrl && stroke.keyCode == KeyEvent.KEYCODE_I -> KeyCommand.SHOW_HOVER
                    !stroke.ctrl && stroke.keyCode == KeyEvent.KEYCODE_M -> KeyCommand.CHANGE_LANGUAGE_MODE
                    !stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_V -> KeyCommand.MARKDOWN_PREVIEW_BESIDE
                    stroke.ctrl && (stroke.keyCode == KeyEvent.KEYCODE_0 || stroke.keyCode == KeyEvent.KEYCODE_NUMPAD_0) -> KeyCommand.FOLD_ALL
                    stroke.ctrl && stroke.keyCode == KeyEvent.KEYCODE_J -> KeyCommand.UNFOLD_ALL
                    else -> null
                }
                if (secondCmd != null) return KeyMatchResult.Matched(secondCmd)
            }
            return KeyMatchResult.Unmatched
        }
        pendingPrefix = null

        // Initiate 2-step VS Code chord on Ctrl+K
        if (stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_K) {
            pendingPrefix = stroke
            pendingTimestampMs = nowMs
            return KeyMatchResult.PendingChord(t("Se presionó {0}. Esperando segunda tecla...", "Ctrl+K"))
        }

        val isEnter = stroke.keyCode == KeyEvent.KEYCODE_ENTER || stroke.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
        val cmd = when {
            // Ctrl + Shift shortcuts
            stroke.ctrl && stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_P -> KeyCommand.COMMAND_PALETTE
            stroke.ctrl && stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_F -> KeyCommand.GLOBAL_SEARCH
            stroke.ctrl && stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_Z -> KeyCommand.REDO
            stroke.ctrl && stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_T -> KeyCommand.REOPEN_CLOSED_TAB
            stroke.ctrl && stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_K -> KeyCommand.DELETE_LINE
            stroke.ctrl && stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_V -> KeyCommand.MARKDOWN_PREVIEW
            stroke.ctrl && stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_L -> KeyCommand.SELECT_ALL_OCCURRENCES
            stroke.ctrl && stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_O -> KeyCommand.GOTO_SYMBOL
            stroke.ctrl && stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_BACKSLASH -> KeyCommand.JUMP_TO_BRACKET
            stroke.ctrl && stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_LEFT_BRACKET -> KeyCommand.FOLD
            stroke.ctrl && stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_RIGHT_BRACKET -> KeyCommand.UNFOLD
            stroke.ctrl && stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_E -> KeyCommand.SHOW_EXPLORER
            stroke.ctrl && stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_G -> KeyCommand.SHOW_SOURCE_CONTROL
            stroke.ctrl && stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_D -> KeyCommand.SHOW_RUN_DEBUG
            stroke.ctrl && stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_X -> KeyCommand.SHOW_EXTENSIONS
            stroke.ctrl && stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_M -> KeyCommand.SHOW_PROBLEMS
            stroke.ctrl && stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_Y -> KeyCommand.SHOW_DEBUG_CONSOLE
            stroke.ctrl && stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_GRAVE -> KeyCommand.NEW_TERMINAL
            stroke.ctrl && stroke.shift && !stroke.alt && isEnter -> KeyCommand.INSERT_LINE_ABOVE

            // Ctrl + Alt & Alt + Shift shortcuts
            stroke.ctrl && stroke.alt && !stroke.shift && stroke.keyCode == KeyEvent.KEYCODE_DPAD_UP -> KeyCommand.ADD_CURSOR_ABOVE
            stroke.ctrl && stroke.alt && !stroke.shift && stroke.keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> KeyCommand.ADD_CURSOR_BELOW
            !stroke.ctrl && stroke.alt && stroke.shift && stroke.keyCode == KeyEvent.KEYCODE_F -> KeyCommand.FORMAT_DOCUMENT
            !stroke.ctrl && stroke.alt && stroke.shift && stroke.keyCode == KeyEvent.KEYCODE_DPAD_UP -> KeyCommand.DUPLICATE_LINE_UP
            !stroke.ctrl && stroke.alt && stroke.shift && stroke.keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> KeyCommand.DUPLICATE_LINE_DOWN

            // Function keys
            !stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_F1 -> KeyCommand.COMMAND_PALETTE
            !stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_F5 -> KeyCommand.DEBUG_START_OR_CONTINUE
            !stroke.ctrl && stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_F5 -> KeyCommand.DEBUG_STOP
            !stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_F3 -> KeyCommand.FIND_NEXT
            !stroke.ctrl && stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_F3 -> KeyCommand.FIND_PREVIOUS
            !stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_F8 -> KeyCommand.NEXT_PROBLEM
            !stroke.ctrl && stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_F8 -> KeyCommand.PREV_PROBLEM
            !stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_F9 -> KeyCommand.TOGGLE_BREAKPOINT
            !stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_F10 -> KeyCommand.DEBUG_STEP_OVER
            !stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_F11 -> KeyCommand.DEBUG_STEP_INTO
            !stroke.ctrl && stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_F11 -> KeyCommand.DEBUG_STEP_OUT
            !stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_F12 -> KeyCommand.GOTO_DEFINITION
            !stroke.ctrl && stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_F12 -> KeyCommand.FIND_REFERENCES
            !stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_F2 -> KeyCommand.RENAME_SYMBOL
            stroke.ctrl && stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_SPACE -> KeyCommand.TRIGGER_PARAMETER_HINTS
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_PERIOD -> KeyCommand.QUICK_FIX

            // Ctrl single-chord shortcuts
            stroke.ctrl && !stroke.shift && !stroke.alt && isEnter -> KeyCommand.INSERT_LINE_BELOW
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_SPACE -> KeyCommand.TRIGGER_COMPLETION
            // Android puede reservarse `Ctrl+Espacio` para cambiar de idioma.
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_I -> KeyCommand.TRIGGER_COMPLETION
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_N -> KeyCommand.NEW_UNTITLED_FILE
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_S -> KeyCommand.SAVE
            stroke.ctrl && stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_S -> KeyCommand.SAVE_AS
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_Z -> KeyCommand.UNDO
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_Y -> KeyCommand.REDO
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_C -> KeyCommand.COPY
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_X -> KeyCommand.CUT
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_V -> KeyCommand.PASTE
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_A -> KeyCommand.SELECT_ALL
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_L -> KeyCommand.SELECT_LINE
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_D -> KeyCommand.SELECT_NEXT_OCCURRENCE
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_SLASH -> KeyCommand.TOGGLE_COMMENT
            !stroke.ctrl && stroke.shift && stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_A -> KeyCommand.TOGGLE_BLOCK_COMMENT
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_F -> KeyCommand.FIND
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_H -> KeyCommand.REPLACE
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_G -> KeyCommand.GOTO_LINE
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_P -> KeyCommand.QUICK_OPEN
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_B -> KeyCommand.TOGGLE_SIDEBAR
            stroke.ctrl && !stroke.shift && !stroke.alt && (stroke.keyCode == KeyEvent.KEYCODE_J || stroke.keyCode == KeyEvent.KEYCODE_GRAVE) -> KeyCommand.TOGGLE_PANEL
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_BACKSLASH -> KeyCommand.SPLIT_EDITOR
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_W -> KeyCommand.CLOSE_TAB
            stroke.ctrl && !stroke.shift && !stroke.alt && (stroke.keyCode == KeyEvent.KEYCODE_TAB || stroke.keyCode == KeyEvent.KEYCODE_PAGE_DOWN) -> KeyCommand.NEXT_TAB
            stroke.ctrl && stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_TAB -> KeyCommand.PREV_TAB
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_PAGE_UP -> KeyCommand.PREV_TAB
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_COMMA -> KeyCommand.OPEN_SETTINGS
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_RIGHT_BRACKET -> KeyCommand.INDENT_LINE
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_LEFT_BRACKET -> KeyCommand.OUTDENT
            stroke.ctrl && !stroke.shift && !stroke.alt && (stroke.keyCode == KeyEvent.KEYCODE_0 || stroke.keyCode == KeyEvent.KEYCODE_NUMPAD_0) -> KeyCommand.ZOOM_RESET
            stroke.ctrl && (stroke.keyCode == KeyEvent.KEYCODE_EQUALS || stroke.keyCode == KeyEvent.KEYCODE_NUMPAD_ADD) -> KeyCommand.ZOOM_IN
            stroke.ctrl && (stroke.keyCode == KeyEvent.KEYCODE_MINUS || stroke.keyCode == KeyEvent.KEYCODE_NUMPAD_SUBTRACT) -> KeyCommand.ZOOM_OUT

            // Alt navigation & line editing
            !stroke.ctrl && stroke.alt && !stroke.shift && stroke.keyCode == KeyEvent.KEYCODE_DPAD_UP -> KeyCommand.MOVE_LINE_UP
            !stroke.ctrl && stroke.alt && !stroke.shift && stroke.keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> KeyCommand.MOVE_LINE_DOWN
            !stroke.ctrl && stroke.alt && !stroke.shift && stroke.keyCode == KeyEvent.KEYCODE_DPAD_LEFT -> KeyCommand.NAVIGATE_BACK
            !stroke.ctrl && stroke.alt && !stroke.shift && stroke.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> KeyCommand.NAVIGATE_FORWARD
            !stroke.ctrl && stroke.alt && !stroke.shift && stroke.keyCode == KeyEvent.KEYCODE_Z -> KeyCommand.TOGGLE_WORD_WRAP

            // Tab indentation
            !stroke.ctrl && !stroke.alt && stroke.shift && stroke.keyCode == KeyEvent.KEYCODE_TAB -> KeyCommand.OUTDENT
            !stroke.ctrl && !stroke.alt && !stroke.shift && stroke.keyCode == KeyEvent.KEYCODE_TAB -> KeyCommand.INDENT
            else -> null
        }

        return if (cmd != null) KeyMatchResult.Matched(cmd) else KeyMatchResult.Unmatched
    }

    private fun isModifierOnlyKey(keyCode: Int): Boolean = keyCode in setOf(
        KeyEvent.KEYCODE_CTRL_LEFT,
        KeyEvent.KEYCODE_CTRL_RIGHT,
        KeyEvent.KEYCODE_SHIFT_LEFT,
        KeyEvent.KEYCODE_SHIFT_RIGHT,
        KeyEvent.KEYCODE_ALT_LEFT,
        KeyEvent.KEYCODE_ALT_RIGHT,
        KeyEvent.KEYCODE_META_LEFT,
        KeyEvent.KEYCODE_META_RIGHT,
        KeyEvent.KEYCODE_CAPS_LOCK,
    )
}
