package dev.valcode.ide.bridge

import dev.valcode.ide.rust.ValCodeException

/**
 * Motivo del fallo para mostrar a una persona. Las excepciones que genera UniFFI traen el nombre
 * del campo delante ("detail=ya existe…").
 */
val Throwable.reason: String
    get() = message?.removePrefix("detail=")?.ifBlank { null } ?: javaClass.simpleName

/** No se guardó porque el archivo cambió en el disco desde que se abrió. */
val Throwable.isFileChanged: Boolean
    get() = this is ValCodeException.FileChanged
