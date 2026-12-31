package com.github.shuryak.dafny

import com.intellij.openapi.editor.colors.ColorKey
import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import java.awt.Color
import java.awt.Graphics
import java.awt.Rectangle

internal class VerificationLines(status: LineVerificationStatus) : DafnyUpdate {
    override val uri = status.uri
    override val version = status.version
    val stripes = status.stripes()
}

internal class LineVerificationStatus(val uri: String, val version: Int?, val perLineStatus: IntArray) {
    // Compress the server snapshot before switching to the EDT. One fully verified file
    // needs a single highlighter even if the document has thousands of lines.
    fun stripes(): Set<StripeRange> = buildSet {
        var start = 0
        var previous: VerificationStripe? = null
        for (line in perLineStatus.indices) {
            val current = stripeFor(perLineStatus[line])
            if (previous == current) continue
            if (previous != null) add(StripeRange(start, line - 1, previous))
            start = line
            previous = current
        }
        if (previous != null) add(StripeRange(start, perLineStatus.lastIndex, previous))
    }
}

internal data class StripeRange(val first: Int, val last: Int, val stripe: VerificationStripe)

// Dafny 4.11 LineVerificationStatus. Obsolete results and unknown codes stay unpainted.
private fun stripeFor(code: Int): VerificationStripe? = when (code) {
    200, 350 -> VerificationStripe.VERIFIED
    1, 2, 202, 302, 312, 322, 352, 402 -> VerificationStripe.CHECKING
    300, 310, 320 -> VerificationStripe.CONTEXT
    400, 500 -> VerificationStripe.ERROR
    else -> null
}

internal enum class VerificationStripe(val label: String, val color: JBColor) {
    VERIFIED("Verified", JBColor(0x27965B, 0x59B96E)),
    CHECKING("Verification pending", JBColor(0x3574F0, 0x6AABFF)),
    CONTEXT("Failed verification context", JBColor(0xC77D00, 0xE8A342)),
    ERROR("Error", JBColor(0xD5393D, 0xF26666)),
    OUTDATED("Waiting for current results", JBColor(0xA8ADB5, 0x646973));

    /** Lets the editor color scheme replace the default [color]. */
    val key = ColorKey.createColorKey("DAFNY_STRIPE_$name", color)

    internal fun paintStripe(g: Graphics, bounds: Rectangle, hovered: Boolean = false, color: Color = this.color) {
        if (bounds.isEmpty) return
        val width = minOf(bounds.width, JBUI.scale(if (hovered) 6 else 3))
        val previous = g.color
        g.color = color
        g.fillRect(bounds.x + (bounds.width - width) / 2, bounds.y, width, bounds.height)
        g.color = previous
    }
}

// Failed parsing invalidates every proof. Preserve the lane with neutral segments,
// keeping only the error locations actually reported for this document version.
internal fun outdatedRanges(lineCount: Int, snapshot: Set<StripeRange>): Set<StripeRange> = buildSet {
    var first = 0
    for (range in snapshot) {
        if (range.stripe != VerificationStripe.ERROR || range.first >= lineCount) continue
        if (first < range.first) add(StripeRange(first, range.first - 1, VerificationStripe.OUTDATED))
        add(range)
        first = range.last + 1
    }
    if (first < lineCount) add(StripeRange(first, lineCount - 1, VerificationStripe.OUTDATED))
}
