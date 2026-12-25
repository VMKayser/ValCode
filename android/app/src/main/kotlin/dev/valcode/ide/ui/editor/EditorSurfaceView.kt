package dev.valcode.ide.ui.editor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.PowerManager
import android.util.TypedValue
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.OverScroller
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import dev.valcode.ide.R
import dev.valcode.ide.bridge.CoreCellRect
import dev.valcode.ide.bridge.CoreDecoration
import dev.valcode.ide.bridge.CoreColorSample
import dev.valcode.ide.bridge.CoreEditorAction
import dev.valcode.ide.bridge.CoreExtensionKeyAnswer
import dev.valcode.ide.bridge.CoreFindQuery
import dev.valcode.ide.bridge.CoreFindStatus
import dev.valcode.ide.bridge.CoreLensAction
import dev.valcode.ide.bridge.CoreLensRow
import dev.valcode.ide.bridge.CoreLineNote
import dev.valcode.ide.bridge.CoreRenderedLine
import dev.valcode.ide.bridge.CoreOverviewQuery
import dev.valcode.ide.bridge.CoreSelectionEnd
import dev.valcode.ide.bridge.CoreSelectionEnds
import dev.valcode.ide.bridge.CoreStickyLine
import dev.valcode.ide.bridge.CoreStyledSpan
import dev.valcode.ide.bridge.CoreTextPosition
import dev.valcode.ide.bridge.CoreViewportFrame
import dev.valcode.ide.bridge.CoreViewportQuery
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.theme.IconText
import dev.valcode.ide.theme.ValCodeThemeTokens
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min


/** Ancho en celdas de la zona que responde al tocar el «⋯» de un bloque plegado. */
private const val FOLD_MARKER_CELLS = 4

/** Sitio que se deja libre arriba al mostrar una coincidencia: ahí está el cuadro de búsqueda. */
private const val FIND_WIDGET_CLEARANCE_DP = 96f

/** Lo que se ensancha el margen si hay iconos en él. */
private const val GUTTER_ICON_ROOM_DP = 10f
private const val MAX_GUTTER_ICON_DP = 19f

/** Lo que dice un trozo de texto que no es letra, sino una muestra de color: `STYLE_SWATCH` y `STYLE_ROUND` en Rust. */
private const val STYLE_SWATCH = 16
private const val STYLE_ROUND = 32

/** Su lado, en veces el tamaño de la letra. */
private const val SWATCH_EM = 0.8f
private const val SWATCH_BORDER_EM = 0.1f

/** Lo que se puede desplazar tras la línea más ancha, como en VS Code. */
private const val COLS_PAST_THE_END = 4

/** Lo que se veía de un documento: la posición arriba del todo y cuánto se había bajado de ella. */
class EditorScrollPosition(
    val line: Int,
    val colUtf16: Int,
    val rowsBelow: Float,
    val scrollXpx: Float,
)

/** Recuerda por dónde iba cada archivo al cambiar de pestaña, dividir, girar o cerrar la división. */
class EditorScrollMemory {
    private val byPane = mutableMapOf<Pair<Int, Long>, EditorScrollPosition>()

    /** El documento que se movió por última vez y su primera línea a la vista, desde 0. */
    var shown by mutableStateOf<Pair<Long, Int>?>(null)

    /** Por dónde va un documento, esté o no a la vista. */
    fun topLine(docId: Long): Int? = shown?.takeIf { it.first == docId }?.second ?: find(0, docId)?.line

    fun save(paneId: Int, docId: Long, position: EditorScrollPosition) {
        byPane[paneId to docId] = position
    }

    /** Un archivo recién llegado a este panel empieza donde estaba en el otro. */
    fun find(paneId: Int, docId: Long): EditorScrollPosition? =
        byPane[paneId to docId] ?: byPane.entries.firstOrNull { it.key.second == docId }?.value

    /** Lo que hay arriba del todo en cada panel y documento, para la próxima sesión. */
    fun topLines(): Map<Pair<Int, Long>, Int> = byPane.mapValues { it.value.line }

    fun returnTo(paneId: Int, docId: Long, topLine: Int) = save(paneId, docId, EditorScrollPosition(topLine, 0, 0f, 0f))

    /** Se cerró el panel [from] y sus pestañas pasan a [into]; lo que [into] ya recordaba manda. */
    fun mergePane(from: Int, into: Int) {
        for ((key, position) in byPane.filterKeys { it.first == from }) {
            byPane.remove(key)
            byPane.putIfAbsent(into to key.second, position)
        }
    }
}

private const val LENS_SEPARATOR = " | "

/** Lo que descansa el cursor antes de preguntar si su línea tiene arreglo. */
private const val FIX_DELAY_MS = 500L

/**
 * Hardware-accelerated 144Hz event-driven code editor view (Rules R-01 to R-04, R-07).
 *
 * - Zero full-document allocations in JVM (`R-01`)
 * - Single `getViewportFrame` FFI call per invalidated frame (`R-02`)
 * - El núcleo reparte el texto en filas y celdas; aquí solo se pasan a píxeles
 * - Zero heap allocations inside `onDraw()` (`R-03`)
 * - Zero idle GPU/CPU polling: cursor blink & invalidation run strictly on demand (`R-04`)
 */
