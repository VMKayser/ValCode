package dev.valcode.ide.ui.terminal

import dev.valcode.ide.bridge.CoreTerminalFrame
import dev.valcode.ide.bridge.CoreTerminalLine
import dev.valcode.ide.bridge.ValCodeCoreClient

/** Colores que el núcleo usa como "por defecto" (`core_terminal::color`); se cambian por los del tema. */
object TerminalColors {
    const val DEFAULT_FG = 0xFFCCCCCC.toInt()
    const val DEFAULT_BG = 0xFF181818.toInt()
}

/** Lo que se dibuja de una terminal. */
data class TerminalSnapshot(
    val lines: List<CoreTerminalLine>,
    /** Índice absoluto de la línea del cursor; ver [CoreTerminalLine.index]. */
    val cursorIndex: Long,
    val cursorCol: Int,
    val revision: Long,
    val cursorVisible: Boolean = true,
    val isAlternateScreen: Boolean = false,
    /** DECCKM (`CSI ?1h`): las flechas deben enviarse como `ESC O A` (vim, less, htop…). */
    val applicationCursorKeys: Boolean = false,
    /** `CSI ?2004h`: el pegado debe ir entre `ESC[200~` y `ESC[201~`. */
    val bracketedPaste: Boolean = false,
) {
    companion object {
        val EMPTY = TerminalSnapshot(lines = emptyList(), cursorIndex = 0, cursorCol = 0, revision = 0)
    }
}

/**
 * Copia de la pantalla de una terminal en la JVM. El emulador vive en Rust y solo manda las líneas
 * que cambiaron; aquí se juntan con las que ya estaban. Se usa desde la UI y desde el lector.
 */
class TerminalMirror {
    private val lines = ArrayDeque<CoreTerminalLine>()
    private var firstIndex = 0L

    @Volatile
    var snapshot = TerminalSnapshot.EMPTY
        private set

    /** Trae los cambios pendientes de [channelId]. Si la terminal ya se cerró, deja lo último visto. */
    @Synchronized
    fun refresh(core: ValCodeCoreClient, channelId: Int): TerminalSnapshot {
        runCatching { core.terminalFrame(channelId, snapshot.revision) }.onSuccess(::apply)
        return snapshot
    }

    @Synchronized
    fun apply(frame: CoreTerminalFrame) {
        if (frame.reset) {
            lines.clear()
            firstIndex = frame.firstIndex
        }
        while (firstIndex < frame.firstIndex) {
            lines.removeFirstOrNull()
            firstIndex++
        }
        while (lines.size > frame.lineCount) lines.removeLast()
        while (lines.size < frame.lineCount) lines.addLast(CoreTerminalLine(firstIndex + lines.size, emptyList()))
        for (line in frame.lines) lines[(line.index - firstIndex).toInt()] = line

        snapshot = TerminalSnapshot(
            lines = lines.toList(),
            cursorIndex = frame.cursorIndex,
            cursorCol = frame.cursorCol,
            revision = frame.revision,
            cursorVisible = frame.cursorVisible,
            isAlternateScreen = frame.alternateScreen,
            applicationCursorKeys = frame.applicationCursorKeys,
            bracketedPaste = frame.bracketedPaste,
        )
    }
}
