package dev.valcode.ide.ui.editor

import android.text.InputType
import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputMethodRequest

/**
 * Gboard y otros corrigen aunque se les pida [InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS] (`usr` acaba
 * en `use`); lo que sí respetan es un campo de contraseña visible.
 */
private const val EXACT_TEXT =
    InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD

/** Con [suggestions] el teclado puede corregir y componer, que hace falta en japonés o chino. */
internal fun editorInputType(suggestions: Boolean): Int =
    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or if (suggestions) 0 else EXACT_TEXT

private val MOVING_KEYS = setOf(
    KeyEvent.KEYCODE_DEL,
    KeyEvent.KEYCODE_FORWARD_DEL,
    KeyEvent.KEYCODE_ENTER,
    KeyEvent.KEYCODE_NUMPAD_ENTER,
    KeyEvent.KEYCODE_TAB,
    KeyEvent.KEYCODE_DPAD_LEFT,
    KeyEvent.KEYCODE_DPAD_RIGHT,
    KeyEvent.KEYCODE_DPAD_UP,
    KeyEvent.KEYCODE_DPAD_DOWN,
    KeyEvent.KEYCODE_MOVE_HOME,
    KeyEvent.KEYCODE_MOVE_END,
    KeyEvent.KEYCODE_PAGE_UP,
    KeyEvent.KEYCODE_PAGE_DOWN,
)

/**
 * Las teclas que escriben, borran o mueven el cursor. Si unas pasan por el teclado en pantalla y otras no,
 * se adelantan entre ellas: van todas por el mismo camino.
 *
 * @param unicode lo que escribe, o 0.
 */
internal fun isTypingKey(keyCode: Int, unicode: Int, ctrl: Boolean, meta: Boolean): Boolean =
    !ctrl && !meta && (unicode != 0 || keyCode in MOVING_KEYS)

/** Un campo de texto corriente que no pide corrección pasa a recibir lo tecleado tal cual. */
internal fun exactInputType(inputType: Int): Int {
    val plainText = inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT &&
        inputType and InputType.TYPE_MASK_VARIATION == InputType.TYPE_TEXT_VARIATION_NORMAL
    val wantsCorrection = inputType and InputType.TYPE_TEXT_FLAG_AUTO_CORRECT != 0
    return if (plainText && !wantsCorrection) inputType or EXACT_TEXT else inputType
}

/** Aplica [exactInputType] a los campos de [content] que lleven `autoCorrectEnabled = false`. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun ExactTextInput(content: @Composable () -> Unit) {
    InterceptPlatformTextInput(
        interceptor = { request, nextHandler ->
            nextHandler.startInputMethod(
                PlatformTextInputMethodRequest { outAttrs ->
                    request.createInputConnection(outAttrs).also {
                        outAttrs.inputType = exactInputType(outAttrs.inputType)
                    }
                },
            )
        },
        content = content,
    )
}
