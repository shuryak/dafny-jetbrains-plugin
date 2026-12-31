package com.github.shuryak.dafny.lsp

import com.github.shuryak.dafny.editor.VerificationStripe
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.markup.LineMarkerRendererEx
import java.awt.Color
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.lang.reflect.Proxy
import javax.swing.JPanel
import javax.swing.SwingUtilities
import org.junit.Assert.*
import org.junit.Test

class DafnyGutterTest {
    private val bounds = Rectangle(4, 20, 12, 40)
    private val range = StripeRange(2, 4, VerificationStripe.CONTEXT)

    private fun editor(disposed: Boolean = false) = Proxy.newProxyInstance(
        Editor::class.java.classLoader, arrayOf(Editor::class.java)
    ) { _, method, args ->
        when (method.name) {
            "isDisposed" -> disposed
            "xyToLogicalPosition" -> LogicalPosition((args.single() as Point).y / 10, 0)
            else -> error("Unexpected editor call: $method")
        }
    } as Editor

    private fun JPanel.event(x: Int, y: Int, button: Int = MouseEvent.BUTTON1, popup: Boolean = false,
                             id: Int = MouseEvent.MOUSE_RELEASED) =
        MouseEvent(this, id, 1L, 0, x, y, 1, popup, button)

    @Test fun onlyPrimaryClicksInThePaintedLaneReachTheSelectedDeclaration() = SwingUtilities.invokeAndWait {
        val gutter = JPanel()
        val clicks = mutableListOf<Pair<StripeRange, Int>>()
        val hover = StripeHover(gutter)
        val renderer = StripeRenderer(range, hover) { segment, line -> clicks.add(segment to line) }
        val editor = editor()
        val graphics = BufferedImage(24, 80, BufferedImage.TYPE_INT_ARGB).createGraphics()
        try {
            assertFalse(renderer.canDoAction(editor, gutter.event(6, 30)))
            renderer.paintSegment(graphics, bounds)
            val move = gutter.event(6, 30, MouseEvent.NOBUTTON, id = MouseEvent.MOUSE_MOVED)
            assertTrue(renderer.canDoAction(editor, move))
            renderer.doAction(editor, move)
            assertFalse(move.isConsumed)
            for (event in listOf(gutter.event(3, 20), gutter.event(16, 20), gutter.event(4, 19), gutter.event(4, 60),
                gutter.event(6, 30, MouseEvent.BUTTON2), gutter.event(6, 30, MouseEvent.BUTTON3),
                gutter.event(6, 30, popup = true))) {
                assertFalse(renderer.canDoAction(editor, event))
                renderer.doAction(editor, event)
                assertFalse(event.isConsumed)
            }
            val disposed = gutter.event(6, 30)
            renderer.doAction(editor(disposed = true), disposed)
            assertFalse(disposed.isConsumed)
            assertTrue(clicks.isEmpty())
            for (event in listOf(gutter.event(4, 20), gutter.event(8, 35), gutter.event(15, 59))) {
                renderer.doAction(editor, event)
                assertTrue(event.isConsumed)
            }
            assertEquals(listOf(range to 2, range to 3, range to 4), clicks)
            renderer.paintSegment(graphics, Rectangle(0, 0, 2, 10))
            assertFalse(renderer.canDoAction(editor, gutter.event(6, 30)))
        } finally {
            graphics.dispose()
            hover.dispose()
        }
    }

    @Test fun splitHoverDoesNotLeakAcrossEditorsOrSurviveDraggingAndDisposal() = SwingUtilities.invokeAndWait {
        val left = JPanel()
        val right = JPanel()
        val first = StripeHover(left)
        val second = StripeHover(right)
        try {
            assertFalse(first.isHovered(bounds))
            assertFalse(second.isHovered(bounds))
            left.dispatchEvent(left.event(6, 30, MouseEvent.NOBUTTON, id = MouseEvent.MOUSE_MOVED))
            assertTrue(first.isHovered(bounds))
            assertFalse(second.isHovered(bounds))
            left.dispatchEvent(left.event(6, 30, MouseEvent.NOBUTTON, id = MouseEvent.MOUSE_DRAGGED))
            assertFalse(first.isHovered(bounds))
            right.dispatchEvent(right.event(6, 30, MouseEvent.NOBUTTON, id = MouseEvent.MOUSE_ENTERED))
            assertTrue(second.isHovered(bounds))
            second.clear()
            assertFalse(second.isHovered(bounds))
        } finally {
            first.dispose()
            second.dispose()
        }
        for (panel in listOf(left, right)) {
            assertFalse(panel.mouseListeners.any { it is StripeHover })
            assertFalse(panel.mouseMotionListeners.any { it is StripeHover })
        }
    }

    @Test fun adjacentErrorsDoNotLeaveVerifiedSegmentsInsideAnInvalidDocument() {
        val visible = outdatedRanges(7, linkedSetOf(
            StripeRange(0, 1, VerificationStripe.VERIFIED),
            StripeRange(2, 2, VerificationStripe.ERROR),
            StripeRange(3, 3, VerificationStripe.ERROR),
            StripeRange(4, 6, VerificationStripe.CHECKING),
            StripeRange(7, 8, VerificationStripe.ERROR),
        ))
        assertEquals(listOf(0..1, 2..2, 3..3, 4..6), visible.map { it.first..it.last })
        assertEquals(listOf(VerificationStripe.OUTDATED, VerificationStripe.ERROR, VerificationStripe.ERROR,
            VerificationStripe.OUTDATED), visible.map { it.stripe })
        assertTrue(outdatedRanges(0, emptySet()).isEmpty())
    }

