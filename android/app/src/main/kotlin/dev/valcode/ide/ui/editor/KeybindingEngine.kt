package dev.valcode.ide.ui.editor

import android.view.KeyEvent

/** Pure-Kotlin key stroke descriptor enabling JVM unit testing without Android framework mocks. */
data class KeyStroke(
    val keyCode: Int,
    val ctrl: Boolean = false,
    val shift: Boolean = false,
    val alt: Boolean = false,
    val meta: Boolean = false,
)

enum class KeyCommand {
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
    CHANGE_INDENTATION,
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
    val all: List<ShortcutDescriptor> = listOf(
        ShortcutDescriptor("Archivo", "Nuevo archivo sin título", "Ctrl+N", KeyCommand.NEW_UNTITLED_FILE),
        ShortcutDescriptor("Archivo", "Abrir archivo (Quick Open)", "Ctrl+P", KeyCommand.QUICK_OPEN),
        ShortcutDescriptor("Archivo", "Guardar", "Ctrl+S", KeyCommand.SAVE),
        ShortcutDescriptor("Archivo", "Guardar como...", "Ctrl+Shift+S", KeyCommand.SAVE_AS),
        ShortcutDescriptor("Archivo", "Guardar todo", "Ctrl+K S", KeyCommand.SAVE_ALL),
        ShortcutDescriptor("Archivo", "Reabrir pestaña cerrada", "Ctrl+Shift+T", KeyCommand.REOPEN_CLOSED_TAB),
        ShortcutDescriptor("Archivo", "Cerrar pestaña", "Ctrl+W", KeyCommand.CLOSE_TAB),
        ShortcutDescriptor("Archivo", "Cerrar todas las pestañas", "Ctrl+K Ctrl+W", KeyCommand.CLOSE_ALL_TABS),
        ShortcutDescriptor("Archivo", "Abrir configuración", "Ctrl+,", KeyCommand.OPEN_SETTINGS),

        ShortcutDescriptor("Editar", "Deshacer", "Ctrl+Z", KeyCommand.UNDO),
        ShortcutDescriptor("Editar", "Rehacer", "Ctrl+Y", KeyCommand.REDO),
        ShortcutDescriptor("Editar", "Cortar selección o línea", "Ctrl+X", KeyCommand.CUT),
        ShortcutDescriptor("Editar", "Copiar selección o línea", "Ctrl+C", KeyCommand.COPY),
        ShortcutDescriptor("Editar", "Pegar", "Ctrl+V", KeyCommand.PASTE),
        ShortcutDescriptor("Editar", "Buscar en archivo", "Ctrl+F", KeyCommand.FIND),
        ShortcutDescriptor("Editar", "Coincidencia siguiente", "F3", KeyCommand.FIND_NEXT),
        ShortcutDescriptor("Editar", "Coincidencia anterior", "Shift+F3", KeyCommand.FIND_PREVIOUS),
        ShortcutDescriptor("Editar", "Reemplazar en archivo", "Ctrl+H", KeyCommand.REPLACE),
        ShortcutDescriptor("Editar", "Buscar en archivos", "Ctrl+Shift+F", KeyCommand.GLOBAL_SEARCH),
        ShortcutDescriptor("Editar", "Alternar comentario de línea", "Ctrl+/", KeyCommand.TOGGLE_COMMENT),
        ShortcutDescriptor("Editar", "Alternar comentario de bloque", "Shift+Alt+A", KeyCommand.TOGGLE_BLOCK_COMMENT),
        ShortcutDescriptor("Editar", "Eliminar línea", "Ctrl+Shift+K", KeyCommand.DELETE_LINE),
        ShortcutDescriptor("Editar", "Insertar línea debajo", "Ctrl+Enter", KeyCommand.INSERT_LINE_BELOW),
        ShortcutDescriptor("Editar", "Insertar línea encima", "Ctrl+Shift+Enter", KeyCommand.INSERT_LINE_ABOVE),
        ShortcutDescriptor("Editar", "Aplicar sangría a la línea", "Ctrl+]", KeyCommand.INDENT_LINE),
        ShortcutDescriptor("Editar", "Quitar sangría a la línea", "Ctrl+[", KeyCommand.OUTDENT),
        ShortcutDescriptor("Editar", "Formatear documento (LSP)", "Alt+Shift+F", KeyCommand.FORMAT_DOCUMENT),

        ShortcutDescriptor("Editar", "Plegar bloque", "Ctrl+Shift+[", KeyCommand.FOLD),
        ShortcutDescriptor("Editar", "Desplegar bloque", "Ctrl+Shift+]", KeyCommand.UNFOLD),
        ShortcutDescriptor("Editar", "Plegar todo", "Ctrl+K Ctrl+0", KeyCommand.FOLD_ALL),
        ShortcutDescriptor("Editar", "Desplegar todo", "Ctrl+K Ctrl+J", KeyCommand.UNFOLD_ALL),

        ShortcutDescriptor("Selección", "Seleccionar todo", "Ctrl+A", KeyCommand.SELECT_ALL),
        ShortcutDescriptor("Selección", "Expandir selección de línea", "Ctrl+L", KeyCommand.SELECT_LINE),
        ShortcutDescriptor("Selección", "Añadir cursor encima", "Ctrl+Alt+↑", KeyCommand.ADD_CURSOR_ABOVE),
        ShortcutDescriptor("Selección", "Añadir cursor debajo", "Ctrl+Alt+↓", KeyCommand.ADD_CURSOR_BELOW),
        ShortcutDescriptor("Selección", "Añadir siguiente ocurrencia", "Ctrl+D", KeyCommand.SELECT_NEXT_OCCURRENCE),
        ShortcutDescriptor("Selección", "Seleccionar todas las ocurrencias", "Ctrl+Shift+L", KeyCommand.SELECT_ALL_OCCURRENCES),
        ShortcutDescriptor("Selección", "Mover línea hacia arriba", "Alt+↑", KeyCommand.MOVE_LINE_UP),
        ShortcutDescriptor("Selección", "Mover línea hacia abajo", "Alt+↓", KeyCommand.MOVE_LINE_DOWN),
        ShortcutDescriptor("Selección", "Duplicar línea hacia arriba", "Shift+Alt+↑", KeyCommand.DUPLICATE_LINE_UP),
        ShortcutDescriptor("Selección", "Duplicar línea hacia abajo", "Shift+Alt+↓", KeyCommand.DUPLICATE_LINE_DOWN),

        ShortcutDescriptor("Ver", "Paleta de comandos", "Ctrl+Shift+P", KeyCommand.COMMAND_PALETTE),
        ShortcutDescriptor("Ver", "Alternar barra lateral", "Ctrl+B", KeyCommand.TOGGLE_SIDEBAR),
        ShortcutDescriptor("Ver", "Alternar panel inferior", "Ctrl+J", KeyCommand.TOGGLE_PANEL),
        ShortcutDescriptor("Ver", "Dividir editor", "Ctrl+\\", KeyCommand.SPLIT_EDITOR),
        ShortcutDescriptor("Ver", "Vista previa de Markdown", "Ctrl+Shift+V", KeyCommand.MARKDOWN_PREVIEW),
        ShortcutDescriptor("Ver", "Vista previa de Markdown en el lateral", "Ctrl+K V", KeyCommand.MARKDOWN_PREVIEW_BESIDE),
        ShortcutDescriptor("Ver", "Explorador", "Ctrl+Shift+E", KeyCommand.SHOW_EXPLORER),
        ShortcutDescriptor("Ver", "Control de código fuente (Git)", "Ctrl+Shift+G", KeyCommand.SHOW_SOURCE_CONTROL),
        ShortcutDescriptor("Ver", "Ejecutar y depurar", "Ctrl+Shift+D", KeyCommand.SHOW_RUN_DEBUG),
        ShortcutDescriptor("Ver", "Extensiones", "Ctrl+Shift+X", KeyCommand.SHOW_EXTENSIONS),
        ShortcutDescriptor("Ver", "Panel de problemas", "Ctrl+Shift+M", KeyCommand.SHOW_PROBLEMS),
        ShortcutDescriptor("Ver", "Consola de depuración", "Ctrl+Shift+Y", KeyCommand.SHOW_DEBUG_CONSOLE),
        ShortcutDescriptor("Ver", "Modo Zen", "Ctrl+K Z", KeyCommand.TOGGLE_ZEN_MODE),
        ShortcutDescriptor("Ver", "Alternar ajuste de línea", "Alt+Z", KeyCommand.TOGGLE_WORD_WRAP),
        ShortcutDescriptor("Ver", "Aumentar fuente", "Ctrl++", KeyCommand.ZOOM_IN),
        ShortcutDescriptor("Ver", "Reducir fuente", "Ctrl+-", KeyCommand.ZOOM_OUT),
        ShortcutDescriptor("Ver", "Restablecer fuente", "Ctrl+0", KeyCommand.ZOOM_RESET),
        ShortcutDescriptor("Ver", "Tema de color", "Ctrl+K Ctrl+T", KeyCommand.OPEN_THEME_PICKER),
        ShortcutDescriptor("Ver", "Cambiar lenguaje", "Ctrl+K M", KeyCommand.CHANGE_LANGUAGE_MODE),

        ShortcutDescriptor("Ir", "Atrás", "Alt+←", KeyCommand.NAVIGATE_BACK),
        ShortcutDescriptor("Ir", "Adelante", "Alt+→", KeyCommand.NAVIGATE_FORWARD),
        ShortcutDescriptor("Ir", "Siguiente pestaña", "Ctrl+AvPág", KeyCommand.NEXT_TAB),
        ShortcutDescriptor("Ir", "Pestaña anterior", "Ctrl+RePág", KeyCommand.PREV_TAB),
        ShortcutDescriptor("Ir", "Ir a símbolo en el editor", "Ctrl+Shift+O", KeyCommand.GOTO_SYMBOL),
        ShortcutDescriptor("Ir", "Ir a línea / columna", "Ctrl+G", KeyCommand.GOTO_LINE),
        ShortcutDescriptor("Ir", "Ir al paréntesis pareja", "Ctrl+Shift+\\", KeyCommand.JUMP_TO_BRACKET),
        ShortcutDescriptor("Ir", "Ir a definición (LSP)", "F12", KeyCommand.GOTO_DEFINITION),
        ShortcutDescriptor("Ir", "Siguiente problema", "F8", KeyCommand.NEXT_PROBLEM),
        ShortcutDescriptor("Ir", "Problema anterior", "Shift+F8", KeyCommand.PREV_PROBLEM),

        ShortcutDescriptor("Editar", "Desencadenar sugerencia", "Ctrl+Space", KeyCommand.TRIGGER_COMPLETION),
        ShortcutDescriptor("Editar", "Cambiar el nombre del símbolo", "F2", KeyCommand.RENAME_SYMBOL),
        ShortcutDescriptor("Editar", "Corrección rápida", "Ctrl+.", KeyCommand.QUICK_FIX),
        ShortcutDescriptor("Editar", "Mostrar los parámetros", "Ctrl+Shift+Space", KeyCommand.TRIGGER_PARAMETER_HINTS),
        ShortcutDescriptor("Ir", "Ir a referencias", "Shift+F12", KeyCommand.FIND_REFERENCES),
        ShortcutDescriptor("LSP", "Mostrar documentación Hover", "Ctrl+K Ctrl+I", KeyCommand.SHOW_HOVER),

        ShortcutDescriptor("Depurar", "Iniciar / Continuar depuración", "F5", KeyCommand.DEBUG_START_OR_CONTINUE),
        ShortcutDescriptor("Depurar", "Detener depuración", "Shift+F5", KeyCommand.DEBUG_STOP),
        ShortcutDescriptor("Depurar", "Alternar punto de interrupción", "F9", KeyCommand.TOGGLE_BREAKPOINT),
        ShortcutDescriptor("Depurar", "Paso por encima (Step Over)", "F10", KeyCommand.DEBUG_STEP_OVER),
        ShortcutDescriptor("Depurar", "Paso dentro (Step Into)", "F11", KeyCommand.DEBUG_STEP_INTO),
        ShortcutDescriptor("Depurar", "Salir de función (Step Out)", "Shift+F11", KeyCommand.DEBUG_STEP_OUT),

        ShortcutDescriptor("Terminal", "Nueva terminal integrada", "Ctrl+Shift+`", KeyCommand.NEW_TERMINAL),
        ShortcutDescriptor("Ayuda", "Métodos abreviados de teclado", "Ctrl+K Ctrl+S", KeyCommand.OPEN_KEYBINDINGS),
    )
}

sealed interface KeyMatchResult {
    data class Matched(val command: KeyCommand) : KeyMatchResult
    data class PendingChord(val hint: String) : KeyMatchResult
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

        if (pendingPrefix != null && (nowMs - pendingTimestampMs) <= chordTimeoutMs) {
            val first = pendingPrefix!!
            pendingPrefix = null
            if (first.ctrl && first.keyCode == KeyEvent.KEYCODE_K) {
                val secondCmd = when {
                    stroke.ctrl && stroke.keyCode == KeyEvent.KEYCODE_S -> KeyCommand.OPEN_KEYBINDINGS
                    !stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_S -> KeyCommand.SAVE_ALL
                    stroke.ctrl && stroke.keyCode == KeyEvent.KEYCODE_R -> KeyCommand.OPEN_KEYBINDINGS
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
            return KeyMatchResult.PendingChord("Se presionó Ctrl+K. Esperando segunda tecla...")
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
