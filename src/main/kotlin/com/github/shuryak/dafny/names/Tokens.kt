package com.github.shuryak.dafny.names

internal enum class TokenKind { WORD, LITERAL, SYMBOL }

internal class Token(val kind: TokenKind, val text: String, val start: Int) {
    val end get() = start + text.length
    val isName get() = kind == TokenKind.WORD && (text !in KEYWORDS || text in NAMES) && text != "_"
    override fun toString() = text
}

internal val KEYWORDS = """
    abstract allocated as assert assume bool break by calc case char class codatatype const constructor continue
    datatype decreases else ensures exists expect export extends false for forall fp32 fp64 fresh function ghost
    greatest if imap import in include int invariant is iset iterator label least lemma map match method modifies
    modify module multiset nameonly nat new newtype null object old opaque opened ORDINAL predicate print provides
    reads real refines requires return returns reveal reveals seq set static string then this trait true twostate
    to type unchanged var while witness yield yields
""".split(Regex("\\s+")).filter(String::isNotEmpty).toSet()

/** Keywords that Dafny also accepts as names. */
private val NAMES = setOf("greatest", "least", "opaque", "reveal", "to")

private val SYMBOLS = listOf("<==>", "==>", "<==", ":=", ":|", ":-", "::", "=>", "==", "!=", "<=", ">=", "<-", "->",
    "&&", "||", "..", "{:")

private fun Char.isWord() = isLetterOrDigit() || this == '_' || this == '\'' || this == '?'

/** Splits a source into tokens and [comments]. Broken code still produces tokens. */
internal fun tokenize(text: CharSequence, comments: MutableList<IntRange> = mutableListOf()): List<Token> {
    val tokens = mutableListOf<Token>()
    var at = 0
    fun add(kind: TokenKind, end: Int) {
        tokens += Token(kind, text.subSequence(at, end).toString(), at)
        at = end
    }
    while (at < text.length) {
        val char = text[at]
        when {
            char.isWhitespace() -> at++
            text.startsWith("//", at) || text.startsWith("/*", at) -> {
                val end = if (text[at + 1] == '*') commentEnd(text, at)
                    else text.indexOf('\n', at).let { if (it < 0) text.length else it }
                comments += at until end
                at = end
            }
            char == '"' || text.startsWith("@\"", at) -> add(TokenKind.LITERAL, stringEnd(text, at))
            char == '\'' -> add(TokenKind.LITERAL, characterEnd(text, at))
            char.isDigit() -> {
                var end = at
                while (end < text.length && (text[end].isLetterOrDigit() || text[end] == '_')) end++
                add(TokenKind.LITERAL, end)
            }
            char.isWord() -> {
                var end = at
                while (end < text.length && text[end].isWord()) end++
                add(TokenKind.WORD, end)
            }
            else -> add(TokenKind.SYMBOL, at + (SYMBOLS.firstOrNull { text.startsWith(it, at) }?.length ?: 1))
        }
    }
    return tokens
}

private fun commentEnd(text: CharSequence, start: Int): Int {
    var depth = 0
    var at = start
    while (at < text.length) {
        if (text.startsWith("/*", at)) { depth++; at += 2 }
        else if (text.startsWith("*/", at)) { at += 2; if (--depth == 0) return at }
        else at++
    }
    return at
}

private fun stringEnd(text: CharSequence, start: Int): Int {
    val verbatim = text[start] == '@'
    var at = start + if (verbatim) 2 else 1
    while (at < text.length) {
        val char = text[at]
        when {
            verbatim && text.startsWith("\"\"", at) -> at += 2
            !verbatim && char == '\\' -> at += 2
            char == '"' -> return at + 1
            !verbatim && char == '\n' -> return at
            else -> at++
        }
    }
    return text.length
}

private fun characterEnd(text: CharSequence, start: Int): Int {
    val limit = minOf(start + 12, text.length)
    var at = start + 1
    while (at < limit && text[at] != '\n') {
        if (text[at] == '\\') at += 2
        else if (text[at] == '\'') return at + 1
        else at++
    }
    return start + 1
}