    @Test fun clickableVerificationIconsRequestTheHandCursor() {
        for (state in Verification.entries) {
            val icon = StatusIcon(state, line = 6, column = 7, version = 1)
            assertTrue(state.name, icon.isNavigateAction)
            assertNotNull(state.name, icon.clickAction)
        }
    }

    @Test fun verifiedRegionsAreMergedAndObsoleteResultsAreNotPainted() {
        val snapshot = LineVerificationStatus("file:///case.dfy", 1, intArrayOf(
            200, 200, 0, 201, 200, 1, 2, 202, 310, 300, 400, 320, 350, 500, 401, 999, 200
        ))
        assertEquals(
            listOf(
                StripeRange(0, 1, VerificationStripe.VERIFIED),
                StripeRange(4, 4, VerificationStripe.VERIFIED),
                StripeRange(5, 7, VerificationStripe.CHECKING),
                StripeRange(8, 9, VerificationStripe.CONTEXT),
                StripeRange(10, 10, VerificationStripe.ERROR),
                StripeRange(11, 11, VerificationStripe.CONTEXT),
                StripeRange(12, 12, VerificationStripe.VERIFIED),
                StripeRange(13, 13, VerificationStripe.ERROR),
                StripeRange(16, 16, VerificationStripe.VERIFIED)
            ), snapshot.stripes().toList()
        )
        assertTrue(LineVerificationStatus("file:///case.dfy", 2, intArrayOf()).stripes().isEmpty())
        val verified = LineVerificationStatus("file:///case.dfy", 3, IntArray(10_000) { 200 })
        assertEquals(StripeRange(0, 9999, VerificationStripe.VERIFIED), verified.stripes().single())
    }

    @Test fun stripePaintsContinuousGreenOnlyInsideTheLeftGutterSlot() {
        val stripe = StripeRenderer(StripeRange(0, 0, VerificationStripe.VERIFIED), StripeHover(null)) { _, _ -> }
        val image = BufferedImage(20, 40, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        try {
            g.color = Color.MAGENTA
            stripe.paintSegment(g, Rectangle(5, 2, 10, 36))
            assertEquals(Color.MAGENTA, g.color)
        } finally {
            g.dispose()
        }
        for (y in 0 until image.height) {
            val painted = (0 until image.width).filter { image.getRGB(it, y) != 0 }
            if (y in 2..37) {
                assertTrue(painted.isNotEmpty() && painted.all { it in 5..14 })
                val color = Color(image.getRGB(painted.first(), y))
                assertTrue(color.green > color.red && color.green > color.blue)
            } else assertTrue(painted.isEmpty())
        }
    }

    @Test fun stripeSplitsAtDeclarationsAndPreservesStatusBoundaries() {
        val ranges = linkedSetOf(
            StripeRange(0, 13, VerificationStripe.VERIFIED),
            StripeRange(14, 16, VerificationStripe.CONTEXT),
            StripeRange(17, 17, VerificationStripe.ERROR)
        )
        assertEquals(
            listOf(0..0, 1..7, 8..13, 14..16, 17..17),
            splitStripes(ranges, listOf(1, 8, 14)).map { it.first..it.last }
        )
    }

    @Test fun staleIconNeverRunsAnOutdatedRequest() {
        val icon = StatusIcon(Verification.VERIFIED, 6, 7, 1, outdated = true)
        assertFalse(icon.isNavigateAction)
        assertNull(icon.clickAction)
        assertTrue(icon.tooltipText.contains("Previous status"))
    }

    @Test fun onlyTheHoveredStripeWidensAndExitingRestoresIt() {
        val gutter = JPanel()
        val hover = StripeHover(gutter)
        val segments = listOf(VerificationStripe.VERIFIED, VerificationStripe.ERROR).mapIndexed { i, status ->
            StripeRenderer(StripeRange(i, i, status), hover) { _, _ -> }
        }
        fun move(x: Int, y: Int) = MouseEvent(gutter, MouseEvent.MOUSE_MOVED, 1, 0, x, y, 0, false)
        fun widths(): List<Int> {
            val image = BufferedImage(24, 40, BufferedImage.TYPE_INT_ARGB)
            val g = image.createGraphics()
            try {
                segments.forEachIndexed { index, renderer ->
                    renderer.paintSegment(g, Rectangle(4, index * 20, 12, 20))
                }
            } finally {
                g.dispose()
            }
            return listOf(10, 30).map { y -> (0 until image.width).count { image.getRGB(it, y) != 0 } }
        }
        val original = widths()
        assertEquals(LineMarkerRendererEx.Position.LEFT, segments.first().position)
        assertTrue(segments.first().accepts(move(10, 10)))
        assertFalse(segments.last().accepts(move(10, 10)))
        assertFalse(segments.first().accepts(move(17, 10)))
        hover.mouseMoved(move(10, 10))
        val overGreen = widths()
        assertTrue(overGreen.first() > original.first())
        assertEquals(original.last(), overGreen.last())
        hover.mouseMoved(move(10, 30))
        assertEquals(overGreen.reversed(), widths())
        hover.mouseExited(move(10, 30))
        assertEquals(original, widths())
        hover.dispose()
        assertFalse(gutter.mouseListeners.contains(hover))
        assertFalse(gutter.mouseMotionListeners.contains(hover))
    }
}
