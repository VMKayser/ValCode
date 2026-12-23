package dev.valcode.ide.ui.workbench

/** Qué parte del panel inferior se ve. */
enum class PanelSpace {
    /** Editor y panel comparten el alto. */
    SHARED,

    /** Se escribe en el panel y no cabe nada más. */
    ALL,

    /** Se escribe en el editor: del panel quedan sus pestañas, para volver a él. */
    HEADER_ONLY,

    /** Ni eso cabe. */
    NONE,
}

/**
 * Cómo se reparte la ventana. Depende del espacio real (ya descontados las barras del sistema y el
 * teclado en pantalla), no del tipo de equipo: sirve igual para un teléfono, un plegable, una
 * tablet o ValCode en pantalla dividida.
 */
data class WorkbenchLayout(
    /** La barra lateral se desliza por encima del editor en vez de quitarle ancho. */
    val sidebarAsDrawer: Boolean,
    /** Sin sitio para la barra de actividades fija: va dentro del cajón. */
    val activityBarInDrawer: Boolean,
    /** Menú, título y estado resumidos. */
    val compactChrome: Boolean,
    val stackSplitEditors: Boolean,
    val showTitleBar: Boolean,
    val showTabs: Boolean,
    val showBreadcrumbs: Boolean,
    val showStatusBar: Boolean,
    val titleBarHeightDp: Int,
    val tabHeightDp: Int,
    val drawerWidthDp: Float,
    val maxPanelHeightDp: Float,
    val panelSpace: PanelSpace,
    /** Pestañas y botones del panel; sin sitio, manda lo que hay dentro. */
    val showPanelToolbars: Boolean,
) {
    companion object {
        private const val COMPACT_WIDTH_DP = 600f
        private const val DOCKED_SIDEBAR_MIN_WIDTH_DP = 720f

        /** Por debajo de esto (teléfono apaisado o teclado abierto) cada línea de código cuenta. */
        private const val SHORT_HEIGHT_DP = 420f
        private const val TINY_HEIGHT_DP = 260f

        /** [typingInPanel]: el teclado en pantalla está abierto para el panel y no para el editor. */
        fun resolve(
            widthDp: Float,
            heightDp: Float,
            touch: Boolean,
            keyboardOpen: Boolean = false,
            typingInPanel: Boolean = false,
        ): WorkbenchLayout {
            val compact = widthDp < COMPACT_WIDTH_DP
            val short = heightDp < SHORT_HEIGHT_DP
            val tiny = heightDp < TINY_HEIGHT_DP
            val titleHeight = if (touch) 44 else 34
            val tabHeight = if (touch) 40 else 35

            // Lo que rodea al par editor + panel; el panel deja al menos unas líneas de código,
            // salvo que no quepan: entonces manda el panel, que es lo que se acaba de abrir.
            val chrome = (if (tiny) 0 else titleHeight) + (if (short) 0 else STATUS_BAR_DP) + PANEL_SASH_DP
            val shared = (heightDp - chrome).coerceAtLeast(0f)
            // Con el teclado abierto en una pantalla baja, repartir deja una línea a cada uno.
            val panelSpace = when {
                !short || !keyboardOpen -> PanelSpace.SHARED
                typingInPanel -> PanelSpace.ALL
                tiny -> PanelSpace.NONE
                else -> PanelSpace.HEADER_ONLY
            }
            val maxPanel = if (panelSpace == PanelSpace.ALL) shared + PANEL_SASH_DP else (shared - (if (tiny) 0 else tabHeight) - MIN_EDITOR_DP).coerceAtLeast(minOf(shared, MIN_PANEL_DP))

            return WorkbenchLayout(
                sidebarAsDrawer = widthDp < DOCKED_SIDEBAR_MIN_WIDTH_DP,
                activityBarInDrawer = compact,
                compactChrome = compact,
                stackSplitEditors = compact,
                showTitleBar = !tiny,
                showTabs = !tiny && panelSpace != PanelSpace.ALL,
                showBreadcrumbs = !short,
                showStatusBar = !short,
                titleBarHeightDp = titleHeight,
                tabHeightDp = tabHeight,
                drawerWidthDp = (widthDp * 0.86f).coerceAtMost(360f),
                maxPanelHeightDp = maxPanel,
                panelSpace = panelSpace,
                showPanelToolbars = !(tiny && panelSpace == PanelSpace.ALL),
            )
        }

        private const val STATUS_BAR_DP = 25
        private const val PANEL_SASH_DP = 8
        private const val MIN_EDITOR_DP = 80f
        private const val MIN_PANEL_DP = 160f
    }
}
