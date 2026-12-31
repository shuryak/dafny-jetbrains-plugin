package com.github.shuryak.dafny.names

/**
 * Declarations around [offset], innermost first. Between two declarations, the next one counts:
 * its comment and attributes stand there.
 */
internal fun Source.enclosing(offset: Int): List<Symbol> {
    val names = Names(listOf(this))
    fun around(index: Int) = names.owners(this, index).filter { it.kind != SymbolKind.MODULE }
    val before = tokens.indexOfLast { it.start < offset }
    val next = before + 1
    val touchesNext = tokens.getOrNull(next)?.let { it.start == offset && it.kind == TokenKind.WORD } == true
    if (before >= 0 && !touchesNext) {
        val owners = around(before)
        val innermost = owners.firstOrNull()
        if (innermost != null && (before != innermost.extent.last || offset <= tokens[before].end)) return owners
    }
    return if (next < tokens.size) around(next) else emptyList()
}
