package com.github.shuryak.dafny.editor

import com.github.shuryak.dafny.names.Source
import com.github.shuryak.dafny.names.SymbolKind
import com.intellij.openapi.util.TextRange
import java.net.URI
import java.nio.file.Path

internal enum class Coverage { FULL, PARTIAL, NONE }

/** One file of a coverage report. Dafny writes only HTML, where every piece of the source knows its place. */
internal class CoverageReport(val file: Path, private val ofTests: Boolean, private val marks: List<Mark>) {
    /** A piece of the source that starts at a zero-based place and lasts until the next one. */
    class Mark(val line: Int, val column: Int, val coverage: Coverage?)

    /** Covered and uncovered code of [source] with [text], line by line and without comments. */
    fun ranges(source: Source, text: CharSequence): List<Pair<TextRange, Coverage>> {
        val lines = listOf(0) + text.indices.filter { text[it] == '\n' }.map { it + 1 }
        val colors = arrayOfNulls<Coverage>(text.length)
        fun paint(from: Int, to: Int, coverage: Coverage?) {
            for (index in from.coerceAtLeast(0) until to.coerceAtMost(text.length)) colors[index] = coverage
        }
        fun lineEnd(line: Int) = lines.getOrElse(line + 1) { text.length + 1 } - 1
        val known = marks.filter { it.line in lines.indices }
        if (ofTests) for (mark in known) {
            if (mark.coverage == null) continue
            val line = lines[mark.line]..lineEnd(mark.line)
            val block = source.blockOpenedOn(line)
            if (block != null) paint(block.startOffset, block.endOffset, mark.coverage)
            else if (!source.opensScopeOn(line)) paint(line.first, line.last, mark.coverage)
        } else for ((index, mark) in known.withIndex()) {
            val end = known.getOrNull(index + 1)?.let { lines[it.line] + it.column } ?: text.length
            paint(lines[mark.line] + mark.column, end, mark.coverage)
        }

        val result = mutableListOf<Pair<TextRange, Coverage>>()
        for (token in source.tokens) {
            val coverage = colors.getOrNull(token.start) ?: continue
            val (last, state) = result.lastOrNull() ?: (null to null)
            val joins = last != null && state == coverage && '\n' !in text.subSequence(last.endOffset, token.start)
            if (joins) result.removeLast()
            result += TextRange(if (joins) last.startOffset else token.start, token.end) to coverage
        }
        return result
    }

    // Tests report only the line where a block starts, so the rest of the block follows it.
    private fun Source.blockOpenedOn(line: IntRange): TextRange? = bracesOpenedOn(line).lastOrNull { !isScope(it) }
        ?.let { TextRange(tokens[it].start, tokens[pair[it]].end) }

    private fun Source.opensScopeOn(line: IntRange) = bracesOpenedOn(line).any { isScope(it) }

    private fun Source.bracesOpenedOn(line: IntRange) = tokens.indices.filter {
        tokens[it].start in line && text(it) == "{" && pair[it] > it && tokens[pair[it]].start > line.last
    }

    /** Whether the brace belongs to a module or a type, which don't run themselves. */
    private fun Source.isScope(brace: Int) = declarations.any {
        (it.kind == SymbolKind.MODULE || it.kind == SymbolKind.TYPE) && it.extent.last == pair[brace]
    }
}

private val FILE = Regex("<h1 hidden>(.*?)</h1>")
private val UNSAFE = Regex("""[ "<>\\^`{|}\[\]]""")
private val MARK = Regex("""<span class="(na|nc|pc|fc)" id="(\d+):(\d+)">""")

/** Reads one page of a report, or returns null for its index and for libraries inside Dafny. */
internal fun readCoverage(html: String, ofTests: Boolean): CoverageReport? {
    val name = FILE.find(html)?.groupValues?.get(1) ?: return null
    // Dafny leaves spaces and other symbols in the address as they are.
    val address = UNSAFE.replace(name) { "%%%02X".format(it.value.single().code) }
    val file = runCatching { Path.of(URI(URI(address).toASCIIString())) }.getOrNull() ?: return null
    val marks = MARK.findAll(html).map {
        val (state, line, column) = it.destructured
        val coverage = when (state) {
            "fc" -> Coverage.FULL
            "pc" -> Coverage.PARTIAL
            "nc" -> Coverage.NONE
            else -> null
        }
        CoverageReport.Mark(line.toInt() - 1, column.toInt() - 1, coverage)
    }
    return CoverageReport(file, ofTests, marks.toList())
}
