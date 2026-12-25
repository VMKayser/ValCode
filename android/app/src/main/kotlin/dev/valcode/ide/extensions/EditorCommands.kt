package dev.valcode.ide.extensions

import dev.valcode.ide.ui.editor.KeyCommand
import org.json.JSONArray

/** Los comandos de VS Code que las extensiones piden por su nombre y ValCode también tiene. */
internal object EditorCommands {
    val RESTART = setOf("workbench.action.reloadWindow", "workbench.action.restartExtensionHost")
    val SHOW_OUTPUT = setOf("workbench.action.output.toggleOutput", "workbench.panel.output.focus")
    val OPEN_EXTENSION = setOf("extension.open", "workbench.extensions.action.showExtensionsWithIds")

    private val KNOWN = mapOf(
        "workbench.action.files.save" to KeyCommand.SAVE,
        "workbench.action.files.saveAs" to KeyCommand.SAVE_AS,
        "workbench.action.files.saveAll" to KeyCommand.SAVE_ALL,
        "workbench.action.files.newUntitledFile" to KeyCommand.NEW_UNTITLED_FILE,
        "workbench.action.reopenClosedEditor" to KeyCommand.REOPEN_CLOSED_TAB,
        "undo" to KeyCommand.UNDO,
        "redo" to KeyCommand.REDO,
        "editor.action.clipboardCopyAction" to KeyCommand.COPY,
        "editor.action.clipboardCutAction" to KeyCommand.CUT,
        "editor.action.clipboardPasteAction" to KeyCommand.PASTE,
        "editor.action.selectAll" to KeyCommand.SELECT_ALL,
        "expandLineSelection" to KeyCommand.SELECT_LINE,
        "editor.action.addSelectionToNextFindMatch" to KeyCommand.SELECT_NEXT_OCCURRENCE,
        "editor.action.selectHighlights" to KeyCommand.SELECT_ALL_OCCURRENCES,
        "editor.action.insertCursorAbove" to KeyCommand.ADD_CURSOR_ABOVE,
        "editor.action.insertCursorBelow" to KeyCommand.ADD_CURSOR_BELOW,
        "editor.action.commentLine" to KeyCommand.TOGGLE_COMMENT,
        "editor.action.blockComment" to KeyCommand.TOGGLE_BLOCK_COMMENT,
        "editor.action.moveLinesUpAction" to KeyCommand.MOVE_LINE_UP,
        "editor.action.moveLinesDownAction" to KeyCommand.MOVE_LINE_DOWN,
        "editor.action.copyLinesUpAction" to KeyCommand.DUPLICATE_LINE_UP,
        "editor.action.copyLinesDownAction" to KeyCommand.DUPLICATE_LINE_DOWN,
        "editor.action.deleteLines" to KeyCommand.DELETE_LINE,
        "editor.action.insertLineAfter" to KeyCommand.INSERT_LINE_BELOW,
        "editor.action.insertLineBefore" to KeyCommand.INSERT_LINE_ABOVE,
        "editor.action.indentLines" to KeyCommand.INDENT_LINE,
        "editor.action.outdentLines" to KeyCommand.OUTDENT,
        "tab" to KeyCommand.INDENT,
        "outdent" to KeyCommand.OUTDENT,
        "actions.find" to KeyCommand.FIND,
        "editor.action.nextMatchFindAction" to KeyCommand.FIND_NEXT,
        "editor.action.previousMatchFindAction" to KeyCommand.FIND_PREVIOUS,
        "editor.action.startFindReplaceAction" to KeyCommand.REPLACE,
        "workbench.action.quickOpen" to KeyCommand.QUICK_OPEN,
        "workbench.action.showCommands" to KeyCommand.COMMAND_PALETTE,
        "workbench.action.gotoLine" to KeyCommand.GOTO_LINE,
        "workbench.action.gotoSymbol" to KeyCommand.GOTO_SYMBOL,
        "editor.action.jumpToBracket" to KeyCommand.JUMP_TO_BRACKET,
        "editor.fold" to KeyCommand.FOLD,
        "editor.unfold" to KeyCommand.UNFOLD,
        "editor.foldAll" to KeyCommand.FOLD_ALL,
        "editor.unfoldAll" to KeyCommand.UNFOLD_ALL,
        "workbench.action.navigateBack" to KeyCommand.NAVIGATE_BACK,
        "workbench.action.navigateForward" to KeyCommand.NAVIGATE_FORWARD,
        "editor.action.marker.next" to KeyCommand.NEXT_PROBLEM,
        "editor.action.marker.nextInFiles" to KeyCommand.NEXT_PROBLEM,
        "editor.action.marker.prev" to KeyCommand.PREV_PROBLEM,
        "editor.action.marker.prevInFiles" to KeyCommand.PREV_PROBLEM,
        "workbench.action.toggleSidebarVisibility" to KeyCommand.TOGGLE_SIDEBAR,
        "workbench.view.explorer" to KeyCommand.SHOW_EXPLORER,
        "workbench.view.scm" to KeyCommand.SHOW_SOURCE_CONTROL,
        "workbench.view.debug" to KeyCommand.SHOW_RUN_DEBUG,
        "workbench.view.extensions" to KeyCommand.SHOW_EXTENSIONS,
        "workbench.action.togglePanel" to KeyCommand.TOGGLE_PANEL,
        "workbench.actions.view.problems" to KeyCommand.SHOW_PROBLEMS,
        "workbench.panel.markers.view.focus" to KeyCommand.SHOW_PROBLEMS,
        "workbench.action.problems.focus" to KeyCommand.SHOW_PROBLEMS,
        "workbench.debug.action.toggleRepl" to KeyCommand.SHOW_DEBUG_CONSOLE,
        "workbench.action.terminal.new" to KeyCommand.NEW_TERMINAL,
        "workbench.action.splitEditor" to KeyCommand.SPLIT_EDITOR,
        "markdown.showPreview" to KeyCommand.MARKDOWN_PREVIEW,
        "markdown.showPreviewToSide" to KeyCommand.MARKDOWN_PREVIEW_BESIDE,
        "workbench.action.toggleZenMode" to KeyCommand.TOGGLE_ZEN_MODE,
        "editor.action.toggleWordWrap" to KeyCommand.TOGGLE_WORD_WRAP,
        "workbench.action.closeActiveEditor" to KeyCommand.CLOSE_TAB,
        "workbench.action.closeAllEditors" to KeyCommand.CLOSE_ALL_TABS,
        "workbench.action.nextEditor" to KeyCommand.NEXT_TAB,
        "workbench.action.previousEditor" to KeyCommand.PREV_TAB,
        "editor.action.fontZoomIn" to KeyCommand.ZOOM_IN,
        "editor.action.fontZoomOut" to KeyCommand.ZOOM_OUT,
        "editor.action.fontZoomReset" to KeyCommand.ZOOM_RESET,
        "workbench.action.openSettings" to KeyCommand.OPEN_SETTINGS,
        "workbench.action.openSettings2" to KeyCommand.OPEN_SETTINGS,
        "workbench.action.openSettingsJson" to KeyCommand.OPEN_SETTINGS_JSON,
        "workbench.action.openSnippets" to KeyCommand.CONFIGURE_SNIPPETS,
        "workbench.action.openGlobalKeybindings" to KeyCommand.OPEN_KEYBINDINGS,
        "workbench.action.selectTheme" to KeyCommand.OPEN_THEME_PICKER,
        "workbench.action.selectIconTheme" to KeyCommand.OPEN_ICON_THEME_PICKER,
        "workbench.action.findInFiles" to KeyCommand.GLOBAL_SEARCH,
        "editor.action.triggerSuggest" to KeyCommand.TRIGGER_COMPLETION,
        "editor.action.triggerParameterHints" to KeyCommand.TRIGGER_PARAMETER_HINTS,
        "editor.action.revealDefinition" to KeyCommand.GOTO_DEFINITION,
        "editor.action.goToReferences" to KeyCommand.FIND_REFERENCES,
        "editor.action.referenceSearch.trigger" to KeyCommand.FIND_REFERENCES,
        "references-view.findReferences" to KeyCommand.FIND_REFERENCES,
        "editor.action.showHover" to KeyCommand.SHOW_HOVER,
        "editor.action.formatDocument" to KeyCommand.FORMAT_DOCUMENT,
        "editor.action.rename" to KeyCommand.RENAME_SYMBOL,
        "editor.action.quickFix" to KeyCommand.QUICK_FIX,
        "workbench.action.editor.changeLanguageMode" to KeyCommand.CHANGE_LANGUAGE_MODE,
        "changeEditorIndentation" to KeyCommand.CHANGE_INDENTATION,
        "workbench.action.debug.start" to KeyCommand.DEBUG_START_OR_CONTINUE,
        "workbench.action.debug.continue" to KeyCommand.DEBUG_START_OR_CONTINUE,
        "workbench.action.debug.stop" to KeyCommand.DEBUG_STOP,
        "workbench.action.debug.stepOver" to KeyCommand.DEBUG_STEP_OVER,
        "workbench.action.debug.stepInto" to KeyCommand.DEBUG_STEP_INTO,
        "workbench.action.debug.stepOut" to KeyCommand.DEBUG_STEP_OUT,
        "editor.debug.action.toggleBreakpoint" to KeyCommand.TOGGLE_BREAKPOINT,
    )

    fun find(id: String): KeyCommand? = KNOWN[id]

    /** El primer texto de una lista en JSON, también si viene en otra lista. */
    fun firstText(arguments: String): String? = runCatching {
        when (val first = JSONArray(arguments).opt(0)) {
            is String -> first
            is JSONArray -> first.optString(0).ifEmpty { null }
            else -> null
        }
    }.getOrNull()
}
