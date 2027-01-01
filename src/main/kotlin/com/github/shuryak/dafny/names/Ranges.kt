package com.github.shuryak.dafny.names

import com.intellij.openapi.util.TextRange

/** Blocks and comments of several lines, with the text that stands for them when they are folded. */
internal fun Source.foldings(): List<Pair<TextRange, String>> {
    val blocks = tokens.indices.filter { text(it) == "{" && pair[it] > it }
        .map { TextRange(tokens[it].start, tokens[pair[it]].end) to "{...}" }
    val (long, short) = comments.map { TextRange(it.first, it.last + 1) }.partition { isBlockComment(it.startOffset) }
    // A comment that continues on the next line makes one region with it.
    val runs = mutableListOf<TextRange>()
    for (comment in short) {
        val last = runs.lastOrNull()
        val between = last?.let { slice(TextRange(it.endOffset, comment.startOffset)) }
        if (last != null && between!!.isBlank() && between.count { it == '\n' } == 1) {
            runs[runs.lastIndex] = last.union(comment)
        } else runs += comment
    }
    return (blocks + long.map { it to "/*...*/" } + runs.map { it to "//..." }).filter { (range) -> '\n' in slice(range) }
}

/** Ranges around [offset] that Extend Selection steps through, in no particular order. */
internal fun Source.selections(offset: Int): List<TextRange> {
    val result = mutableListOf<TextRange>()
    comments.filter { offset in it.first..it.last + 1 }.mapTo(result) { TextRange(it.first, it.last + 1) }
    // Between two tokens, the one that touches the caret counts.
    val index = listOf(indexAt(offset), indexAt(offset - 1)).firstOrNull { it >= 0 }
        ?: tokens.indexOfLast { it.start < offset }
    if (index < 0) return result
    val token = tokens[index]
    if (token.kind == TokenKind.LITERAL && token.text.length > 1 && token.text.last() in "\"'") {
        val quote = token.text.indexOfFirst { it == token.text.last() }
        result += TextRange(token.start, token.end)
        result += TextRange(token.start + quote + 1, maxOf(token.start + quote + 1, token.end - 1))
    }
    var at = index
    while (at >= 0) {
        val open = outer[at]
        result += range(part(at, open))
        if (open >= 0 && pair[open] > open) {
            result += range(open..pair[open])
            if (open + 1 < pair[open]) result += range(open + 1 until pair[open])
        }
        at = open
    }
    owners(index).filter { it.at >= 0 }.mapTo(result) { range(it.extent) }
    return result
}

/** The argument or the statement with the token [at] inside the bracket [open]. */
private fun Source.part(at: Int, open: Int): IntRange {
    val block = open < 0 || text(open) == "{"
    fun ends(index: Int) = if (!block) text(index) == "," else
        text(index) == ";" || text(index) == "}" && text(index + 1) !in setOf("else", ";", ",", ")")
    val limit = if (open >= 0 && pair[open] > open) pair[open] else tokens.size
    // A closing bracket belongs to the same part as the one that opens it.
    var first = if (pair[at] in 0 until at) pair[at] else at
    while (first - 1 > open) {
        val previous = first - 1
        if (ends(previous)) break
        first = if (pair[previous] in 0 until previous) pair[previous] else previous
    }
    var last = at
    while (last < limit) {
        if (pair[last] > last) last = pair[last]
        if (ends(last)) break
        last++
    }
    if (last >= limit) last = limit - 1
    return first..if (!block && last > first && text(last) == ",") last - 1 else last
}

private fun Source.range(range: IntRange) = TextRange(tokens[range.first].start, tokens[range.last].end)
