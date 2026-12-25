package dev.valcode.ide.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import dev.valcode.ide.theme.ValCodeTheme

/** Una sección de la barra lateral. Plegada solo ocupa su cabecera. */
internal class SidePane(
    val key: String,
    val isOpen: Boolean,
    /** La parte de la altura que se lleva de entrada, comparada con las demás. */
    val share: Float = 0.4f,
    val content: @Composable (Modifier) -> Unit,
)

/** Las secciones, una debajo de otra. Las abiertas se reparten la altura, y la raya que las separa se arrastra. */
@Composable
internal fun SidePanes(panes: List<SidePane>, modifier: Modifier = Modifier) {
    val colors = ValCodeTheme.colors
    var moved by rememberSaveable { mutableStateOf(emptyMap<String, Float>()) }
    var height by remember { mutableIntStateOf(1) }
    fun shareOf(pane: SidePane) = moved[pane.key] ?: pane.share

    Column(modifier.fillMaxSize().onSizeChanged { height = it.height.coerceAtLeast(1) }) {
        panes.forEachIndexed { index, pane ->
            key(pane.key) {
                if (index > 0) {
                    val above = panes.subList(0, index).lastOrNull { it.isOpen }
                    val below = panes.subList(index, panes.size).firstOrNull { it.isOpen }
                    val canMove = above != null && below != null
                    val drag = rememberDraggableState { delta ->
                        if (above == null || below == null) return@rememberDraggableState
                        val all = panes.filter { it.isOpen }.sumOf { shareOf(it).toDouble() }.toFloat()
                        val both = shareOf(above) + shareOf(below)
                        val least = (all * MIN_SHARE).coerceAtMost(both / 2)
                        val next = (shareOf(above) + delta / height * all).coerceIn(least, both - least)
                        moved = moved + mapOf(above.key to next, below.key to both - next)
                    }
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(if (canMove) 7.dp else 1.dp)
                            .draggable(drag, Orientation.Vertical, enabled = canMove),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.sideBarBorder))
                    }
                }
                pane.content(if (pane.isOpen) Modifier.weight(shareOf(pane)) else Modifier)
            }
        }
    }
}

private const val MIN_SHARE = 0.1f
