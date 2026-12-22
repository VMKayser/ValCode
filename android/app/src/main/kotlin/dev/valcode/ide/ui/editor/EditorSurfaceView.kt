package dev.valcode.ide.ui.editor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.PowerManager
import android.text.InputType
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.OverScroller
import androidx.compose.ui.graphics.toArgb
import dev.valcode.ide.R
import dev.valcode.ide.bridge.CoreEditorAction
import dev.valcode.ide.bridge.CoreRenderedLine
import dev.valcode.ide.bridge.CoreStickyLine
import dev.valcode.ide.bridge.CoreViewportFrame
import dev.valcode.ide.bridge.CoreViewportQuery
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.theme.ValCodeThemeTokens
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Por debajo de este ancho (un teléfono en vertical) el minimapa le quita sitio al código. */
private const val MINIMAP_MIN_WIDTH_DP = 480f

/**
 * Hardware-accelerated 144Hz event-driven code editor view (Rules R-01 to R-04, R-07).
 *
 * - Zero full-document allocations in JVM (`R-01`)
 * - Single `getViewportFrame` FFI call per invalidated frame (`R-02`)
 * - Zero heap allocations inside `onDraw()` (`R-03`)
 * - Zero idle GPU/CPU polling: cursor blink & invalidation run strictly on demand (`R-04`)
 */
