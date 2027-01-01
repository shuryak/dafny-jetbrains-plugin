package com.github.shuryak.dafny.lsp

import com.github.shuryak.dafny.editor.VerificationStripe

internal data class VerificationLines(
    override val uri: String,
    override val version: Int?,
    val stripes: Set<StripeRange>,
) : DafnyUpdate {
    constructor(status: LineVerificationStatus) : this(status.uri, status.version, status.stripes())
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
