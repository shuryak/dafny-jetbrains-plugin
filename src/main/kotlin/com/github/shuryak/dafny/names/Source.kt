package com.github.shuryak.dafny.names

import com.intellij.openapi.util.TextRange

private val MODIFIERS = setOf("abstract", "ghost", "static", "opaque", "twostate", "least", "greatest", "replaceable")

internal enum class SymbolKind { MODULE, IMPORT, EXPORT, TYPE, CONSTRUCTOR, FIELD, CALLABLE, LOCAL, LABEL }

/** How a local without a written type gets its value: as a whole, as an element of a collection or from a pattern. */
internal enum class Origin { VALUE, ELEMENT, PATTERN }

internal class Symbol(
    val source: Source,
    val kind: SymbolKind,
    /** Index of the name, or -1 for the implicit module of a file. */
    val at: Int,
    val parent: Symbol?,
    /** Tokens of a declaration with its attributes and modifiers, or tokens that can see a local name. */
    val extent: IntRange,
) {
    /** Dafny calls a constructor without a name `_ctor`. */
    val name = if (at < 0) "" else source.tokens[at].text.let { if (it == "constructor") "_ctor" else it }
    val start get() = if (at < 0) 0 else source.tokens[at].start
    val end get() = if (at < 0) 0 else source.tokens[at].end
    val children = mutableListOf<Symbol>()
    /** Members of a type without its type parameters. */
    val members get() = children.filter { !it.isTypeParameter && it.kind != SymbolKind.LOCAL }
    val constructors get() = children.filter { it.kind == SymbolKind.CONSTRUCTOR }
    /** Whether an import gives the module a name, as in `import Name = Path`. */
    val hasOwnName get() = source.declared[at] === this
    private val keywordAt get() = source.skipModifiers(extent.first)
    /** The word that names the kind of a declaration, such as `lemma`. Only for declarations with their own extent. */
    val keyword get() = source.text(keywordAt)
    val isStatic get() = isMarked("static")
    val isGhost get() = isMarked("ghost")
    /** Whether a declaration ends with a block rather than with a set in its contract. */
    val hasBody: Boolean get() {
        val open = source.pair.getOrElse(extent.last) { -1 }.takeIf { source.text(it) == "{" } ?: return false
        val before = source.tokens[open - 1]
        return if (before.kind == TokenKind.SYMBOL) before.text in setOf(")", "]", "}", ">", "*")
            else before.text !in setOf("in", "reads", "modifies", "decreases")
    }
    val isTypeParameter get() = kind == SymbolKind.TYPE && parent?.kind != SymbolKind.MODULE

    /** Name with the modules and types around it, as Dafny reports it: `Shop.Cart.Total`. */
    val qualifiedName: String get() {
        var own = name
        if (kind == SymbolKind.MODULE) {
            // `module Shop.Cart { }` declares Cart.
            var dot = at - 1
            while (source.text(dot) == ".") {
                own = "${source.text(dot - 1)}.$own"
                dot -= 2
            }
        }
        val outer = parent?.qualifiedName.orEmpty()
        return if (outer.isEmpty()) own else "$outer.$own"
    }

    private fun isMarked(modifier: String) = (extent.first until keywordAt).any { source.text(it) == modifier }

    /** Whether the declaration has the attribute `{:name}` or `@Name`. */
    fun hasAttribute(name: String): Boolean {
        val capitalized = name.replaceFirstChar(Char::uppercase)
        return (extent.first until keywordAt).any { source.text(it) == "@" && source.text(it + 1) == capitalized } ||
            generateSequence(keywordAt + 1, source::skip).takeWhile { source.text(it) == "{:" }
                .any { source.text(it + 1) == name }
    }

    // The rest are indices of tokens, or -1.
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
    val comments: List<IntRange>
    val tokens: List<Token>
    init {
        val found = mutableListOf<IntRange>()
        tokens = tokenize(content, found)
        comments = found
    }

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

    /** Modules, types and their members in the order of the file. */
    val declarations: List<Symbol> get() = declarations(root)

    private fun declarations(owner: Symbol): List<Symbol> = owner.children
        .filter { it.kind in DECLARED && !it.isTypeParameter }
        .flatMap { listOf(it) + if (it.kind in SCOPES) declarations(it) else emptyList() }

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

    /** The comment that typing at [offset] continues. */
    fun commentAt(offset: Int) = comments.firstOrNull {
        offset > it.first && (offset <= it.last || offset == it.last + 1 && !closed(it))
    }

    /** Comments that end on the line above the token at [index] or on its own line. */
    fun commentAbove(index: Int): String {
        var next = tokens.getOrNull(index)?.start ?: return ""
        val previous = tokens.getOrNull(index - 1)?.end ?: 0
        val end = next
        for (comment in comments.asReversed()) {
            if (comment.first >= next) continue
            val between = content.subSequence(comment.last + 1, next)
            // A comment beside the previous declaration belongs to that one.
            val beside = previous > 0 && '\n' !in content.subSequence(previous, maxOf(previous, comment.first))
            if (comment.first < previous || beside || between.count { it == '\n' } > 1) break
            next = comment.first
        }
        return content.subSequence(next, end).toString()
    }

    /** One-based line of [offset]. */
    fun line(offset: Int) = content.subSequence(0, offset).count { it == '\n' } + 1

    /** The text with [length] characters after each of the sorted [starts] replaced by [name]. */
    fun replace(starts: List<Int>, length: Int, name: String): String {
        val result = StringBuilder()
        var copied = 0
        for (start in starts) {
            result.append(content, copied, start).append(name)
            copied = start + length
        }
        return result.append(content, copied, content.length).toString()
    }

    fun slice(range: TextRange): CharSequence = range.subSequence(content)
    fun isBlockComment(start: Int) = content.startsWith("/*", start)

    private fun closed(comment: IntRange) = isBlockComment(comment.first) &&
        comment.last - comment.first >= 3 && content.startsWith("*/", comment.last - 1)

    fun indexAt(offset: Int): Int = tokens.binarySearch {
        if (it.end <= offset) -1 else if (it.start > offset) 1 else 0
    }

    /** Index after a balanced group or a single token. */
    fun skip(index: Int) = (pair[index].takeIf { it > index } ?: index) + 1

    /** Index after the attributes and modifiers of a declaration that start at [index], or [index] itself. */
    fun skipModifiers(index: Int): Int {
        var at = index
        while (true) {
            if (text(at) in MODIFIERS) at++
            else if (text(at) == "@" && isName(at + 1) && (at == 0 || tokens[at - 1].end < tokens[at].start)) {
                at += 2
                while (text(at) == ".") at += 2
                if (text(at) == "(") at = skip(at)
            } else return at
        }
    }

    /** Whether the name at [index] is a field after a dot. A capital letter usually means a constructor or a type. */
    fun isField(index: Int): Boolean {
        val next = index + 1
        return text(index - 1) == "." && isName(index) && !tokens[index].text.first().isUpperCase() &&
            text(next) != "(" && skipArguments(next) == next
    }

    /** Index after type arguments that start at [index], or [index] itself. */
    fun skipArguments(index: Int): Int {
        if (text(index) != "<") return index
        var depth = 0
        var at = index
        while (at < tokens.size) {
            when (text(at)) {
                "<" -> depth++
                ">" -> if (--depth == 0) return at + 1
                in NOT_IN_TYPES -> return index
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

    /** Declarations around [index], innermost first. */
    fun owners(index: Int): List<Symbol> {
        val chain = mutableListOf(root)
        while (true) {
            val inner = chain.last().children.firstOrNull {
                it.kind != SymbolKind.LOCAL && it.kind != SymbolKind.IMPORT && it.kind != SymbolKind.LABEL &&
                    it.kind != SymbolKind.CONSTRUCTOR && !it.isTypeParameter && index in it.extent
            } ?: break
            chain += inner
        }
        return chain.reversed()
    }

    /** Labels of the declarations around [index]. */
    fun labels(index: Int) = owners(index).flatMap { it.children }.filter { it.kind == SymbolKind.LABEL }

    /** Whether the name at [index] starts the path of a module. */
    fun isModulePath(index: Int): Boolean {
        val before = text(index - 1)
        if (before in setOf("refines", "replaces", "import", "opened")) return true
        return before == "=" && (text(index - 3) == "import" || text(index - 3) == "opened")
    }

    /** Index of the `<` that starts the type arguments ending at [close], or [close] itself. */
    fun argumentsStart(close: Int): Int {
        var level = 0
        var at = close
        while (at > 0) {
            when (text(at)) {
                ">" -> level++
                "<" -> if (--level == 0) return at
                ";", "{", "}" -> return close
            }
            at--
        }
        return close
    }

    /** Index of the name before [index], which a dot, arguments or type arguments can follow. */
    fun calleeAt(index: Int) = if (text(index - 1) == ">") argumentsStart(index - 1) - 1 else index - 1

    /** Index after a name or a literal at [from] with its calls, selections and indices. */
    fun primaryEnd(from: Int): Int {
        var at = from
        if (text(at) == "new") at++
        if (at >= tokens.size) return at
        at = skip(at)
        while (at < tokens.size) {
            val arguments = skipArguments(at)
            at = when {
                arguments > at && text(arguments) in setOf("(", ".") -> arguments
                text(at) == "(" || text(at) == "[" -> skip(at)
                text(at) == "." -> skip(minOf(at + 1, tokens.size - 1))
                else -> return at
            }
        }
        return at
    }

    /** Index after the expression that starts at [from]. */
    fun expressionEnd(from: Int): Int {
        var at = from
        while (at < tokens.size && text(at) !in setOf(";", ",", ")", "}")) at = skip(at)
        return at
    }

    private companion object {
        val OPENERS = setOf("(", "[", "{", "{:")
        val CLOSERS = mapOf(")" to "(", "]" to "[", "}" to "{")
        val NOT_IN_TYPES = setOf(";", "{", "}", ")", ":=", ":|", "::", "&&", "||", "==>", "<==", "<==>", "==", "!=")
        val SCOPES = setOf(SymbolKind.MODULE, SymbolKind.TYPE)
        val DECLARED = SCOPES + setOf(SymbolKind.CALLABLE, SymbolKind.FIELD)
    }
}
