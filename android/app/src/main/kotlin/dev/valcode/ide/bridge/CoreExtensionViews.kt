package dev.valcode.ide.bridge

import dev.valcode.ide.rust.ExtensionContainerDto
import dev.valcode.ide.rust.ExtensionRowDto
import dev.valcode.ide.rust.ExtensionRowIcon
import dev.valcode.ide.rust.ExtensionTreeDto
import dev.valcode.ide.rust.ExtensionViewDto
import dev.valcode.ide.rust.ExtensionViewEvent
import dev.valcode.ide.rust.ExtensionWelcomeLineDto

/** Un sitio de la barra lateral con las vistas que tocan ahora. Los de VS Code (`explorer`, `scm`, `debug`) van sin título. */
data class CoreViewContainer(
    val id: String,
    val title: String = "",
    val icon: CoreExtensionIcon? = null,
    val views: List<CoreExtensionView> = emptyList(),
)

data class CoreExtensionView(
    val id: String,
    val name: String,
    val description: String = "",
    /** Encima de sus filas. */
    val message: String = "",
    /** Un número junto a su icono; 0 si no lleva. */
    val badge: Int = 0,
    val badgeTooltip: String = "",
    val startsClosed: Boolean = false,
    /** Tiene un botón para plegarlo todo. */
    val collapses: Boolean = false,
    /** Ya se sabe si tiene algo dentro. */
    val isLoaded: Boolean = false,
    /** La que la dibuja, si es una página web y ya se ha visto. */
    val page: Long? = null,
)

data class CoreViewTree(val revision: Long, val rows: List<CoreViewRow>)

data class CoreViewRow(
    /** Por el que se habla de ella con la extensión. */
    val handle: String,
    val depth: Int,
    val label: String,
    /** Lo que se resalta del nombre. */
    val highlights: List<IntRange> = emptyList(),
    val description: String = "",
    val icon: CoreRowIcon? = null,
    /** El archivo del que habla, si habla de uno. */
    val path: String? = null,
    /** Null en las que no se despliegan. */
    val isOpen: Boolean? = null,
    /** Hace algo al pulsarla. */
    val runs: Boolean = false,
    /** De qué tipo es, para saber qué órdenes le tocan. */
    val context: String = "",
    val isChecked: Boolean? = null,
    /** Cómo leerla en voz alta, si no basta con su nombre. */
    val spoken: String = "",
)

sealed interface CoreRowIcon {
    /** Uno de los de VS Code, quizá con un color propio. */
    data class Named(val name: String, val color: Int? = null) : CoreRowIcon

    /** Archivos que solo están en Termux. */
    data class Files(val light: String, val dark: String) : CoreRowIcon

    /** El que dé el tema de iconos a un archivo o carpeta que se llama así. */
    data class OfFile(val name: String, val isFolder: Boolean) : CoreRowIcon
}

/** Una línea de lo que enseña una vista sin nada dentro. */
data class CoreWelcomeLine(val parts: List<Part>, val isButton: Boolean, val isEnabled: Boolean) {
    /** Con [link] lleva a una página, y con [call] ejecuta una orden. */
    data class Part(val text: String, val link: String? = null, val call: CoreExtensionCall? = null)
}

/** Lo que hace la persona en una vista. */
sealed interface CoreViewEvent {
    data class Shown(val isVisible: Boolean) : CoreViewEvent
    data class Folded(val handle: String, val isOpen: Boolean) : CoreViewEvent
    data object AllFolded : CoreViewEvent
    data class Selected(val handles: List<String>) : CoreViewEvent
    data class Checked(val handle: String, val isOn: Boolean) : CoreViewEvent
}

private fun ExtensionViewDto.toCore() =
    CoreExtensionView(id, name, description, message, badge.toInt(), badgeTooltip, startsClosed, collapses, isLoaded, page?.toLong())

internal fun ExtensionContainerDto.toCore() = CoreViewContainer(id, title, icon?.toCore(), views.map { it.toCore() })

private fun ExtensionRowDto.toCore() = CoreViewRow(
    handle = handle,
    depth = depth.toInt(),
    label = label,
    highlights = highlights.chunked(2).filter { it.size == 2 }.map { (from, to) -> from.toInt() until to.toInt() },
    description = description,
    icon = when (val icon = icon) {
        is ExtensionRowIcon.Named -> CoreRowIcon.Named(icon.name, icon.color?.toInt())
        is ExtensionRowIcon.Files -> CoreRowIcon.Files(icon.light, icon.dark)
        is ExtensionRowIcon.OfFile -> CoreRowIcon.OfFile(icon.name, icon.isFolder)
        null -> null
    },
    path = path,
    isOpen = isOpen,
    runs = runs,
    context = context,
    isChecked = isChecked,
    spoken = spoken,
)

internal fun ExtensionTreeDto.toCore() = CoreViewTree(revision.toLong(), rows.map { it.toCore() })

internal fun ExtensionWelcomeLineDto.toCore() =
    CoreWelcomeLine(parts.map { CoreWelcomeLine.Part(it.text, it.link, it.call?.toCore()) }, isButton, isEnabled)

internal fun CoreViewEvent.toDto(): ExtensionViewEvent = when (this) {
    is CoreViewEvent.Shown -> ExtensionViewEvent.Shown(isVisible)
    is CoreViewEvent.Folded -> ExtensionViewEvent.Folded(handle, isOpen)
    CoreViewEvent.AllFolded -> ExtensionViewEvent.AllFolded
    is CoreViewEvent.Selected -> ExtensionViewEvent.Selected(handles)
    is CoreViewEvent.Checked -> ExtensionViewEvent.Checked(handle, isOn)
}
