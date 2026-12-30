package com.github.shuryak.dafny

import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.text.StringUtil
import com.intellij.util.ui.GraphicsUtil
import com.intellij.util.ui.JBUI
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.TextDocumentIdentifier
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle

internal data class CounterexampleParams(val textDocument: TextDocumentIdentifier)

/** The program state at [position] in one failing execution, written as a Dafny statement. */
internal data class CounterexampleState(val position: Position, val assumption: String) {
    // Loop heads arrive as an assignment to a variable that only exists inside Dafny.
    private val condition get() = assumption.trim().removeSuffix(";").trimEnd()
        .removePrefix("assume ").replace(loopGuard, "").trim()

    /** Null when the solver knows nothing useful about this state. */
    val statement: String? get() = condition.takeIf { it.isNotEmpty() && it != "true" }?.let { "assume $it;" }

    val label: String?
        get() = if (statement == null) null
        else condition.split(" && ").joinToString(", ", transform = ::variableFirst)

    companion object {
        private val loopGuard = Regex("^counterexampleLoopGuard\\d+ := ")
        private val variable = Regex("(?!(?:true|false|null)$)[\\p{L}_|].*")

        // Dafny prints `3 == value`. Reading a value next to its variable is easier.
        private fun variableFirst(term: String): String {
            val sides = term.split(" == ")
            return if (sides.size == 2 && variable.matches(sides[1])) "${sides[1]} == ${sides[0]}" else term
        }
    }
}

/**
 * Assumptions to copy for the declaration around [line]. Falls back to the whole file when
 * that declaration has no counterexample. [starts] are the sorted first lines of declarations.
 */
internal fun assumptionsAt(states: List<CounterexampleState>, starts: List<Int>, line: Int): List<String> {
    val first = starts.lastOrNull { it <= line }
    val next = starts.firstOrNull { it > line } ?: Int.MAX_VALUE
    val local = states.filter { first != null && it.position.line in first until next }.mapNotNull { it.statement }
    return local.ifEmpty { states.mapNotNull { it.statement } }
}

// Follows the inlay colors and font of the active editor scheme.
internal class CounterexampleRenderer(text: String) : EditorCustomElementRenderer {
    val text = StringUtil.shortenTextWithEllipsis(text, 160, 0, true)

    private fun font(editor: Editor): Font {
        val font = editor.colorsScheme.getFont(EditorFontType.PLAIN)
        return font.deriveFont(font.size2D - 1)
    }

    override fun calcWidthInPixels(inlay: Inlay<*>): Int {
        val editor = inlay.editor
        return editor.contentComponent.getFontMetrics(font(editor)).stringWidth(text) + JBUI.scale(2 * PADDING + GAP)
    }

    override fun paint(inlay: Inlay<*>, g: Graphics, target: Rectangle, attributes: TextAttributes) {
        val editor = inlay.editor
        val colors = editor.colorsScheme.getAttributes(DefaultLanguageHighlighterColors.INLAY_DEFAULT)
        val graphics = g.create() as Graphics2D
        try {
            GraphicsUtil.setupAntialiasing(graphics)
            val x = target.x + JBUI.scale(GAP)
            colors?.backgroundColor?.let {
                graphics.color = it
                val arc = JBUI.scale(6)
                graphics.fillRoundRect(x, target.y + 1, target.width - JBUI.scale(GAP), target.height - 2, arc, arc)
            }
            graphics.color = colors?.foregroundColor ?: editor.colorsScheme.defaultForeground
            graphics.font = font(editor)
            val metrics = graphics.fontMetrics
            val baseline = target.y + (target.height + metrics.ascent - metrics.descent) / 2
            graphics.drawString(text, x + JBUI.scale(PADDING), baseline)
        } finally {
            graphics.dispose()
        }
    }

    private companion object {
        const val PADDING = 6
        const val GAP = 10
    }
}
