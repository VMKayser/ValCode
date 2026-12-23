package dev.valcode.ide.ui.editor

import android.text.InputType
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
