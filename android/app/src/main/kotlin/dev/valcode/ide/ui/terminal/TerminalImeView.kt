package dev.valcode.ide.ui.terminal

import android.content.Context
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager

/**
 * Recibe el teclado en pantalla y entrega cada pulsación tal cual a la terminal, sin esperar a
 * Enter: así funcionan el autocompletado con Tab, `vim`, las contraseñas y los "¿continuar? [y/n]".
 */
class TerminalImeView(context: Context) : View(context) {
    var onText: (String) -> Unit = {}

    /** Devuelve true si la tecla se envió a la terminal. */
    var onKey: (KeyEvent) -> Boolean = { false }

    private val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    fun showKeyboard() {
        requestFocus()
        imm?.showSoftInput(this, 0)
    }

    override fun onCheckIsTextEditor(): Boolean = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        // TYPE_NULL pide pulsaciones sueltas: sin corrector, sugerencias ni texto a medio componer.
        outAttrs.inputType = InputType.TYPE_NULL
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_FULLSCREEN or
            EditorInfo.IME_ACTION_NONE
        return RawInputConnection()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean =
        onKey(event) || super.onKeyDown(keyCode, event)

    private inner class RawInputConnection : BaseInputConnection(this, true) {
        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            super.commitText(text, newCursorPosition)
            return flush()
        }

        // Algunos teclados componen aunque se les pida que no: el texto se envía al confirmarlo.
        override fun finishComposingText(): Boolean {
            super.finishComposingText()
            return flush()
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            repeat(beforeLength.coerceIn(0, 64)) {
                onKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
            }
            return super.deleteSurroundingText(beforeLength, afterLength)
        }

        override fun sendKeyEvent(event: KeyEvent?): Boolean {
            if (event == null) return false
            if (event.action == KeyEvent.ACTION_DOWN && onKey(event)) return true
            return if (event.action == KeyEvent.ACTION_UP) true else super.sendKeyEvent(event)
        }

        private fun flush(): Boolean {
            val pending = editable?.toString().orEmpty()
            editable?.clear()
            if (pending.isNotEmpty()) onText(pending)
            return true
        }
    }
}

/**
 * Bytes para [text] tecleado con el dedo. Con [ctrl] armado, una letra se convierte en su
 * carácter de control (Ctrl+R → 0x12); la terminal espera `\r` como Enter.
 */
internal fun softKeyBytes(text: String, ctrl: Boolean): ByteArray {
    if (ctrl && text.length == 1) {
        when (val c = text[0].uppercaseChar()) {
            in '@'..'_' -> return byteArrayOf((c.code - '@'.code).toByte())
            ' ' -> return byteArrayOf(0)
        }
    }
    return text.replace("\r\n", "\r").replace('\n', '\r').toByteArray(Charsets.UTF_8)
}
