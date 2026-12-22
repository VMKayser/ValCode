package dev.valcode.ide.bridge

/**
 * Motivo del fallo para mostrar a una persona. Las excepciones que genera UniFFI traen el nombre
 * del campo delante ("detail=ya existe…").
 */
val Throwable.reason: String
    get() = message?.removePrefix("detail=")?.ifBlank { null } ?: javaClass.simpleName
