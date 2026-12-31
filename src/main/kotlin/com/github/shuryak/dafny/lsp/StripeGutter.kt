package com.github.shuryak.dafny.lsp

import com.github.shuryak.dafny.editor.VerificationStripe
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.editor.event.VisibleAreaListener
import com.intellij.openapi.editor.markup.ActiveGutterRenderer
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.LineMarkerRendererEx
import com.intellij.openapi.editor.markup.LineMarkerRendererEx.Position
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.project.DumbAware
import com.intellij.util.ui.JBUI
import java.awt.Color
import java.awt.Component
import java.awt.Graphics
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent

// A color run may cover many declarations. Give each its own hover and click target.
internal fun splitStripes(ranges: Set<StripeRange>, starts: List<Int>): Set<StripeRange> {
    if (starts.isEmpty()) return ranges
    return buildSet {
        for (range in ranges) {
            var first = range.first
            var i = starts.binarySearch(first).let { if (it < 0) -it - 1 else it + 1 }
            while (i < starts.size && starts[i] <= range.last) {
                add(range.copy(first = first, last = starts[i] - 1))
                first = starts[i++]
            }
            add(range.copy(first = first))
        }
    }
}

internal class StripeHover(private val gutter: Component?) : MouseAdapter() {
    private var pointer: Point? = null
    private var painted: Rectangle? = null
    private var left = 0
    private var width = 0

    init {
        gutter?.addMouseListener(this)
        gutter?.addMouseMotionListener(this)
    }

    fun isHovered(bounds: Rectangle): Boolean {
        left = bounds.x
        width = bounds.width
        if (pointer?.let(bounds::contains) != true) return false
        painted = Rectangle(bounds)
        return true
    }

    override fun mouseMoved(e: MouseEvent) {
        if (e.x !in left until left + width) return clear()
        pointer = e.point
        if (painted?.contains(e.point) == true) return
        painted = null
        repaintLane()
    }

    override fun mouseEntered(e: MouseEvent) = mouseMoved(e)
    override fun mouseExited(e: MouseEvent) = clear()
    override fun mouseDragged(e: MouseEvent) = clear()

    fun clear() {
        if (pointer == null) return
        pointer = null
        painted = null
        repaintLane()
    }

    private fun repaintLane() {
        gutter?.repaint(left, 0, width, gutter.height)
    }

    fun dispose() {
        gutter?.removeMouseListener(this)
        gutter?.removeMouseMotionListener(this)
    }
}

internal class StripeRenderer(
    val range: StripeRange,
    private val hover: StripeHover,
    private val click: (StripeRange, Int) -> Unit,
) : ActiveGutterRenderer, LineMarkerRendererEx, DumbAware {
    private val bounds = Rectangle()

    override fun getPosition() = Position.LEFT
    override fun getAccessibleName() = "Dafny — ${range.stripe.label}"
    override fun getTooltipText() = "$accessibleName. Click to inspect"

    override fun paint(editor: Editor, g: Graphics, r: Rectangle) =
        paintSegment(g, r, editor.colorsScheme.getColor(range.stripe.key) ?: range.stripe.color)

    internal fun paintSegment(g: Graphics, r: Rectangle, color: Color = range.stripe.color) {
        bounds.setBounds(r)
        if (r.isEmpty) return
        val width = minOf(r.width, JBUI.scale(if (hover.isHovered(r)) 6 else 3))
        val previous = g.color
        g.color = color
        g.fillRect(r.x + (r.width - width) / 2, r.y, width, r.height)
        g.color = previous
    }

    // IntelliJ checks the vertical range. Restrict the horizontal hit area to our slot.
    internal fun accepts(event: MouseEvent) =
        !event.isPopupTrigger && (event.button == MouseEvent.NOBUTTON || event.button == MouseEvent.BUTTON1) &&
            bounds.contains(event.point)

    override fun canDoAction(editor: Editor, e: MouseEvent) = accepts(e)

    override fun doAction(editor: Editor, e: MouseEvent) {
        if (!accepts(e) || e.button != MouseEvent.BUTTON1 || editor.isDisposed) return
        val line = editor.xyToLogicalPosition(Point(0, e.y)).line.coerceIn(range.first, range.last)
        e.consume()
        click(range, line)
    }
}

internal class StripeGutter(private val editor: Editor, private val inspect: (Int) -> Unit) {
    private val document = editor.document
    private val hover = StripeHover(editor.gutter as? Component)
    private val scroll = VisibleAreaListener { hover.clear() }
    private val markers = mutableMapOf<StripeRange, RangeHighlighter>()

    // Reserve the native left slot throughout this editor's lifetime, including
    // the interval between a document edit and the next verification snapshot.
    private var slot = marker(0, 0).apply { lineMarkerRenderer = EmptySlot }

    init {
        editor.scrollingModel.addVisibleAreaListener(scroll)
    }

    private fun marker(start: Int, end: Int) = editor.markupModel.addRangeHighlighter(
        start, end, HighlighterLayer.ADDITIONAL_SYNTAX, null, HighlighterTargetArea.LINES_IN_RANGE
    )

    fun update(ranges: Set<StripeRange>) {
        if (!slot.isValid) slot = marker(0, 0).apply { lineMarkerRenderer = EmptySlot }
        markers.entries.removeIf { (range, marker) ->
            val remove = !marker.isValid || range !in ranges
            if (remove) marker.dispose()
            remove
        }
        for (range in ranges) {
            if (range.first >= document.lineCount) continue
            val start = document.getLineStartOffset(range.first)
            val end = document.getLineEndOffset(minOf(range.last, document.lineCount - 1))
            val existing = markers[range]
            if (existing != null && existing.startOffset == start && existing.endOffset == end) continue
            existing?.dispose()
            markers[range] = marker(start, end).apply {
                lineMarkerRenderer = StripeRenderer(range, hover, ::select)
            }
        }
    }

    private fun select(range: StripeRange, line: Int) {
        if (range !in markers || line !in 0 until document.lineCount) return
        val target = if (range.stripe == VerificationStripe.CONTEXT) {
            markers.keys.firstOrNull {
                it.stripe == VerificationStripe.ERROR && (it.first == range.last + 1 || it.last == range.first - 1)
            }?.first ?: line
        } else line
        val start = document.getLineStartOffset(target)
        val end = document.getLineEndOffset(target)
        val text = document.charsSequence
        val offset = (start until end).firstOrNull { !text[it].isWhitespace() } ?: start
        editor.caretModel.moveToOffset(offset)
        editor.scrollingModel.scrollToCaret(ScrollType.MAKE_VISIBLE)
        inspect(target)
    }

    fun dispose() {
        editor.scrollingModel.removeVisibleAreaListener(scroll)
        hover.dispose()
        markers.values.forEach { it.dispose() }
        slot.dispose()
    }

    private object EmptySlot : LineMarkerRendererEx, DumbAware {
        override fun getPosition() = Position.LEFT
        override fun paint(editor: Editor, g: Graphics, r: Rectangle) = Unit
    }
}
