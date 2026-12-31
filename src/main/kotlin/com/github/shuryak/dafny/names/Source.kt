package com.github.shuryak.dafny.names

internal enum class SymbolKind { MODULE, IMPORT, EXPORT, TYPE, CONSTRUCTOR, FIELD, CALLABLE, LOCAL, LABEL }

/** Token indices where a declaration keeps its type, and where a local variable gets its value. */
internal enum class Origin { VALUE, ELEMENT, PATTERN }

internal class Symbol(
    val source: Source,
    val kind: SymbolKind,
    /** Index of the name, or -1 for the implicit module of a file. */
    val at: Int,
    val parent: Symbol?,
    /** Tokens that belong to a declaration, or tokens that can see a local name. */
    var extent: IntRange,
) {
    val name = if (at < 0) "" else source.tokens[at].text
    val start get() = if (at < 0) 0 else source.tokens[at].start
    val end get() = if (at < 0) 0 else source.tokens[at].end
    val children = mutableListOf<Symbol>()
    /** The word that starts a declaration, such as `lemma`. Only for declarations with their own extent. */
    val keyword get() = source.text(extent.first)
    val isStatic get() = generateSequence(extent.first - 1) { it - 1 }.map(source::text)
        .takeWhile { it in MODIFIERS }.any { it == "static" }
    val isTypeParameter get() = kind == SymbolKind.TYPE && parent?.kind != SymbolKind.MODULE

    /** First token of the declared type, the result type or the right side of a type synonym. */
    var type = -1
    /** First token of the module path after `import`, `=` or `refines`. */
    var path = -1
    var opened = false
    /** Types after `extends`. */
    val bases = mutableListOf<Int>()
    /** Where an untyped local gets its value from. */
    var origin: Origin? = null
    var value = -1
}

/** Declarations and scopes of one file. Never fails: unknown syntax is skipped. */
internal class Source(val id: String, private val content: CharSequence) {
    private val comments = mutableListOf<IntRange>()
    val tokens = tokenize(content, comments)
    val pair = IntArray(tokens.size) { -1 }
    /** Index of the bracket around each token, or -1. */
    val outer = IntArray(tokens.size) { -1 }
    val root: Symbol
    val declared = HashMap<Int, Symbol>()

    init {
        val open = ArrayDeque<Int>()
        for ((index, token) in tokens.withIndex()) {
            if (token.kind == TokenKind.SYMBOL && token.text in CLOSERS) {
                val start = open.lastOrNull()
                if (start != null && CLOSERS[token.text] == tokens[start].text.take(1)) {
                    open.removeLast()
                    pair[start] = index
                    pair[index] = start
                }
            }
            outer[index] = open.lastOrNull() ?: -1
            if (token.kind == TokenKind.SYMBOL && token.text in OPENERS) open.addLast(index)
        }
        root = Symbol(this, SymbolKind.MODULE, -1, null, tokens.indices)
        Declarations(this).collect(root, 0, tokens.size)
    }

    /** Paths in `include "…"` directives. */
    val includes get() = tokens.indices.filter { text(it) == "include" && tokens[it].kind == TokenKind.WORD }
        .map { text(it + 1).removePrefix("@").removeSurrounding("\"") }.filter(String::isNotEmpty)

    fun text(index: Int) = tokens.getOrNull(index)?.text.orEmpty()
    fun isName(index: Int) = tokens.getOrNull(index)?.isName == true

    /** Source text of the tokens on one line, without comments. */
    fun text(range: IntRange): String {
        val line = StringBuilder()
        for (index in range) {
            val token = tokens.getOrNull(index) ?: break
            if (index > range.first && tokens[index - 1].end < token.start) line.append(' ')
            line.append(token.text)
        }
        return line.toString()
    }

    /** Whether typing at [offset] continues a comment. */
    fun inComment(offset: Int) = comments.any {
        offset > it.first && (offset <= it.last || offset == it.last + 1 && !closed(it))
    }

    private fun closed(comment: IntRange) = content.startsWith("/*", comment.first) &&
        comment.last - comment.first >= 3 && content.startsWith("*/", comment.last - 1)

    fun indexAt(offset: Int): Int = tokens.binarySearch { if (it.end <= offset) -1 else if (it.start > offset) 1 else 0 }

    /** Index after a balanced group or a single token. */
    fun skip(index: Int) = (pair[index].takeIf { it > index } ?: index) + 1

    /** Index after type arguments that start at [index], or [index] itself. */
    fun skipArguments(index: Int): Int {
        if (text(index) != "<") return index
        var depth = 0
        var at = index
        while (at < tokens.size) {
            when (text(at)) {
                "<" -> depth++
                ">" -> if (--depth == 0) return at + 1
                ";", "{", "}", ")", ":=" -> return index
            }
            at = skip(at)
        }
        return index
    }

    fun skipType(index: Int): Int {
        var at = index
        if (at >= tokens.size) return at
        if (text(at) == "(") at = skip(at)
        else if (tokens[at].kind == TokenKind.WORD) {
            at = skipArguments(at + 1)
            while (text(at) == "." && isName(at + 1)) at = skipArguments(at + 2)
        } else return at
        while (text(at) in setOf("->", "~", "-")) {
            while (at < tokens.size && text(at) in setOf("->", "~", "-", ">")) at++
            return skipType(at)
        }
        return at
    }

    private companion object {
        val OPENERS = setOf("(", "[", "{", "{:")
        val CLOSERS = mapOf(")" to "(", "]" to "[", "}" to "{")
    }
}