class EditorSurfaceView(
    context: Context,
    private val coreClient: ValCodeCoreClient,
    private val paneId: Int,
    private val scrollMemory: EditorScrollMemory,
    val suggest: SuggestController,
    val help: CodeHelpController,
    val colorPick: ColorPickController,
    private val gutterImages: GutterImages,
) : View(context), EditorSurfaceHost {

    var onKeyCommandListener: ((KeyCommand) -> Unit)? = null
    var onChordHintListener: ((String?) -> Unit)? = null
    var onViewportStateListener: (
        (docId: Long, version: Long, line: Int, col: Int, symbol: String?, find: CoreFindStatus) -> Unit
    )? = null
    /** Con el punto de la ventana donde se pidió. */
    var onContextMenuRequested: ((xPx: Float, yPx: Float) -> Unit)? = null
    var onFontZoomDelta: ((deltaSp: Int) -> Unit)? = null
    var onBreakpointToggleListener: ((line0Based: Int) -> Unit)? = null

    /** A esas líneas les faltan CodeLens por pedir. */
    var onLensesNeeded: ((docId: Long, version: Long, lines: IntRange) -> Unit)? = null
    var onOccurrencesNeeded: ((docId: Long, version: Long, lines: IntRange) -> Unit)? = null
    var onInlayHintsNeeded: ((docId: Long, version: Long, lines: IntRange) -> Unit)? = null
    var onColorsNeeded: ((docId: Long, version: Long, lines: IntRange) -> Unit)? = null
    var onSemanticTokensNeeded: ((docId: Long, version: Long, lines: IntRange) -> Unit)? = null
    var onLensPicked: ((docId: Long, lens: Long) -> Unit)? = null

    private val keybindings = KeybindingEngine()
    private val desktopStrategy = DesktopInputStrategy(context, this, keybindings)
    private val touchStrategy = TouchInputStrategy(context, this)

    /** La del gesto en curso: la decide con qué se empezó. */
    private var touchedWith: EditorInputStrategy = desktopStrategy
    private var currentInputMode: InputMode = InputMode.DESKTOP

    /** Lo último que tocó el editor fue un dedo: hacen falta las gotas de la selección y las flechas de plegar. */
    private var isFingerInUse = false
    private val scroller = OverScroller(context)
    private val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager

    init {
        suggest.onAccepted = {
            revealCursor()
            // El teclado cree que aún compone la palabra que se acaba de completar.
            if (keyboardSuggestions) imm?.restartInput(this)
        }
        help.onChanged = ::invalidateFrameFromExternalMutation
        gutterImages.onLoaded = ::invalidate
    }

    fun askExtensions(ask: (keys: String) -> CoreExtensionKeyAnswer) {
        keybindings.askExtensions = ask
    }

    private val restartKeyboard = Runnable { imm?.restartInput(this) }
    private val lookForFix = Runnable { docId?.let(help::lookForFix) }
    private var docId: Long? = null
    private var docVersion: Long = -1L
    private var stickyScrollEnabled: Boolean = true
    private var wordWrap: Boolean = false

    /** Con ratón, las flechas de plegar solo se ven al pasar por el margen, como en VS Code. */
    private var isGutterHovered: Boolean = false
    private var keyboardSuggestions: Boolean = false

    /** El teclado en pantalla tiene una palabra a medias. */
    private var isComposing: Boolean = false
    private var tabSize: Int = 4
    private var fontSizeSp: Int = 14
    private var themeTokens: ValCodeThemeTokens? = null

    private var scrollXpx: Float = 0f

    /** Las columnas de la línea más ancha vista desde el último cambio del texto. */
    private var widestCols = 0
    private var scrollYpx: Float = 0f

    /** Dónde estaba el texto antes de que el editor encogiera y adónde lo llevó eso, o `NaN` si a ningún sitio. */
    private var scrollBeforeShrink = 0f
    private var scrollAfterShrink = Float.NaN
    private var frameDirty: Boolean = true

    /** Cambió el cuadro, y con él quizá el sitio de la lista de sugerencias. */
    private var isSuggestAnchorStale: Boolean = false
    private var cachedFrame: CoreViewportFrame? = null

    /** Lo de encima de las líneas de [cachedFrame], ya medido. */
    private var placedLenses: List<PlacedLens> = emptyList()

    /** Entraron o salieron filas: en el próximo cuadro, lo que está arriba tiene que seguir arriba. */
    private var keepsTopLine: Boolean = false

    /** Celdas por fila con que se pidió [cachedFrame]; 0 = sin ajuste de línea. */
    private var frameWrapCols: Int = 0

    /** Línea que hay que mostrar en el próximo cuadro, o -1. */
    private var pendingRevealLine: Int = -1

    /** Hay que dejar el cursor a la vista en el próximo cuadro. */
    private var pendingRevealCursor: Boolean = false
    private var revealCentered: Boolean = false
    private var revealOnlyIfChanged: Boolean = false

    private var findQuery: CoreFindQuery? = null
    private var lastReportedFind: CoreFindStatus = CoreFindStatus()
    private var lastStickyLines: List<CoreStickyLine> = emptyList()
    private var lastReportedTop = -1
    private var lastReportedTopOf = -1L
    private var lastReportedVersion: Long = -1L
    private var lastReportedLine: Int = -1
    private var lastReportedCol: Int = -1

    // Pre-allocated paints & geometry (Rule R-03: never allocate inside onDraw)
    private val baseTypeface: Typeface =
        runCatching { context.resources.getFont(R.font.jetbrains_mono_regular) }.getOrNull() ?: Typeface.MONOSPACE
    private val boldTypeface: Typeface =
        runCatching { context.resources.getFont(R.font.jetbrains_mono_bold) }.getOrNull() ?: Typeface.create(baseTypeface, Typeface.BOLD)
    private val italicTypeface: Typeface =
        runCatching { context.resources.getFont(R.font.jetbrains_mono_italic) }.getOrNull() ?: Typeface.create(baseTypeface, Typeface.ITALIC)
    private val boldItalicTypeface: Typeface = Typeface.create(baseTypeface, Typeface.BOLD_ITALIC)

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = baseTypeface }
    private val boldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = boldTypeface }
    private val italicPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = italicTypeface }
    private val boldItalicPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = boldItalicTypeface }
    private val swatchBorderPaint = Paint().apply { style = Paint.Style.STROKE }
    private val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val gutterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = baseTypeface
        textAlign = Paint.Align.RIGHT
    }
    /** Las opciones de encima de una línea, algo más pequeñas que el código. */
    private val lensPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = baseTypeface }
    private val lensIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = context.resources.getFont(R.font.codicon) }
    private val fillPaint = Paint()
    private val linePaint = Paint().apply { strokeWidth = 1f }
    private val diagPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f
    }
    private val cursorWidthPx = max(2f, 2f * context.resources.displayMetrics.density)
    private val tmpRect = RectF()
    private val squigglePath = Path()

    private val density = context.resources.displayMetrics.density
    private val framePaint = Paint().apply { style = Paint.Style.STROKE }
    private val bracketStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = max(1f, 1.2f * density)
    }
    private var charAdvancePx: Float = 18f
    private var lineHeightPx: Float = 40f
    private var baselineOffsetPx: Float = 28f
    private var gutterWidthPx: Float = 62f * density
    private val strip = ScrollStrip(this, density, scrollTo = { scrollToPx(scrollXpx, it) }) {
        frameDirty = true
        invalidate()
    }
    private val bottomBar = BottomBar(this, density, scrollTo = { scrollToPx(it, scrollYpx) })

    private var cursorVisible: Boolean = true
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val cursorBlinkRunnable = object : Runnable {
        override fun run() {
            if (!shouldBlinkCursor()) {
                cursorVisible = true
                return
            }
            cursorVisible = !cursorVisible
            invalidate()
            postDelayed(this, 530L)
        }
    }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        // El cursor ya indica el foco; el velo gris del sistema aclararía todo el fondo.
        defaultFocusHighlightEnabled = false
        applyFontMetrics()
    }

    fun bindState(
        newDocId: Long?,
        newDocVersion: Long,
        theme: ValCodeThemeTokens,
        fontSize: Int,
        tabSize: Int,
        minimap: Boolean,
        inputMode: InputMode = InputMode.DESKTOP,
        stickyScroll: Boolean = true,
        wordWrap: Boolean = false,
        keyboardSuggestions: Boolean = false,
        find: CoreFindQuery? = null,
    ) {
        val docChanged = docId != newDocId
        val versionChanged = docVersion != newDocVersion
        val fontChanged = fontSizeSp != fontSize
        val themeChanged = themeTokens != theme
        val layoutChanged = strip.hasMinimap != minimap ||
            stickyScrollEnabled != stickyScroll ||
            this.wordWrap != wordWrap ||
            findQuery != find ||
            this.tabSize != tabSize ||
            currentInputMode != inputMode

        if (docChanged) {
            saveScrollPosition()
            suggest.close()
            help.close()
            colorPick.close()
            help.forgetFix()
            newDocId?.let(coreClient::documentSeenAgain)
        }
        docId = newDocId
        docVersion = newDocVersion
        themeTokens = theme
        fontSizeSp = fontSize.coerceIn(8, 36)
        this.tabSize = tabSize.coerceIn(1, 16)
        strip.hasMinimap = minimap
        stickyScrollEnabled = stickyScroll
        this.wordWrap = wordWrap
        findQuery = find
        if (docChanged || this.keyboardSuggestions != keyboardSuggestions) {
            this.keyboardSuggestions = keyboardSuggestions
            isComposing = false
            imm?.restartInput(this)
        }
        if (currentInputMode != inputMode) {
            currentInputMode = inputMode
            isFingerInUse = inputMode == InputMode.TOUCH
        }

        if (docChanged) {
            scroller.abortAnimation()
            scrollXpx = 0f
            scrollYpx = 0f
            scrollAfterShrink = Float.NaN
            cachedFrame = null
            strip.forget()
            bottomBar.forget()
            widestCols = 0
            lastStickyLines = emptyList()
        }
        if (fontChanged) {
            val oldLineHeight = lineHeightPx
            applyFontMetrics()
            scrollYpx *= lineHeightPx / oldLineHeight
        }
        if (docChanged || versionChanged || fontChanged || themeChanged || layoutChanged) {
            frameDirty = true
            resetCursorBlink()
            invalidate()
        }
    }

    /**
     * El cursor o el texto cambiaron sin el teclado. Si no se le avisa, sigue con la palabra de antes, y
     * al aceptar su sugerencia cambiaría lo que ahora hay ahí. Un aviso basta para una ráfaga de cambios.
     */
    fun forgetKeyboardWord() {
        if (!keyboardSuggestions) return
        removeCallbacks(restartKeyboard)
        postDelayed(restartKeyboard, 80L)
    }

    /** La vista se retira y su documento puede estar cerrado: lo que aún le llegue ya no es para él. */
    fun release() {
        saveScrollPosition()
        docId = null
        cachedFrame = null
    }

    fun pauseTimers() {
        removeCallbacks(cursorBlinkRunnable)
        scroller.abortAnimation()
        cursorVisible = true
    }

    fun resumeTimersIfFocused() {
        if (shouldBlinkCursor()) {
            resetCursorBlink()
        }
    }

    fun invalidateFrameFromExternalMutation() {
        frameDirty = true
        resetCursorBlink()
        invalidate()
    }

    /** Lo de ese documento sigue en su sitio, con otros colores. */
    fun paintChanged(id: Long) {
        if (id == docId) invalidateFrameFromExternalMutation()
    }

    /** Las líneas de ese documento pueden ocupar otras filas: aparecieron CodeLens encima o algo dentro. */
    fun rowsChanged(id: Long? = docId) {
        if (id != docId) return
        // Desde arriba del todo se tiene que ver también lo que haya encima de la primera.
        keepsTopLine = scrollYpx > 0f
        invalidateFrameFromExternalMutation()
    }

    fun scrollToLine(targetLine: Int) {
        // La fila se busca al dibujar: aquí la vista puede seguir enlazada al documento anterior.
        pendingRevealLine = targetLine.coerceAtLeast(0)
        frameDirty = true
        resetCursorBlink()
        invalidate()
    }

    /**
     * Deja el cursor a la vista tras un cambio hecho fuera de aquí. [centered]: si no se veía, con
     * contexto alrededor y sin quedar bajo el cuadro de búsqueda. [onlyIfChanged]: solo si el
     * texto o la selección cambiaron desde el último cuadro.
     */
    fun revealCursor(centered: Boolean = false, onlyIfChanged: Boolean = false) {
        pendingRevealCursor = true
        revealCentered = centered
        revealOnlyIfChanged = onlyIfChanged
        invalidateFrameFromExternalMutation()
    }

    fun saveScrollPosition() {
        val id = docId ?: return
        val top = cachedFrame?.lines?.firstOrNull() ?: return
        val rowsBelow = scrollYpx / lineHeightPx - top.row
        val position = EditorScrollPosition(top.lineNumber, top.startColUtf16, rowsBelow, scrollXpx)
        scrollMemory.save(paneId, id, position)
    }

    private fun applyFontMetrics() {
        val px = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            fontSizeSp.toFloat(),
            context.resources.displayMetrics,
        )
        textPaint.textSize = px
        boldPaint.textSize = px
        italicPaint.textSize = px
        boldItalicPaint.textSize = px
        gutterPaint.textSize = px * 0.86f
        lensPaint.textSize = px * 0.9f
        lensIconPaint.textSize = px
        charAdvancePx = max(6f, textPaint.measureText("M"))
        val fm = textPaint.fontMetrics
        val rawHeight = fm.descent - fm.ascent
        lineHeightPx = ceil((rawHeight * 1.42f).toDouble()).toFloat().coerceAtLeast(18f)
        baselineOffsetPx = -fm.ascent + (lineHeightPx - rawHeight) * 0.5f
    }

    private fun shouldBlinkCursor(): Boolean {
        val powerSave = powerManager?.isPowerSaveMode == true
        return hasWindowFocus() && isFocused && !powerSave && docId != null
    }

    private fun resetCursorBlink() {
        removeCallbacks(cursorBlinkRunnable)
        cursorVisible = true
        if (shouldBlinkCursor()) {
            postDelayed(cursorBlinkRunnable, 530L)
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus && isFocused) {
            resetCursorBlink()
        } else {
            pauseTimers()
            invalidate()
        }
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (gainFocus && hasWindowFocus()) {
            resetCursorBlink()
        } else {
            suggest.close()
            help.close()
            colorPick.close()
            pauseTimers()
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        suggest.close()
        help.close()
        colorPick.close()
        help.forgetFix()
        removeCallbacks(lookForFix)
        pauseTimers()
        removeCallbacks(restartKeyboard)
        strip.forget()
        bottomBar.forget()
        saveScrollPosition()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        frameDirty = true
        val id = docId ?: return
        val frame = cachedFrame ?: return
        val cursorY = frame.primaryRow * lineHeightPx
        val cursorWasVisible = cursorY >= scrollYpx && cursorY < scrollYpx + oldh
        val isStillShifted = scrollYpx == scrollAfterShrink
        if (h > oldh && isStillShifted) {
            // Vuelve a caber: el texto regresa a donde estaba, salvo que se haya desplazado mientras tanto.
            scrollYpx = scrollBeforeShrink
            ensureCursorVisibleAfterAction(id)
            scrollAfterShrink = if (scrollYpx == scrollBeforeShrink) Float.NaN else scrollYpx
            invalidate()
        } else if (h in 1 until oldh && (isFocused || findQuery != null) && cursorWasVisible) {
            // Al abrirse el teclado o el cuadro de búsqueda el editor se encoge: que no tapen la línea
            // que se escribe ni la coincidencia.
            if (!isStillShifted) scrollBeforeShrink = scrollYpx
            ensureCursorVisibleAfterAction(id)
            if (scrollYpx != scrollBeforeShrink) scrollAfterShrink = scrollYpx
            invalidate()
        }
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = editorInputType(keyboardSuggestions)
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_NONE
        return ValCodeInputConnection(
            targetView = this,
            coreClient = coreClient,
            docId = docId,
            apply = { id, action ->
                // Al cambiar de pestaña, el teclado termina su palabra en el documento anterior.
                if (id == docId) applyOrSuggest(id, action) else coreClient.applyAction(id, action)
            },
            onAfterMutation = { typed ->
                if (typed) revealCursor() else invalidateFrameFromExternalMutation()
            },
        )
    }

    override fun onCheckIsTextEditor(): Boolean = true

    /**
     * El teclado en pantalla se queda con `Ctrl+Espacio`, `Ctrl+Z` y otros atajos si no se atienden antes que
     * él. También ve lo que se escribe en un teclado físico, y Gboard, recién activado, devuelve unas teclas
     * tarde y otras no: al escribir rápido salían cambiadas de orden. Solo se le dejan a quien le pide que
     * componga, que hace falta en japonés o chino.
     */
    override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean {
        val isShortcut = event.isCtrlPressed && !event.isAltPressed
        val isTyping = !keyboardSuggestions && !isComposing &&
            isTypingKey(keyCode, event.unicodeChar, event.isCtrlPressed, event.isMetaPressed)
        val isTaken = (isShortcut || isTyping) && event.action == KeyEvent.ACTION_DOWN && desktopStrategy.onKeyDown(event)
        return isTaken || super.onKeyPreIme(keyCode, event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (desktopStrategy.onKeyDown(event)) {
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (desktopStrategy.onGenericMotionEvent(event)) {
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        followMouse(event)
        if (strip.onTouchEvent(event) || bottomBar.onTouchEvent(event)) return true
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val pointer = Pointer.of(event)
            touchedWith = if (pointer == Pointer.MOUSE) desktopStrategy else touchStrategy
            if (isFingerInUse != (pointer == Pointer.FINGER)) {
                isFingerInUse = !isFingerInUse
                invalidate()
            }
        }
        return touchedWith.onTouchEvent(event) || super.onTouchEvent(event)
    }

    override fun onResolvePointerIcon(event: MotionEvent, pointerIndex: Int): PointerIcon? {
        return desktopStrategy.pointerIconFor(event)
    }

    // --- EditorSurfaceHost implementation ---

    override fun currentDocId(): Long? = docId

    override fun visibleLineCount(): Int = max(1, floor((height / lineHeightPx).toDouble()).toInt())

    override fun hitTest(xPx: Float, yPx: Float): CoreTextPosition {
        val id = docId ?: return CoreTextPosition(0, 0, 0)
        val row = floor((yPx + scrollYpx) / lineHeightPx).toInt().coerceAtLeast(0)
        val codeX = (xPx - gutterWidthPx + scrollXpx).coerceAtLeast(0f)
        val cell = floor(codeX / charAdvancePx + 0.35f).toInt()
        return coreClient.textPositionAt(id, row, cell, frameWrapCols)
    }

    override fun isOverGutter(xPx: Float): Boolean = xPx < gutterWidthPx

    override fun isOverBreakpointGutter(xPx: Float): Boolean = xPx in 0f..(gutterWidthPx - 14f * density)

    override fun isOverScrollbar(xPx: Float, yPx: Float): Boolean = strip.isOver(xPx) || bottomBar.isOver(xPx, yPx)

    override fun foldMarkerAt(xPx: Float, yPx: Float): Int? {
        val row = floor((yPx + scrollYpx) / lineHeightPx).toInt()
        val line = cachedFrame?.lines?.find { it.row == row } ?: return null
        val start = cellX(line.foldMarkerCell ?: return null)
        return line.lineNumber.takeIf { xPx in start..start + FOLD_MARKER_CELLS * charAdvancePx }
    }

    override fun isOverLens(xPx: Float, yPx: Float): Boolean = lensAt(xPx, yPx) != null

    override fun runLensAt(xPx: Float, yPx: Float): Boolean {
        val (line, action) = lensAt(xPx, yPx) ?: return false
        when (action) {
            is CoreLensAction.ResolveConflict ->
                dispatchCoreAction(CoreEditorAction.ResolveConflict(line, action.side, SystemClock.uptimeMillis()))
            CoreLensAction.CompareConflicts -> dispatchKeyCommand(KeyCommand.COMPARE_CONFLICTS)
            is CoreLensAction.Run -> docId?.let { onLensPicked?.invoke(it, action.lens) }
            CoreLensAction.Nothing -> return false
        }
        return true
    }

    override fun openStickyLineAt(xPx: Float, yPx: Float): Boolean {
        if (!stickyScrollEnabled || scrollYpx <= 0f || yPx < 0f || strip.isOver(xPx)) return false
        val header = lastStickyLines.getOrNull((yPx / lineHeightPx).toInt()) ?: return false
        scrollToLine(header.lineNumber)
        return true
    }

    override fun isOverColor(xPx: Float, yPx: Float): Boolean = colorAt(xPx, yPx) != null

    override fun openColorAt(xPx: Float, yPx: Float): Boolean {
        val id = docId ?: return false
        // Con el dedo vale también rozarla: mide poco más que una letra.
        val slack = if (isFingerInUse) charAdvancePx / 2f else 0f
        val sample = colorAt(xPx, yPx) ?: colorAt(xPx - slack, yPx) ?: colorAt(xPx + slack, yPx) ?: return false
        suggest.close()
        help.close()
        colorPick.open(id, sample)
        invalidateFrameFromExternalMutation()
        return true
    }

    private fun colorAt(xPx: Float, yPx: Float): CoreColorSample? {
        if (xPx < gutterWidthPx) return null
        val row = floor((yPx + scrollYpx) / lineHeightPx).toInt()
        val line = cachedFrame?.lines?.find { it.row == row } ?: return null
        // Se pregunta en cada movimiento del ratón: casi ninguna línea tiene.
        if (line.spans.none { it.styleFlags and STYLE_SWATCH != 0 }) return null
        return coreClient.colorAt(docId ?: return null, row, ((xPx - gutterWidthPx + scrollXpx) / charAdvancePx).toInt(), frameWrapCols)
    }

    private fun lensAt(xPx: Float, yPx: Float): Pair<Int, CoreLensAction>? {
        val row = floor((yPx + scrollYpx) / lineHeightPx).toInt()
        val lens = placedLenses.find { it.row == row } ?: return null
        val x = xPx - cellX(lens.cell)
        val target = lens.targets.find { x in it.left..it.right } ?: return null
        return (lens.line to target.action).takeIf { target.action != CoreLensAction.Nothing }
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        val overGutter = event.actionMasked != MotionEvent.ACTION_HOVER_EXIT && isOverGutter(event.x)
        if (overGutter != isGutterHovered) {
            isGutterHovered = overGutter
            invalidate()
        }
        followMouse(event)
        strip.onHoverEvent(event)
        bottomBar.onHoverEvent(event)
        return super.onHoverEvent(event)
    }

    /** Con el ratón en el editor se ven las barras. Al pulsar, Android dice que se fue y enseguida que toca. */
    private fun followMouse(event: MotionEvent) {
        val isInside = when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_EXIT, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> false
            else -> Pointer.of(event) == Pointer.MOUSE
        }
        strip.followMouse(isInside)
        bottomBar.followMouse(isInside)
    }

    override fun toggleBreakpointAtLine(line: Int) {
        onBreakpointToggleListener?.invoke(line.coerceAtLeast(0))
    }

    override fun flingScroll(velocityX: Float, velocityY: Float) {
        scroller.fling(
            scrollXpx.toInt(),
            scrollYpx.toInt(),
            velocityX.toInt(),
            velocityY.toInt(),
            0,
            maxScrollX().toInt(),
            0,
            maxScrollY().toInt(),
        )
        postInvalidateOnAnimation()
    }

    override fun cancelFling(): Boolean {
        val wasMoving = !scroller.isFinished
        scroller.abortAnimation()
        return wasMoving
    }

    override fun showSoftKeyboard() {
        requestEditorFocus()
        imm?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
    }

    override fun selectionEnds(): CoreSelectionEnds? = cachedFrame?.primarySelection

    override fun rowCenterY(row: Int): Float = (row + 0.5f) * lineHeightPx - scrollYpx

    override fun hitTestSelectionHandle(xPx: Float, yPx: Float): Int {
        if (!isFingerInUse) return 0
        val ends = selectionEnds() ?: return 0
        val radius = 22f * density
        val dropY = lineHeightPx * 0.5f + 8f * density
        val startDistance = hypot(xPx - cellX(ends.start.cell), yPx - rowCenterY(ends.start.row) - dropY)
        val endDistance = hypot(xPx - cellX(ends.end.cell), yPx - rowCenterY(ends.end.row) - dropY)
        return when {
            min(startDistance, endDistance) > radius -> 0
            startDistance < endDistance -> 1
            else -> 2
        }
    }

    private fun cellX(cell: Int): Float = gutterWidthPx - scrollXpx + cell * charAdvancePx

    private fun rowTop(row: Int): Float = row * lineHeightPx - scrollYpx

    private fun maxScrollX(): Float {
        if (frameWrapCols > 0) return 0f
        val codeWidth = width - gutterWidthPx - strip.width
        return max(0f, (widestCols + COLS_PAST_THE_END) * charAdvancePx - codeWidth)
    }

    private fun maxScrollY(): Float =
        max(0f, (cachedFrame?.totalRows ?: 1) * lineHeightPx - height * 0.5f)

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollXpx = scroller.currX.toFloat()
            scrollYpx = scroller.currY.toFloat()
            frameDirty = true
            postInvalidateOnAnimation()
        }
    }

    override fun dispatchCoreAction(action: CoreEditorAction) {
        val id = docId ?: return
        val sized = if (action is CoreEditorAction.MoveCursor) action.copy(wrapCols = frameWrapCols) else action
        ifDocumentOpen(Unit) {
            applyOrSuggest(id, sized)
            frameDirty = true
            ensureCursorVisibleAfterAction(id)
        }
        if (action is CoreEditorAction.MoveCursor || action is CoreEditorAction.ClickAt) forgetKeyboardWord()
        resetCursorBlink()
        invalidate()
    }

    /** Aplica [action], salvo que sea para la lista de sugerencias, y pone esta al día. */
    private fun applyOrSuggest(id: Long, action: CoreEditorAction) {
        if (suggest.takes(action) || help.takes(action)) return
        when (action) {
            is CoreEditorAction.SetComposing -> isComposing = action.text.isNotEmpty()
            is CoreEditorAction.TypeText, CoreEditorAction.FinishComposing -> isComposing = false
            else -> Unit
        }
        colorPick.close()
        docVersion = coreClient.applyAction(id, action)
        suggest.afterAction(id, action)
        help.afterAction(id, action)
    }

    /** Atiende las órdenes que, con la lista de sugerencias o un snippet a medias, significan otra cosa. */
    fun takesCommand(command: KeyCommand): Boolean {
        val id = docId ?: return false
        when (command) {
            KeyCommand.TRIGGER_COMPLETION -> {
                suggest.invoke(id)
                invalidateFrameFromExternalMutation()
            }
            KeyCommand.INDENT -> if (suggest.items.isNullOrEmpty()) {
                dispatchCoreAction(CoreEditorAction.Indent(SystemClock.uptimeMillis()))
            } else {
                suggest.accept(suggest.selected)
            }
            KeyCommand.TRIGGER_PARAMETER_HINTS -> help.invoke(id)
            KeyCommand.OUTDENT -> dispatchCoreAction(CoreEditorAction.Outdent(SystemClock.uptimeMillis()))
            else -> {
                suggest.close()
                colorPick.close()
                return false
            }
        }
        return true
    }

    override fun dispatchKeyCommand(command: KeyCommand) {
        onKeyCommandListener?.invoke(command)
    }

    override fun onChordHint(hint: String?) {
        onChordHintListener?.invoke(hint)
    }

    override fun scrollByPixels(dx: Float, dy: Float) {
        val nextX = (scrollXpx + dx).coerceIn(0f, maxScrollX())
        val nextY = (scrollYpx + dy).coerceIn(0f, maxScrollY())
        if (nextX != scrollXpx || nextY != scrollYpx) {
            scrollXpx = nextX
            scrollYpx = nextY
            frameDirty = true
            invalidate()
        }
    }

    /** Con una barra o el minimapa: el texto va detrás de lo que se arrastra, sin inercia. */
    private fun scrollToPx(x: Float, y: Float) {
        cancelFling()
        scrollXpx = x.coerceIn(0f, maxScrollX())
        scrollYpx = y.coerceIn(0f, maxScrollY())
        strip.scrolled(to = scrollYpx)
        bottomBar.scrolled(to = scrollXpx)
        frameDirty = true
        invalidate()
    }

    override fun adjustFontSize(deltaSp: Int) {
        onFontZoomDelta?.invoke(deltaSp)
    }

    override fun requestContextMenu(xPx: Float, yPx: Float) {
        val origin = IntArray(2)
        getLocationInWindow(origin)
        onContextMenuRequested?.invoke(origin[0] + xPx, origin[1] + yPx)
    }

    override fun requestEditorFocus() {
        if (!isFocused) {
            requestFocus()
        }
    }

    private fun wrapColsForWidth(): Int {
        if (!wordWrap) return 0
        val room = width - gutterWidthPx - strip.width - cursorWidthPx
        return max(1, floor(room / charAdvancePx).toInt())
    }

    private fun gutterWidthFor(frame: CoreViewportFrame): Float {
        val totalLines = frame.totalLines
        val digits = when {
            totalLines >= 100_000 -> 6
            totalLines >= 10_000 -> 5
            totalLines >= 1_000 -> 4
            else -> 3
        }
        val room = if (frame.hasGutterIcons) GUTTER_ICON_ROOM_DP * density else 0f
        return max(48f * density, (digits + 2.6f) * charAdvancePx) + room
    }

    /**
     * Pide al núcleo lo que se ve ahora. Una sola llamada por cuadro (R-02): solo repite si la
     * respuesta cambia las medidas (el margen al abrir otro archivo, o un salto más allá del final).
     */
    private fun refreshFrame(id: Long): CoreViewportFrame {
        val wrapCols = wrapColsForWidth()
        val top = cachedFrame?.lines?.firstOrNull()
        val saved = if (cachedFrame == null) scrollMemory.find(paneId, id) else null
        if (pendingRevealLine >= 0) {
            val row = coreClient.rowOfPosition(id, pendingRevealLine, 0, wrapCols)
            scrollYpx = max(0f, row * lineHeightPx - height * 0.3f)
            pendingRevealLine = -1
        } else if (saved != null) {
            val row = coreClient.rowOfPosition(id, saved.line, saved.colUtf16, wrapCols)
            scrollYpx = max(0f, (row + saved.rowsBelow) * lineHeightPx)
            scrollXpx = saved.scrollXpx
        } else if ((wrapCols != frameWrapCols || keepsTopLine) && top != null) {
            // Cambió el reparto en filas: lo que estaba arriba sigue arriba.
            val below = scrollYpx / lineHeightPx - top.row
            val row = coreClient.rowOfPosition(id, top.lineNumber, top.startColUtf16, wrapCols)
            if (row != top.row) {
                cancelFling()
                scrollYpx = max(0f, (row + below) * lineHeightPx)
            }
        }
        keepsTopLine = false
        if (wrapCols > 0) scrollXpx = 0f
        frameWrapCols = wrapCols

        val codeWidth = max(80f, width - gutterWidthPx - strip.width)
        val frame = coreClient.getViewportFrame(
            CoreViewportQuery(
                docId = id,
                firstRow = floor(scrollYpx / lineHeightPx).toInt(),
                visibleRows = visibleLineCount() + 2,
                firstVisualCol = floor(scrollXpx / charAdvancePx).toInt(),
                maxVisualCols = max(40, ceil(codeWidth / charAdvancePx).toInt() + 12),
                wrapCols = wrapCols,
                find = findQuery,
                overview = CoreOverviewQuery(height, lineHeightPx, strip.minMarkPx, strip.marksId, if (strip.minimapWidth > 0f) strip.minimapRowPx else 0f),
            ),
        )
        strip.take(frame.overview)
        val isSameText = cachedFrame?.docVersion == frame.docVersion
        widestCols = if (isSameText) max(widestCols, frame.maxLineCols) else frame.maxLineCols
        cachedFrame = frame
        frameDirty = frame.isHighlightPending
        if (frame.isHighlightPending) postInvalidateOnAnimation()

        val gutterWidth = gutterWidthFor(frame)
        val gutterChanged = gutterWidth != gutterWidthPx
        gutterWidthPx = gutterWidth
        isSuggestAnchorStale = true
        // Al dividir, el panel nuevo lee aquí por dónde iba este.
        saveScrollPosition()
        val pastEnd = scrollYpx > maxScrollY() || scrollXpx > maxScrollX()
        if (pastEnd) {
            scrollYpx = min(scrollYpx, maxScrollY())
            scrollXpx = min(scrollXpx, maxScrollX())
        }
        if (pastEnd || (gutterChanged && wordWrap)) return refreshFrame(id)
        gutterImages.fetch(frame.gutterIcons, sizePx = (2f * MAX_GUTTER_ICON_DP * density).toInt())
        placedLenses = if (frame.lenses.isEmpty()) emptyList() else frame.lenses.map(::place)
        if (frame.lines.isNotEmpty()) {
            val lines = frame.lines.first().lineNumber..frame.lines.last().lineNumber
            if (frame.needsCodeLenses) onLensesNeeded?.invoke(id, frame.docVersion, lines)
            if (frame.needsInlayHints) onInlayHintsNeeded?.invoke(id, frame.docVersion, lines)
            if (frame.needsColors) onColorsNeeded?.invoke(id, frame.docVersion, lines)
            if (frame.needsSemanticTokens) onSemanticTokensNeeded?.invoke(id, frame.docVersion, lines)
            if (frame.needsOccurrences) onOccurrencesNeeded?.invoke(id, frame.docVersion, lines)
        }
        return frame
    }

    private fun ensureCursorVisibleAfterAction(id: Long, centered: Boolean = false) {
        val frame = refreshFrame(id)

        val oldScrollX = scrollXpx
        val oldScrollY = scrollYpx
        val stickyClearance = if (stickyScrollEnabled && scrollYpx > 0f) {
            frame.stickyLines.size * lineHeightPx
        } else {
            0f
        }
        val clearance = if (centered && scrollYpx > 0f) {
            max(stickyClearance, min(FIND_WIDGET_CLEARANCE_DP * density, height * 0.3f))
        } else {
            stickyClearance
        }
        val cursorY = frame.primaryRow * lineHeightPx
        val isAbove = cursorY < scrollYpx + clearance
        val isBelow = cursorY + lineHeightPx > scrollYpx + height
        if (centered && (isAbove || isBelow)) {
            scrollYpx = (cursorY - max(clearance, height * 0.3f)).coerceIn(0f, maxScrollY())
        } else if (isAbove) {
            scrollYpx = max(0f, cursorY - clearance)
        } else if (isBelow) {
            scrollYpx = max(0f, cursorY + lineHeightPx - height)
        }
        if (frameWrapCols == 0) {
            val viewCodeWidth = max(120f, width - gutterWidthPx - strip.width)
            val cursorX = frame.primaryCell * charAdvancePx
            if (cursorX < scrollXpx) {
                scrollXpx = max(0f, cursorX - charAdvancePx * 4f)
            } else if (cursorX + charAdvancePx * 2f > scrollXpx + viewCodeWidth) {
                scrollXpx = (cursorX + charAdvancePx * 6f - viewCodeWidth).coerceIn(0f, maxScrollX())
            }
        }
        if (scrollYpx != oldScrollY || scrollXpx != oldScrollX) {
            frameDirty = true
        }
        reportStateIfNeeded(id, frame)
    }

    private fun reportStateIfNeeded(id: Long, frame: CoreViewportFrame) {
        val top = frame.lines.firstOrNull()?.lineNumber
        if (top != null && (top != lastReportedTop || id != lastReportedTopOf)) {
            lastReportedTop = top
            lastReportedTopOf = id
            scrollMemory.shown = id to top
        }
        if (frame.docVersion != lastReportedVersion ||
            frame.primaryLine != lastReportedLine ||
            frame.primaryVisualCol != lastReportedCol ||
            frame.findStatus != lastReportedFind
        ) {
            lastReportedFind = frame.findStatus
            lastReportedVersion = frame.docVersion
            lastReportedLine = frame.primaryLine
            lastReportedCol = frame.primaryVisualCol
            // Buscar arreglos cuesta una consulta al servidor: se espera a que el cursor descanse.
            help.forgetFix()
            removeCallbacks(lookForFix)
            postDelayed(lookForFix, FIX_DELAY_MS)
            onViewportStateListener?.invoke(
                id,
                frame.docVersion,
                frame.primaryLine + 1,
                frame.primaryVisualCol + 1,
                frame.breadcrumbSymbol,
                frame.findStatus,
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val theme = themeTokens ?: return
        val id = docId

        // Layer 1a: Editor Background
        fillPaint.color = theme.editorBg.toArgb()
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fillPaint)

        if (id == null) {
            return
        }

        if (pendingRevealCursor) {
            pendingRevealCursor = false
            val shownVersion = cachedFrame?.docVersion
            if (!revealOnlyIfChanged || (shownVersion != null && refreshFrame(id).docVersion != shownVersion)) {
                ensureCursorVisibleAfterAction(id, revealCentered)
            }
        }
        val fresh = cachedFrame.takeUnless { frameDirty }
        val frame = fresh ?: refreshFrame(id).also { reportStateIfNeeded(id, it) }
        if (isSuggestAnchorStale) {
            // Aquí y no en refreshFrame: antes de recolocar el texto, la línea puede quedar fuera un instante
            // (al abrirse el teclado, por ejemplo) y la lista se cerraría.
            isSuggestAnchorStale = false
            colorPick.follow(height) { row, cell -> SuggestAnchor(cellX(cell), rowTop(row), lineHeightPx) }
            if (help.isOpen || help.hasFix) help.follow(SuggestAnchor(cellX(frame.primaryCell), rowTop(frame.primaryRow), lineHeightPx), height)
            if (suggest.isOpen) {
                suggest.follow(SuggestAnchor(cellX(frame.primaryCell - suggest.wordCells), rowTop(frame.primaryRow), lineHeightPx), height)
            }
        }
        val codeLeft = gutterWidthPx
        val codeRight = width - strip.width

        canvas.save()
        canvas.clipRect(codeLeft, 0f, codeRight, height.toFloat())

        // Layer 1b: Active line highlight(s) & active DAP paused line
        val debugLine = frame.debugActiveLine ?: -1
        if (debugLine >= 0) {
            fillPaint.color = theme.warningFg.toArgb()
            fillPaint.alpha = 52
            for (i in frame.lines.indices) {
                val rl = frame.lines[i]
                if (rl.lineNumber != debugLine) continue
                val top = rowTop(rl.row)
                canvas.drawRect(codeLeft, top, codeRight, top + lineHeightPx, fillPaint)
            }
            fillPaint.alpha = 255
        }
        // Los bloques plegados se notan aunque no se mire el margen.
        fillPaint.color = theme.editorSelectionBg.toArgb()
        fillPaint.alpha = 72
        for (i in frame.lines.indices) {
            val rl = frame.lines[i]
            if (rl.foldState != 2 && rl.foldMarkerCell == null) continue
            val top = rowTop(rl.row)
            canvas.drawRect(codeLeft, top, codeRight, top + lineHeightPx, fillPaint)
        }
        fillPaint.alpha = 255
        fillPaint.color = theme.editorLineHighlightBg.toArgb()
        for (i in frame.cursors.indices) {
            val top = rowTop(frame.cursors[i].row)
            canvas.drawRect(codeLeft, top, codeRight, top + lineHeightPx, fillPaint)
        }
        val lineBorder = theme.editorLineHighlightBorder.toArgb()
        if (lineBorder != 0 && frame.selections.isEmpty()) {
            framePaint.color = lineBorder
            framePaint.strokeWidth = (if (theme.isHighContrast) 1f else 2f) * density
            val inset = framePaint.strokeWidth / 2f
            for (i in frame.cursors.indices) {
                val top = rowTop(frame.cursors[i].row)
                canvas.drawRect(codeLeft + inset, top + inset, codeRight - inset, top + lineHeightPx - inset, framePaint)
            }
        }

        // Layer 2: Selections
        fillPaint.color = theme.editorSelectionBg.toArgb()
        for (i in frame.selections.indices) {
            drawCells(canvas, frame.selections[i])
        }

        // Layer 3: Indent guides
        linePaint.color = theme.editorLineNumberFg.toArgb()
        linePaint.alpha = 55
        for (i in frame.lines.indices) {
            val rl = frame.lines[i]
            val top = rowTop(rl.row)
            val bottom = top + lineHeightPx
            for (j in rl.indentGuidesCols.indices) {
                val col = rl.indentGuidesCols[j]
                val x = cellX(col)
                if (x >= codeLeft && x <= codeRight) {
                    canvas.drawLine(x, top, x, bottom, linePaint)
                }
            }
        }
        linePaint.alpha = 255
        for (i in frame.highlights.indices) drawDecoration(canvas, frame.highlights[i], codeLeft, codeRight)
        for (i in frame.decorations.indices) drawDecoration(canvas, frame.decorations[i], codeLeft, codeRight)

        // Layer 4: Styled Text Runs (Zero heap allocation)
        val defaultFg = theme.editorFg.toArgb()
        for (i in frame.lines.indices) {
            val rl = frame.lines[i]
            val top = rowTop(rl.row)
            if (top + lineHeightPx < 0f || top > height) continue
            val baseline = top + baselineOffsetPx
            drawRenderedLine(canvas, rl, baseline, defaultFg)
            rl.foldMarkerCell?.let { drawFoldMarker(canvas, cellX(it), top + lineHeightPx * 0.55f) }
        }
        val selectionFg = theme.editorSelectionFg.toArgb()
        if (selectionFg != 0) {
            for (i in frame.selections.indices) drawSelectedText(canvas, frame, frame.selections[i], selectionFg)
        }
        for (i in frame.lineNotes.indices) drawLineNote(canvas, frame.lineNotes[i])
        for (i in placedLenses.indices) drawLens(canvas, placedLenses[i])

        // Layer 5: Snippet Tab Stops
        if (frame.snippetStops.isNotEmpty()) {
            fillPaint.color = theme.snippetStopBg.toArgb()
            for (i in frame.snippetStops.indices) drawCells(canvas, frame.snippetStops[i])
        }

        // Layer 5a: Matching Bracket Highlight
        if (frame.matchingBrackets.isNotEmpty()) {
            fillPaint.color = theme.focusBorder.toArgb()
            fillPaint.alpha = 46
            bracketStrokePaint.color = theme.focusBorder.toArgb()
            bracketStrokePaint.alpha = 190
            for (i in frame.matchingBrackets.indices) {
                val cells = frame.matchingBrackets[i]
                val top = rowTop(cells.row)
                tmpRect.set(cellX(cells.startCell), top + 1f, cellX(cells.endCell), top + lineHeightPx - 1f)
                canvas.drawRect(tmpRect, fillPaint)
                canvas.drawRect(tmpRect, bracketStrokePaint)
            }
            fillPaint.alpha = 255
        }

        // Layer 5b: LSP Diagnostic Wavy Squiggles (Zero-alloc reusable Path)
        diagPaint.strokeWidth = max(1.3f, 1.5f * density)
        for (i in frame.diagnostics.indices) {
            val d = frame.diagnostics[i]
            val top = rowTop(d.rect.row)
            if (top + lineHeightPx < 0f || top > height) continue
            diagPaint.color = when (d.severity) {
                1 -> theme.errorFg.toArgb()
                2 -> theme.warningFg.toArgb()
                else -> theme.focusBorder.toArgb()
            }
            val yBase = top + baselineOffsetPx + 2.5f * density
            val xStart = max(codeLeft, cellX(d.rect.startCell))
            val xEnd = min(codeRight, cellX(d.rect.endCell))
            if (xEnd > xStart) {
                val amp = 1.4f * density
                val step = 3.2f * density
                squigglePath.rewind()
                squigglePath.moveTo(xStart, yBase)
                var sx = xStart
                var up = true
                while (sx < xEnd) {
                    val nx = min(xEnd, sx + step)
                    val ny = if (up) yBase - amp else yBase + amp
                    squigglePath.lineTo(nx, ny)
                    sx = nx
                    up = !up
                }
                canvas.drawPath(squigglePath, diagPaint)
            }
        }

        // Layer 6: Cursors. Sin el foco no hay, como en VS Code: se vería dónde no se escribe.
        if (cursorVisible && isFocused) {
            fillPaint.color = theme.editorCursorFg.toArgb()
            for (i in frame.cursors.indices) {
                val cur = frame.cursors[i]
                val top = rowTop(cur.row)
                val x = cellX(cur.cell)
                if (x >= codeLeft - cursorWidthPx && x <= codeRight) {
                    canvas.drawRect(x, top + 2f, x + cursorWidthPx, top + lineHeightPx - 2f, fillPaint)
                }
            }
        }

        canvas.restore()

        // Layer 7b: Touch teardrop selection handles
        val selection = frame.primarySelection
        if (isFingerInUse && selection != null) {
            fillPaint.color = theme.focusBorder.toArgb()
            linePaint.color = theme.focusBorder.toArgb()
            drawSelectionHandle(canvas, selection.start, codeLeft, codeRight)
            drawSelectionHandle(canvas, selection.end, codeLeft, codeRight)
        }

        // Layer 8: Fixed Left Gutter (Line numbers + breakpoints + active debug marker + fold chevrons)
        fillPaint.color = theme.editorBg.toArgb()
        canvas.drawRect(0f, 0f, codeLeft, height.toFloat(), fillPaint)
        linePaint.color = theme.sideBarBorder.toArgb()
        canvas.drawLine(codeLeft - 1f, 0f, codeLeft - 1f, height.toFloat(), linePaint)

        val inactiveGutterFg = theme.editorLineNumberFg.toArgb()
        val activeGutterFg = theme.editorLineNumberActiveFg.toArgb()
        val foldReserve = 14f * density
        // Los puntos de interrupción y los iconos van en la misma columna.
        val glyphX = (if (frame.hasGutterIcons) 12f else 8f) * density
        for (i in frame.gutterIcons.indices) {
            val icon = frame.gutterIcons[i]
            val top = rowTop(icon.row)
            if (top + lineHeightPx < 0f || top > height) continue
            val image = gutterImages.find(icon.path) ?: continue
            val half = min(lineHeightPx, MAX_GUTTER_ICON_DP * density) * icon.scale / 2f
            val middle = top + lineHeightPx / 2f
            tmpRect.set(glyphX - half, middle - half, glyphX + half, middle + half)
            canvas.drawBitmap(image, null, tmpRect, imagePaint)
        }
        for (i in frame.lines.indices) {
            val rl = frame.lines[i]
            val top = rowTop(rl.row)
            if (top + lineHeightPx < 0f || top > height) continue
            val baseline = top + baselineOffsetPx
            val isActiveLine = rl.lineNumber == frame.primaryLine
            if (!rl.isContinuation) {
                gutterPaint.color = if (isActiveLine) activeGutterFg else inactiveGutterFg
                drawLineNumberNoAlloc(canvas, rl.lineNumber + 1, codeLeft - foldReserve, baseline)
            }

            if (rl.hasBreakpoint) {
                fillPaint.color = 0xFFE51400.toInt()
                canvas.drawCircle(glyphX, top + lineHeightPx * 0.5f, 4f * density, fillPaint)
            }
            if (rl.lineNumber == debugLine && !rl.isContinuation) {
                fillPaint.color = theme.warningFg.toArgb()
                canvas.drawCircle(glyphX, top + lineHeightPx * 0.5f, 2.5f * density, fillPaint)
            }

            if (rl.gitMarker != 0) {
                fillPaint.color = when (rl.gitMarker) {
                    1 -> theme.editorGutterAddedBg.toArgb()
                    2 -> theme.editorGutterModifiedBg.toArgb()
                    else -> theme.editorGutterDeletedBg.toArgb()
                }
                val barLeft = codeLeft - 4.5f * density
                val barRight = codeLeft - 1.5f * density
                if (rl.gitMarker == 3) {
                    canvas.drawRect(barLeft, top + lineHeightPx - 3f * density, barRight + 2f * density, top + lineHeightPx, fillPaint)
                } else {
                    canvas.drawRect(barLeft, top + 1f, barRight, top + lineHeightPx - 1f, fillPaint)
                }
            }

            val showsFoldArrow = rl.foldState == 2 ||
                (rl.foldState == 1 && (isFingerInUse || isGutterHovered))
            if (showsFoldArrow) {
                val cx = codeLeft - foldReserve * 0.5f
                val cy = top + lineHeightPx * 0.5f
                val half = 3.5f * density
                linePaint.color = inactiveGutterFg
                if (rl.foldState == 1) {
                    // Expanded 'v' chevron
                    canvas.drawLine(cx - half, cy - half * 0.4f, cx, cy + half * 0.6f, linePaint)
                    canvas.drawLine(cx, cy + half * 0.6f, cx + half, cy - half * 0.4f, linePaint)
                } else {
                    // Collapsed '>' chevron
                    canvas.drawLine(cx - half * 0.4f, cy - half, cx + half * 0.6f, cy, linePaint)
                    canvas.drawLine(cx + half * 0.6f, cy, cx - half * 0.4f, cy + half, linePaint)
                }
            }
        }

        // Layer 9: minimapa y barras de desplazamiento
        strip.place(scrollYpx, maxScrollY(), lineHeightPx)
        strip.draw(canvas, theme)
        bottomBar.place(scrollXpx, maxScrollX(), codeLeft, codeRight)
        bottomBar.draw(canvas, theme.scrollbarSlider)

        // Layer 7a: Sticky Scroll Enclosing Scope Header (occludes scrolled rows underneath)
        lastStickyLines = if (stickyScrollEnabled && scrollYpx > 0f && frame.stickyLines.isNotEmpty()) {
            frame.stickyLines
        } else {
            emptyList()
        }
        if (lastStickyLines.isNotEmpty()) {
            val stickyHeight = lastStickyLines.size * lineHeightPx
            fillPaint.color = theme.editorBg.toArgb()
            canvas.drawRect(0f, 0f, codeRight, stickyHeight, fillPaint)
            for (i in lastStickyLines.indices) {
                val sl = lastStickyLines[i]
                val top = i * lineHeightPx
                val baseline = top + baselineOffsetPx
                gutterPaint.color = inactiveGutterFg
                drawLineNumberNoAlloc(canvas, sl.lineNumber + 1, codeLeft - foldReserve, baseline)
                canvas.save()
                canvas.clipRect(codeLeft, top, codeRight, top + lineHeightPx)
                val lineStartX = codeLeft - scrollXpx
                drawStyledText(canvas, sl.text, sl.spans, sl.text.length.coerceAtMost(240), lineStartX, lineStartX, baseline, defaultFg, complex = true)
                canvas.restore()
            }
            linePaint.color = theme.sideBarBorder.toArgb()
            canvas.drawLine(codeLeft - 1f, 0f, codeLeft - 1f, stickyHeight, linePaint)
            canvas.drawLine(0f, stickyHeight, codeRight, stickyHeight, linePaint)
        }
    }

    private fun drawCells(canvas: Canvas, cells: CoreCellRect) {
        val top = rowTop(cells.row)
        canvas.drawRect(cellX(cells.startCell), top, cellX(cells.endCell), top + lineHeightPx, fillPaint)
    }

    private fun drawDecoration(canvas: Canvas, decoration: CoreDecoration, codeLeft: Float, codeRight: Float) {
        val top = rowTop(decoration.rect.row)
        val bottom = top + lineHeightPx
        val left = if (decoration.isWholeLine) codeLeft else cellX(decoration.rect.startCell)
        val right = if (decoration.isWholeLine) codeRight else cellX(decoration.rect.endCell)
        fillPaint.color = decoration.backgroundArgb
        canvas.drawRect(left, top, right, bottom, fillPaint)
        val sides = decoration.borderSides
        if (sides == 0) return
        linePaint.color = decoration.borderArgb
        val inset = linePaint.strokeWidth / 2f
        if (sides and 1 != 0) canvas.drawLine(left, top + inset, right, top + inset, linePaint)
        if (sides and 2 != 0) canvas.drawLine(right - inset, top, right - inset, bottom, linePaint)
        if (sides and 4 != 0) canvas.drawLine(left, bottom - inset, right, bottom - inset, linePaint)
        if (sides and 8 != 0) canvas.drawLine(left + inset, top, left + inset, bottom, linePaint)
    }

    private fun drawLineNote(canvas: Canvas, note: CoreLineNote) {
        val top = rowTop(note.row)
        val left = cellX(note.cell)
        val paint = pickPaintForStyle(note.styleFlags)
        val right = left + paint.measureText(note.text)
        if (note.styleFlags and STYLE_SWATCH != 0) {
            return drawTextBackground(canvas, note.backgroundArgb, note.fgArgb, note.styleFlags, left, right, top + baselineOffsetPx, paint)
        }
        fillPaint.color = note.backgroundArgb
        canvas.drawRect(left, top, right, top + lineHeightPx, fillPaint)
        paint.color = note.fgArgb
        canvas.drawText(note.text, left, top + baselineOffsetPx, paint)
        drawTextLines(canvas, note.styleFlags, note.fgArgb, left, right, top + baselineOffsetPx)
    }

    private fun drawLens(canvas: Canvas, lens: PlacedLens) {
        lensPaint.color = lens.argb
        lensIconPaint.color = lens.argb
        val left = cellX(lens.cell)
        val top = rowTop(lens.row)
        // Las letras de los iconos ocupan todo su alto: se centran en la fila en vez de ir sobre la línea base.
        val iconBaseline = top + (lineHeightPx - lensIconPaint.ascent() - lensIconPaint.descent()) / 2f
        for (i in lens.pieces.indices) {
            val piece = lens.pieces[i]
            if (piece.isIcon) {
                canvas.drawText(piece.text, left + piece.left, iconBaseline, lensIconPaint)
            } else {
                canvas.drawText(piece.text, left + piece.left, top + baselineOffsetPx, lensPaint)
            }
        }
    }

    /** Un trozo de texto o un icono, y dónde va desde el principio de lo escrito en su fila. */
    private class LensPiece(val text: String, val isIcon: Boolean, val left: Float)

    private class LensTarget(val left: Float, val right: Float, val action: CoreLensAction)

    private class PlacedLens(
        val row: Int,
        val line: Int,
        val cell: Int,
        val argb: Int,
        val pieces: List<LensPiece>,
        val targets: List<LensTarget>,
    )

    private fun place(lens: CoreLensRow): PlacedLens {
        val whole = place(lens, isShort = false)
        val room = width - gutterWidthPx - strip.width - lens.cell * charAdvancePx
        return if ((whole.targets.lastOrNull()?.right ?: 0f) <= room) whole else place(lens, isShort = true)
    }

    private fun place(lens: CoreLensRow, isShort: Boolean): PlacedLens {
        val pieces = ArrayList<LensPiece>()
        var x = 0f
        fun put(text: String, isIcon: Boolean) {
            if (text.isEmpty()) return
            pieces += LensPiece(text, isIcon, x)
            x += (if (isIcon) lensIconPaint else lensPaint).measureText(text)
        }
        // Cada opción llega hasta la mitad de la raya que la separa de la siguiente.
        val halfGap = lensPaint.measureText(LENS_SEPARATOR) / 2f
        val targets = lens.items.mapIndexed { index, item ->
            if (index > 0) put(LENS_SEPARATOR, isIcon = false)
            val left = x
            val title = IconText.parse(if (isShort) item.shortTitle else item.title)
            var from = 0
            for (icon in title.icons) {
                put(title.text.substring(from, icon.first), isIcon = false)
                put(title.text.substring(icon), isIcon = true)
                from = icon.last + 1
            }
            put(title.text.substring(from), isIcon = false)
            LensTarget(left - halfGap, x + halfGap, item.action)
        }
        return PlacedLens(lens.row, lens.line, lens.cell, lens.fgArgb, pieces, targets)
    }

    /** El subrayado y el tachado. */
    private fun drawTextLines(canvas: Canvas, styleFlags: Int, argb: Int, left: Float, right: Float, baselineY: Float) {
        if (styleFlags and (4 or 8) == 0) return
        linePaint.color = argb
        if (styleFlags and 4 != 0) canvas.drawLine(left, baselineY + 3f, right, baselineY + 3f, linePaint)
        val middle = baselineY + textPaint.ascent() * 0.3f
        if (styleFlags and 8 != 0) canvas.drawLine(left, middle, right, middle, linePaint)
    }

    private fun drawFoldMarker(canvas: Canvas, startX: Float, centerY: Float) {
        fillPaint.color = (themeTokens ?: return).editorLineNumberActiveFg.toArgb()
        for (dot in 1..3) {
            canvas.drawCircle(startX + (0.5f + dot * 0.6f) * charAdvancePx, centerY, 1.3f * density, fillPaint)
        }
    }

    private fun drawSelectionHandle(canvas: Canvas, end: CoreSelectionEnd, codeLeft: Float, codeRight: Float) {
        val radius = 7.5f * density
        val stem = 8f * density
        val x = cellX(end.cell)
        val bottom = rowTop(end.row) + lineHeightPx
        if (x in codeLeft..codeRight && bottom in 0f..(height + radius * 2f)) {
            canvas.drawLine(x, bottom, x, bottom + stem, linePaint)
            canvas.drawCircle(x, bottom + stem, radius, fillPaint)
        }
    }

    private fun drawRenderedLine(canvas: Canvas, line: CoreRenderedLine, baselineY: Float, defaultFg: Int) {
        val lineStartX = cellX(line.originCell)
        drawStyledText(canvas, line.text, line.spans, line.text.length, lineStartX, cellX(line.textCell), baselineY, defaultFg, line.hasComplexScripts)
    }

    /** Otra vez lo seleccionado, con el color que el tema quiere sobre ese fondo. */
    private fun drawSelectedText(canvas: Canvas, frame: CoreViewportFrame, cells: CoreCellRect, argb: Int) {
        val theme = themeTokens ?: return
        val top = rowTop(cells.row)
        for (i in frame.lines.indices) {
            val line = frame.lines[i]
            if (line.row != cells.row) continue
            canvas.save()
            canvas.clipRect(cellX(cells.startCell), top, cellX(cells.endCell), top + lineHeightPx)
            canvas.drawColor(theme.editorBg.toArgb())
            canvas.drawColor(theme.editorSelectionBg.toArgb())
            textPaint.color = argb
            val startX = cellX(line.textCell)
            drawSliceExpandingTabs(canvas, line.text, 0, line.text.length, startX, top + baselineOffsetPx, textPaint, cellX(line.originCell), line.hasComplexScripts)
            canvas.restore()
        }
    }

    /** Dibuja los primeros [len] caracteres con sus colores. Los tabuladores se cuentan desde [lineStartX]. */
    private fun drawStyledText(
        canvas: Canvas,
        text: String,
        spans: List<CoreStyledSpan>,
        len: Int,
        lineStartX: Float,
        startX: Float,
        baselineY: Float,
        defaultFg: Int,
        complex: Boolean,
    ) {
        var x = startX
        var pos = 0

        for (i in spans.indices) {
            val sp = spans[i]
            val s = sp.startColUtf16.coerceIn(pos, len)
            val e = sp.endColUtf16.coerceIn(s, len)
            if (s > pos) {
                textPaint.color = defaultFg
                x = drawSliceExpandingTabs(canvas, text, pos, s, x, baselineY, textPaint, lineStartX, complex)
            }
            if (e > s) {
                val p = pickPaintForStyle(sp.styleFlags)
                if (sp.bgArgb != 0) {
                    val width = if (complex) p.measureText(text, s, e) else (e - s) * charAdvancePx
                    drawTextBackground(canvas, sp.bgArgb, sp.fgArgb, sp.styleFlags, x, x + width, baselineY, p)
                }
                p.color = sp.fgArgb
                val nextX = drawSliceExpandingTabs(canvas, text, s, e, x, baselineY, p, lineStartX, complex)
                drawTextLines(canvas, sp.styleFlags, sp.fgArgb, x, nextX, baselineY)
                x = nextX
                pos = e
            }
        }

        if (pos < len) {
            textPaint.color = defaultFg
            drawSliceExpandingTabs(canvas, text, pos, len, x, baselineY, textPaint, lineStartX, complex)
        }
    }

    /** El fondo de un trozo de texto. Si es una muestra de color, un cuadro o un círculo en su centro, con el borde de [borderArgb]. */
    private fun drawTextBackground(canvas: Canvas, argb: Int, borderArgb: Int, styleFlags: Int, left: Float, right: Float, baselineY: Float, paint: Paint) {
        val top = baselineY + paint.ascent()
        val bottom = baselineY + paint.descent()
        fillPaint.color = argb
        if (styleFlags and STYLE_SWATCH == 0) return canvas.drawRect(left, top, right, bottom, fillPaint)
        val half = paint.textSize * SWATCH_EM / 2f
        val x = (left + right) / 2f
        val y = (top + bottom) / 2f
        if (styleFlags and STYLE_ROUND != 0) return canvas.drawCircle(x, y, half, fillPaint)
        canvas.drawRect(x - half, y - half, x + half, y + half, fillPaint)
        if (borderArgb == 0) return
        swatchBorderPaint.color = borderArgb
        swatchBorderPaint.strokeWidth = paint.textSize * SWATCH_BORDER_EM
        val inset = half - swatchBorderPaint.strokeWidth / 2f
        canvas.drawRect(x - inset, y - inset, x + inset, y + inset, swatchBorderPaint)
    }

    private fun drawSliceExpandingTabs(
        canvas: Canvas,
        text: String,
        start: Int,
        end: Int,
        startX: Float,
        baselineY: Float,
        paint: Paint,
        lineOriginX: Float,
        complex: Boolean,
    ): Float {
        if (!complex) {
            canvas.drawText(text, start, end, startX, baselineY, paint)
            return startX + (end - start) * charAdvancePx
        }
        var curX = startX
        var pos = start
        val tabWidthPx = tabSize.coerceAtLeast(1) * charAdvancePx
        while (pos < end) {
            val tabIdx = text.indexOf('\t', pos)
            if (tabIdx < 0 || tabIdx >= end) {
                canvas.drawText(text, pos, end, curX, baselineY, paint)
                curX += paint.measureText(text, pos, end)
                break
            }
            if (tabIdx > pos) {
                canvas.drawText(text, pos, tabIdx, curX, baselineY, paint)
                curX += paint.measureText(text, pos, tabIdx)
            }
            val relPx = (curX - lineOriginX).coerceAtLeast(0f)
            val stopIndex = floor(relPx / tabWidthPx + 0.01f).toInt() + 1
            curX = lineOriginX + stopIndex * tabWidthPx
            pos = tabIdx + 1
        }
        return curX
    }

    private fun pickPaintForStyle(styleFlags: Int): Paint {
        val bold = (styleFlags and 1) != 0
        val italic = (styleFlags and 2) != 0
        return when {
            bold && italic -> boldItalicPaint
            bold -> boldPaint
            italic -> italicPaint
            else -> textPaint
        }
    }

    private val lineNumDigitsBuf = CharArray(8)
    private fun drawLineNumberNoAlloc(canvas: Canvas, number: Int, rightX: Float, baselineY: Float) {
        var n = number.coerceAtLeast(0)
        var idx = lineNumDigitsBuf.size
        do {
            idx--
            lineNumDigitsBuf[idx] = ('0'.code + (n % 10)).toChar()
            n /= 10
        } while (n > 0 && idx > 0)
        canvas.drawText(lineNumDigitsBuf, idx, lineNumDigitsBuf.size - idx, rightX, baselineY, gutterPaint)
    }
}