class EditorSurfaceView(
    context: Context,
    private val coreClient: ValCodeCoreClient,
) : View(context), EditorSurfaceHost {

    var onKeyCommandListener: ((KeyCommand) -> Unit)? = null
    var onChordHintListener: ((String?) -> Unit)? = null
    var onViewportStateListener: ((docId: Long, version: Long, line: Int, col: Int, symbol: String?) -> Unit)? = null
    var onContextMenuRequested: ((xPx: Float, yPx: Float) -> Unit)? = null
    var onFontZoomDelta: ((deltaSp: Int) -> Unit)? = null
    var onBreakpointToggleListener: ((line0Based: Int) -> Unit)? = null

    private val desktopStrategy = DesktopInputStrategy(context, this)
    private val touchStrategy = TouchInputStrategy(context, this, desktopStrategy)
    private var currentInputMode: InputMode = InputMode.DESKTOP
    private var inputStrategy: EditorInputStrategy = desktopStrategy
    private val scroller = OverScroller(context)
    private val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager

    private var docId: Long? = null
    private var docVersion: Long = -1L
    private var minimapEnabled: Boolean = true
    private var stickyScrollEnabled: Boolean = true
    private var tabSize: Int = 4
    private var fontSizeSp: Int = 14
    private var themeTokens: ValCodeThemeTokens? = null

    private var scrollXpx: Float = 0f
    private var scrollYpx: Float = 0f
    private var frameDirty: Boolean = true
    private var cachedFrame: CoreViewportFrame? = null
    private var lastStickyLines: List<CoreStickyLine> = emptyList()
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
    private val gutterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = baseTypeface
        textAlign = Paint.Align.RIGHT
    }
    private val fillPaint = Paint()
    private val linePaint = Paint().apply { strokeWidth = 1f }
    private val diagPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f
    }
    private val tmpRect = RectF()
    private val squigglePath = Path()

    private val density = context.resources.displayMetrics.density
    private val bracketStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = max(1f, 1.2f * density)
    }
    private var charAdvancePx: Float = 18f
    private var lineHeightPx: Float = 40f
    private var baselineOffsetPx: Float = 28f
    private var gutterWidthPx: Float = 62f * density
    private val minimapWidthPx: Float get() = if (minimapEnabled && width > MINIMAP_MIN_WIDTH_DP * density) 68f * density else 0f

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
    ) {
        val docChanged = docId != newDocId
        val versionChanged = docVersion != newDocVersion
        val fontChanged = fontSizeSp != fontSize
        val themeChanged = themeTokens != theme
        val layoutChanged = minimapEnabled != minimap ||
            stickyScrollEnabled != stickyScroll ||
            this.tabSize != tabSize ||
            currentInputMode != inputMode

        docId = newDocId
        docVersion = newDocVersion
        themeTokens = theme
        fontSizeSp = fontSize.coerceIn(8, 36)
        this.tabSize = tabSize.coerceIn(1, 16)
        minimapEnabled = minimap
        stickyScrollEnabled = stickyScroll
        currentInputMode = if (inputMode == InputMode.TOUCH) InputMode.TOUCH else InputMode.DESKTOP
        inputStrategy = if (currentInputMode == InputMode.TOUCH) touchStrategy else desktopStrategy

        if (docChanged) {
            scroller.abortAnimation()
            scrollXpx = 0f
            scrollYpx = 0f
            cachedFrame = null
            lastStickyLines = emptyList()
        }
        if (fontChanged) {
            applyFontMetrics()
        }
        if (docChanged || versionChanged || fontChanged || themeChanged || layoutChanged) {
            frameDirty = true
            resetCursorBlink()
            invalidate()
        }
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

    fun scrollToLine(targetLine: Int) {
        val targetY = max(0f, targetLine * lineHeightPx - height * 0.3f)
        val maxY = max(0f, ((cachedFrame?.totalLines ?: (targetLine + 1)) * lineHeightPx) - height * 0.5f)
        scrollYpx = targetY.coerceIn(0f, maxY)
        frameDirty = true
        resetCursorBlink()
        invalidate()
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
            pauseTimers()
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        pauseTimers()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        frameDirty = true
        val id = docId ?: return
        val frame = cachedFrame ?: return
        val cursorY = frame.primaryLine * lineHeightPx
        val cursorWasVisible = cursorY >= scrollYpx && cursorY < scrollYpx + oldh
        // Al abrirse el teclado en pantalla el editor se encoge: que no tape la línea que se escribe.
        if (h in 1 until oldh && isFocused && cursorWasVisible) {
            ensureCursorVisibleAfterAction(id)
            invalidate()
        }
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_NONE
        return ValCodeInputConnection(
            targetView = this,
            coreClient = coreClient,
            docIdProvider = { docId },
            onAfterMutation = {
                frameDirty = true
                resetCursorBlink()
                invalidate()
            },
        )
    }

    override fun onCheckIsTextEditor(): Boolean = true

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (inputStrategy.onKeyDown(event)) {
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (inputStrategy.onKeyUp(event)) {
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (inputStrategy.onGenericMotionEvent(event)) {
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN &&
            stickyScrollEnabled &&
            scrollYpx > 0f &&
            lastStickyLines.isNotEmpty()
        ) {
            val stickyHeight = lastStickyLines.size * lineHeightPx
            val codeRight = width - minimapWidthPx
            if (event.y >= 0f && event.y < stickyHeight && event.x < codeRight) {
                val idx = floor((event.y / lineHeightPx).toDouble()).toInt()
                    .coerceIn(0, lastStickyLines.size - 1)
                scrollToLine(lastStickyLines[idx].lineNumber)
                return true
            }
        }
        if (inputStrategy.onTouchEvent(event)) {
            return true
        }
        return super.onTouchEvent(event)
    }

    override fun onResolvePointerIcon(event: MotionEvent, pointerIndex: Int): PointerIcon? {
        return inputStrategy.pointerIconFor(event) ?: super.onResolvePointerIcon(event, pointerIndex)
    }

    // --- EditorSurfaceHost implementation ---

    override fun currentDocId(): Long? = docId

    override fun visibleLineCount(): Int = max(1, floor((height / lineHeightPx).toDouble()).toInt())

    override fun hitTestLineAndCol(xPx: Float, yPx: Float): Pair<Int, Int> {
        val total = cachedFrame?.totalLines ?: 1
        val line = floor(((yPx + scrollYpx) / lineHeightPx).toDouble()).toInt().coerceIn(0, max(0, total - 1))
        val codeX = (xPx - gutterWidthPx + scrollXpx).coerceAtLeast(0f)
        val col = floor((codeX / charAdvancePx + 0.35f).toDouble()).toInt().coerceAtLeast(0)
        return line to col
    }

    override fun isOverGutter(xPx: Float): Boolean = xPx < gutterWidthPx

    override fun isOverBreakpointGutter(xPx: Float): Boolean = xPx in 0f..(gutterWidthPx - 14f * density)

    override fun isOverMinimap(xPx: Float): Boolean {
        val mm = minimapWidthPx
        return mm > 0f && xPx >= (width - mm)
    }

    override fun toggleBreakpointAtLine(line: Int) {
        onBreakpointToggleListener?.invoke(line.coerceAtLeast(0))
    }

    override fun flingScroll(velocityX: Float, velocityY: Float) {
        val maxY = max(0f, ((cachedFrame?.totalLines ?: 1) * lineHeightPx) - height * 0.5f).toInt()
        val maxX = max(0f, ((cachedFrame?.maxLineCols ?: 80) * charAdvancePx) - (width - gutterWidthPx - minimapWidthPx) * 0.7f).toInt()
        scroller.fling(
            scrollXpx.toInt(),
            scrollYpx.toInt(),
            velocityX.toInt(),
            velocityY.toInt(),
            0,
            maxX,
            0,
            maxY,
        )
        postInvalidateOnAnimation()
    }

    override fun cancelFling() {
        if (!scroller.isFinished) {
            scroller.abortAnimation()
        }
    }

    override fun showSoftKeyboard() {
        requestEditorFocus()
        imm?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
    }

    override fun getSelectionEndpoints(): Pair<Pair<Int, Int>, Pair<Int, Int>>? {
        val sels = cachedFrame?.selections
        if (sels.isNullOrEmpty()) return null
        val first = sels.first()
        val last = sels.last()
        return (first.line to first.startColUtf16) to (last.line to last.endColUtf16)
    }

    override fun hitTestSelectionHandle(xPx: Float, yPx: Float): Int {
        if (currentInputMode != InputMode.TOUCH) return 0
        val endpoints = getSelectionEndpoints() ?: return 0
        val radius = 22f * density
        val startCx = gutterWidthPx - scrollXpx + endpoints.first.second * charAdvancePx
        val startCy = (endpoints.first.first + 1) * lineHeightPx - scrollYpx + 8f * density
        if (hypot(xPx - startCx, yPx - startCy) <= radius) return 1

        val endCx = gutterWidthPx - scrollXpx + endpoints.second.second * charAdvancePx
        val endCy = (endpoints.second.first + 1) * lineHeightPx - scrollYpx + 8f * density
        if (hypot(xPx - endCx, yPx - endCy) <= radius) return 2
        return 0
    }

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
        docVersion = coreClient.applyAction(id, action)
        frameDirty = true
        ensureCursorVisibleAfterAction(id)
        resetCursorBlink()
        invalidate()
    }

    override fun dispatchKeyCommand(command: KeyCommand) {
        onKeyCommandListener?.invoke(command)
    }

    override fun onChordHint(hint: String?) {
        onChordHintListener?.invoke(hint)
    }

    override fun scrollByPixels(dx: Float, dy: Float) {
        val maxY = max(0f, ((cachedFrame?.totalLines ?: 1) * lineHeightPx) - height * 0.5f)
        val maxX = max(0f, ((cachedFrame?.maxLineCols ?: 80) * charAdvancePx) - (width - gutterWidthPx - minimapWidthPx) * 0.7f)
        val nextX = (scrollXpx + dx).coerceIn(0f, maxX)
        val nextY = (scrollYpx + dy).coerceIn(0f, maxY)
        if (nextX != scrollXpx || nextY != scrollYpx) {
            scrollXpx = nextX
            scrollYpx = nextY
            frameDirty = true
            invalidate()
        }
    }

    override fun adjustFontSize(deltaSp: Int) {
        onFontZoomDelta?.invoke(deltaSp)
    }

    override fun requestContextMenu(xPx: Float, yPx: Float) {
        onContextMenuRequested?.invoke(xPx, yPx)
    }

    override fun requestEditorFocus() {
        if (!isFocused) {
            requestFocus()
        }
    }

    private fun ensureCursorVisibleAfterAction(id: Long) {
        val firstLine = max(0, floor((scrollYpx / lineHeightPx).toDouble()).toInt())
        val visLines = visibleLineCount() + 2
        val firstVisCol = max(0, floor((scrollXpx / charAdvancePx).toDouble()).toInt())
        val maxVisCols = max(40, ceil(((width - gutterWidthPx - minimapWidthPx) / charAdvancePx).toDouble()).toInt() + 8)
        val frame = coreClient.getViewportFrame(
            CoreViewportQuery(
                docId = id,
                firstLine = firstLine,
                visibleLines = visLines,
                firstVisualCol = firstVisCol,
                maxVisualCols = maxVisCols,
                includeMinimap = minimapEnabled,
            ),
        )
        cachedFrame = frame
        frameDirty = false

        val oldScrollY = scrollYpx
        val stickyClearance = if (stickyScrollEnabled && scrollYpx > 0f) {
            frame.stickyLines.size * lineHeightPx
        } else {
            0f
        }
        val cursorY = frame.primaryLine * lineHeightPx
        if (cursorY < scrollYpx + stickyClearance) {
            scrollYpx = max(0f, cursorY - stickyClearance)
        } else if (cursorY + lineHeightPx > scrollYpx + height) {
            scrollYpx = max(0f, cursorY + lineHeightPx - height)
        }
        val viewCodeWidth = max(120f, width - gutterWidthPx - minimapWidthPx)
        val cursorX = frame.primaryVisualCol * charAdvancePx
        if (cursorX < scrollXpx) {
            scrollXpx = max(0f, cursorX - charAdvancePx * 4f)
        } else if (cursorX + charAdvancePx * 2f > scrollXpx + viewCodeWidth) {
            scrollXpx = max(0f, cursorX + charAdvancePx * 6f - viewCodeWidth)
        }
        if (scrollYpx != oldScrollY) {
            frameDirty = true
        }
        reportStateIfNeeded(id, frame)
    }

    private fun reportStateIfNeeded(id: Long, frame: CoreViewportFrame) {
        if (frame.docVersion != lastReportedVersion ||
            frame.primaryLine != lastReportedLine ||
            frame.primaryVisualCol != lastReportedCol
        ) {
            lastReportedVersion = frame.docVersion
            lastReportedLine = frame.primaryLine
            lastReportedCol = frame.primaryVisualCol
            onViewportStateListener?.invoke(
                id,
                frame.docVersion,
                frame.primaryLine + 1,
                frame.primaryVisualCol + 1,
                frame.breadcrumbSymbol,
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

        val firstLine = max(0, floor((scrollYpx / lineHeightPx).toDouble()).toInt())
        val visLines = visibleLineCount() + 2
        val firstVisCol = max(0, floor((scrollXpx / charAdvancePx).toDouble()).toInt())
        val mmWidth = minimapWidthPx
        val codeAreaWidth = max(80f, width - gutterWidthPx - mmWidth)
        val maxVisCols = max(40, ceil((codeAreaWidth / charAdvancePx).toDouble()).toInt() + 12)

        val frame = if (!frameDirty && cachedFrame != null) {
            cachedFrame!!
        } else {
            val fresh = coreClient.getViewportFrame(
                CoreViewportQuery(
                    docId = id,
                    firstLine = firstLine,
                    visibleLines = visLines,
                    firstVisualCol = firstVisCol,
                    maxVisualCols = maxVisCols,
                    includeMinimap = mmWidth > 0f,
                ),
            )
            cachedFrame = fresh
            frameDirty = false
            reportStateIfNeeded(id, fresh)
            fresh
        }

        // Size gutter dynamically to fit total line digits (no allocations)
        val digits = when {
            frame.totalLines >= 100_000 -> 6
            frame.totalLines >= 10_000 -> 5
            frame.totalLines >= 1_000 -> 4
            else -> 3
        }
        gutterWidthPx = max(48f * density, (digits + 2.6f) * charAdvancePx)
        val codeLeft = gutterWidthPx
        val codeRight = width - mmWidth

        canvas.save()
        canvas.clipRect(codeLeft, 0f, codeRight, height.toFloat())

        // Layer 1b: Active line highlight(s) & active DAP paused line
        frame.debugActiveLine?.let { dbgLine ->
            val top = dbgLine * lineHeightPx - scrollYpx
            if (top + lineHeightPx >= 0f && top <= height) {
                fillPaint.color = theme.warningFg.toArgb()
                fillPaint.alpha = 52
                canvas.drawRect(codeLeft, top, codeRight, top + lineHeightPx, fillPaint)
                fillPaint.alpha = 255
            }
        }
        fillPaint.color = theme.editorLineHighlightBg.toArgb()
        for (i in frame.cursors.indices) {
            val cur = frame.cursors[i]
            val top = cur.line * lineHeightPx - scrollYpx
            if (top + lineHeightPx >= 0f && top <= height) {
                canvas.drawRect(codeLeft, top, codeRight, top + lineHeightPx, fillPaint)
            }
        }

        // Layer 2a: Find matches
        fillPaint.color = theme.focusBorder.toArgb()
        fillPaint.alpha = 72
        for (i in frame.findMatches.indices) {
            val m = frame.findMatches[i]
            val top = m.line * lineHeightPx - scrollYpx
            val left = codeLeft - scrollXpx + m.startColUtf16 * charAdvancePx
            val right = codeLeft - scrollXpx + m.endColUtf16 * charAdvancePx
            canvas.drawRect(left, top, right, top + lineHeightPx, fillPaint)
        }
        fillPaint.alpha = 255

        // Layer 2b: Selections
        fillPaint.color = theme.editorSelectionBg.toArgb()
        for (i in frame.selections.indices) {
            val s = frame.selections[i]
            val top = s.line * lineHeightPx - scrollYpx
            val left = codeLeft - scrollXpx + s.startColUtf16 * charAdvancePx
            val right = codeLeft - scrollXpx + s.endColUtf16 * charAdvancePx
            canvas.drawRect(left, top, right, top + lineHeightPx, fillPaint)
        }

        // Layer 3: Indent guides
        linePaint.color = theme.editorLineNumberFg.toArgb()
        linePaint.alpha = 55
        for (i in frame.lines.indices) {
            val rl = frame.lines[i]
            val top = rl.lineNumber * lineHeightPx - scrollYpx
            val bottom = top + lineHeightPx
            for (j in rl.indentGuidesCols.indices) {
                val col = rl.indentGuidesCols[j]
                val x = codeLeft - scrollXpx + col * charAdvancePx
                if (x >= codeLeft && x <= codeRight) {
                    canvas.drawLine(x, top, x, bottom, linePaint)
                }
            }
        }
        linePaint.alpha = 255

        // Layer 4: Styled Text Runs (Zero heap allocation)
        val defaultFg = theme.editorFg.toArgb()
        for (i in frame.lines.indices) {
            val rl = frame.lines[i]
            val top = rl.lineNumber * lineHeightPx - scrollYpx
            if (top + lineHeightPx < 0f || top > height) continue
            val baseline = top + baselineOffsetPx
            drawRenderedLine(canvas, rl, codeLeft - scrollXpx, baseline, defaultFg)
        }

        // Layer 5a: Matching Bracket Highlight
        frame.matchingBracket?.let { mb ->
            fillPaint.color = theme.focusBorder.toArgb()
            fillPaint.alpha = 46
            bracketStrokePaint.color = theme.focusBorder.toArgb()
            bracketStrokePaint.alpha = 190
            drawBracketCell(canvas, mb.openLine, mb.openColUtf16, codeLeft, codeRight)
            drawBracketCell(canvas, mb.closeLine, mb.closeColUtf16, codeLeft, codeRight)
            fillPaint.alpha = 255
        }

        // Layer 5b: LSP Diagnostic Wavy Squiggles (Zero-alloc reusable Path)
        diagPaint.strokeWidth = max(1.3f, 1.5f * density)
        for (i in frame.diagnostics.indices) {
            val d = frame.diagnostics[i]
            val top = d.line * lineHeightPx - scrollYpx
            if (top + lineHeightPx < 0f || top > height) continue
            diagPaint.color = when (d.severity) {
                1 -> theme.errorFg.toArgb()
                2 -> theme.warningFg.toArgb()
                else -> theme.focusBorder.toArgb()
            }
            val yBase = top + baselineOffsetPx + 2.5f * density
            val xStart = max(codeLeft, codeLeft - scrollXpx + d.startColUtf16 * charAdvancePx)
            val xEnd = min(codeRight, max(xStart + charAdvancePx, codeLeft - scrollXpx + d.endColUtf16 * charAdvancePx))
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

        // Layer 6: Cursors
        if (cursorVisible) {
            fillPaint.color = theme.editorCursorFg.toArgb()
            val cursorWidth = max(2f, 2f * density)
            for (i in frame.cursors.indices) {
                val cur = frame.cursors[i]
                val top = cur.line * lineHeightPx - scrollYpx
                val x = codeLeft - scrollXpx + cur.visualCol * charAdvancePx
                if (x >= codeLeft - cursorWidth && x <= codeRight) {
                    canvas.drawRect(x, top + 2f, x + cursorWidth, top + lineHeightPx - 2f, fillPaint)
                }
            }
        }

        canvas.restore()

        // Layer 7b: Touch teardrop selection handles (ONLY in InputMode.TOUCH with active selection)
        if (currentInputMode == InputMode.TOUCH && frame.selections.isNotEmpty()) {
            val firstSel = frame.selections.first()
            val lastSel = frame.selections.last()
            val handleRadius = 7.5f * density
            val stemOffset = 8f * density
            fillPaint.color = theme.focusBorder.toArgb()
            linePaint.color = theme.focusBorder.toArgb()

            val sx = codeLeft - scrollXpx + firstSel.startColUtf16 * charAdvancePx
            val sBottomY = (firstSel.line + 1) * lineHeightPx - scrollYpx
            if (sx in codeLeft..codeRight && sBottomY in 0f..(height + handleRadius * 2f)) {
                canvas.drawLine(sx, sBottomY, sx, sBottomY + stemOffset, linePaint)
                canvas.drawCircle(sx, sBottomY + stemOffset, handleRadius, fillPaint)
            }

            val ex = codeLeft - scrollXpx + lastSel.endColUtf16 * charAdvancePx
            val eBottomY = (lastSel.line + 1) * lineHeightPx - scrollYpx
            if (ex in codeLeft..codeRight && eBottomY in 0f..(height + handleRadius * 2f)) {
                canvas.drawLine(ex, eBottomY, ex, eBottomY + stemOffset, linePaint)
                canvas.drawCircle(ex, eBottomY + stemOffset, handleRadius, fillPaint)
            }
        }

        // Layer 8: Fixed Left Gutter (Line numbers + breakpoints + active debug marker + fold chevrons)
        fillPaint.color = theme.editorBg.toArgb()
        canvas.drawRect(0f, 0f, codeLeft, height.toFloat(), fillPaint)
        linePaint.color = theme.sideBarBorder.toArgb()
        canvas.drawLine(codeLeft - 1f, 0f, codeLeft - 1f, height.toFloat(), linePaint)

        val inactiveGutterFg = theme.editorLineNumberFg.toArgb()
        val activeGutterFg = theme.editorLineNumberActiveFg.toArgb()
        val foldReserve = 14f * density
        for (i in frame.lines.indices) {
            val rl = frame.lines[i]
            val top = rl.lineNumber * lineHeightPx - scrollYpx
            if (top + lineHeightPx < 0f || top > height) continue
            val baseline = top + baselineOffsetPx
            val isActiveLine = rl.lineNumber == frame.primaryLine
            gutterPaint.color = if (isActiveLine) activeGutterFg else inactiveGutterFg
            drawLineNumberNoAlloc(canvas, rl.lineNumber + 1, codeLeft - foldReserve, baseline)

            if (rl.hasBreakpoint) {
                fillPaint.color = 0xFFE51400.toInt()
                canvas.drawCircle(8f * density, top + lineHeightPx * 0.5f, 4f * density, fillPaint)
            }
            if (frame.debugActiveLine == rl.lineNumber) {
                fillPaint.color = theme.warningFg.toArgb()
                canvas.drawCircle(8f * density, top + lineHeightPx * 0.5f, 2.5f * density, fillPaint)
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

            if (rl.foldState != 0) {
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

        // Layer 9: Optional Minimap on the right
        if (mmWidth > 0f) {
            val mmLeft = width - mmWidth
            fillPaint.color = theme.editorBg.toArgb()
            canvas.drawRect(mmLeft, 0f, width.toFloat(), height.toFloat(), fillPaint)
            linePaint.color = theme.sideBarBorder.toArgb()
            canvas.drawLine(mmLeft, 0f, mmLeft, height.toFloat(), linePaint)

            val rowStepY = max(2f, 2.5f * density)
            val colScaleX = (mmWidth - 6f * density) / 64f
            for (i in frame.minimapRows.indices) {
                val row = frame.minimapRows[i]
                val y = i * rowStepY
                if (y > height) break
                val mask = row.densityMask
                if (mask == 0L) continue
                fillPaint.color = row.dominantArgb
                fillPaint.alpha = 140
                var c = 0
                while (c < 64) {
                    if (((mask ushr c) and 1L) != 0L) {
                        var runEnd = c + 1
                        while (runEnd < 64 && ((mask ushr runEnd) and 1L) != 0L) {
                            runEnd++
                        }
                        tmpRect.set(
                            mmLeft + 3f * density + c * colScaleX,
                            y,
                            mmLeft + 3f * density + runEnd * colScaleX,
                            y + rowStepY - 0.8f,
                        )
                        canvas.drawRect(tmpRect, fillPaint)
                        c = runEnd
                    } else {
                        c++
                    }
                }
            }
            fillPaint.alpha = 255
        }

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
                textPaint.color = defaultFg
                drawSliceExpandingTabs(
                    canvas = canvas,
                    text = sl.text,
                    start = 0,
                    end = sl.text.length.coerceAtMost(240),
                    startX = codeLeft - scrollXpx,
                    baselineY = baseline,
                    paint = textPaint,
                    lineOriginX = codeLeft - scrollXpx,
                    complex = true,
                )
                canvas.restore()
            }
            linePaint.color = theme.sideBarBorder.toArgb()
            canvas.drawLine(codeLeft - 1f, 0f, codeLeft - 1f, stickyHeight, linePaint)
            canvas.drawLine(0f, stickyHeight, codeRight, stickyHeight, linePaint)
        }
    }

    private fun drawBracketCell(
        canvas: Canvas,
        line: Int,
        colUtf16: Int,
        codeLeft: Float,
        codeRight: Float,
    ) {
        val top = line * lineHeightPx - scrollYpx
        if (top + lineHeightPx < 0f || top > height) return
        val left = codeLeft - scrollXpx + colUtf16 * charAdvancePx
        val right = left + charAdvancePx
        if (right < codeLeft || left > codeRight) return
        tmpRect.set(left, top + 1f, right, top + lineHeightPx - 1f)
        canvas.drawRect(tmpRect, fillPaint)
        canvas.drawRect(tmpRect, bracketStrokePaint)
    }

    private fun drawRenderedLine(
        canvas: Canvas,
        line: CoreRenderedLine,
        lineStartX: Float,
        baselineY: Float,
        defaultFg: Int,
    ) {
        val text = line.text
        val len = text.length
        if (len == 0) return

        var x = lineStartX + line.horizontalOffsetUtf16 * charAdvancePx
        var pos = 0

        for (i in line.spans.indices) {
            val sp = line.spans[i]
            val s = sp.startColUtf16.coerceIn(pos, len)
            val e = sp.endColUtf16.coerceIn(s, len)
            if (s > pos) {
                textPaint.color = defaultFg
                x = drawSliceExpandingTabs(canvas, text, pos, s, x, baselineY, textPaint, lineStartX, line.hasComplexScripts)
            }
            if (e > s) {
                val p = pickPaintForStyle(sp.styleFlags)
                p.color = sp.fgArgb
                val nextX = drawSliceExpandingTabs(canvas, text, s, e, x, baselineY, p, lineStartX, line.hasComplexScripts)
                if ((sp.styleFlags and 4) != 0) {
                    linePaint.color = sp.fgArgb
                    canvas.drawLine(x, baselineY + 3f, nextX, baselineY + 3f, linePaint)
                }
                x = nextX
                pos = e
            }
        }

        if (pos < len) {
            textPaint.color = defaultFg
            drawSliceExpandingTabs(canvas, text, pos, len, x, baselineY, textPaint, lineStartX, line.hasComplexScripts)
        }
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
            val stopIndex = floor((relPx / tabWidthPx).toDouble()).toInt() + 1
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
