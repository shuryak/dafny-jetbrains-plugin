package com.github.shuryak.dafny.execution

internal data class EntryMethod(val name: String, val offset: Int, val test: Boolean = false)
internal data class Declaration(val name: String, val offset: Int, val launchable: Boolean = false, val test: Boolean = false)

internal fun mainMethods(text: CharSequence, checkCancelled: () -> Unit = {}): List<EntryMethod> =
    if (!text.contains("Main")) emptyList()
    else entryMethods(text, checkCancelled).filter { it.name.substringAfterLast('.') == "Main" }

/** Methods with a gutter icon: tests and everything that can start a program. */
internal fun runnableMethods(text: CharSequence, checkCancelled: () -> Unit = {}): List<EntryMethod> =
    if (!text.contains("Main") && !text.contains("test", ignoreCase = true)) emptyList()
    else entryMethods(text, checkCancelled).filter { it.test || it.name.substringAfterLast('.') == "Main" }

/** The test on the line of [caret] or the one whose body contains it. */
internal fun testAt(text: CharSequence, caret: Int): EntryMethod? {
    val end = text.indexOf('\n', caret).let { if (it < 0) text.length else it }
    val last = declarations(text).lastOrNull { it.offset < end } ?: return null
    return last.takeIf { it.test && it.launchable }?.let { EntryMethod(it.name, it.offset, true) }
}

internal fun entryMethods(text: CharSequence, checkCancelled: () -> Unit = {}): List<EntryMethod> =
    declarations(text, checkCancelled).filter { it.launchable }.map { EntryMethod(it.name, it.offset, it.test) }

// TextMate provides a single PSI leaf. This scanner only finds declaration names with their
// enclosing scopes. Dafny is responsible for signature checks.
internal fun declarations(text: CharSequence, checkCancelled: () -> Unit = {}): List<Declaration> {
    val tokens = Tokens(text, checkCancelled)
    val scanner = DeclarationScanner()
    while (true) scanner.accept(tokens.next() ?: return scanner.declarations)
}

private val SCOPES = setOf("module", "class", "trait", "datatype", "codatatype", "newtype", "type")
private val KEYWORDS = SCOPES + setOf("method", "function", "predicate", "lemma", "const", "iterator", "constructor")

private class DeclarationScanner {
    val declarations = mutableListOf<Declaration>()
    private val scopes = mutableListOf<String>()
    private var scopeName: String? = null
    private var readingScope = false
    private var previous = ""

    private var keyword: Token? = null
    private var ghostModifier = false
    private var ghostKeyword = false
    private var launchable = false
    private var testAttribute = false

    fun accept(token: Token) {
        readDeclaration(token)
        readScope(token)
        previous = token.text
    }

    private fun readDeclaration(token: Token) {
        if (launchable && token.text == "(") {
            declarations[declarations.lastIndex] = declarations.last().copy(launchable = true)
        }
        launchable = false
        val declaring = keyword
        keyword = token.takeIf { it.text in KEYWORDS && previous != "by" }
        when {
            keyword != null -> {
                ghostKeyword = ghostModifier
                if (token.text !in SCOPES) scopeName = null
            }
            declaring != null && token.isName -> {
                declare(token.text, token.offset, token.test || testAttribute)
                launchable = declaring.text == "method" && !ghostKeyword
            }
            declaring?.text == "constructor" -> declare("_ctor", declaring.offset)
        }
        // `@Test` stands before the declaration, `{:test}` between the keyword and the name.
        if (token.text == "Test" && previous == "@") testAttribute = true
        if (token.text in setOf(";", "{", "}")) testAttribute = false
        ghostModifier = token.text == "ghost" || (ghostModifier && token.text == "static")
    }

    private fun declare(name: String, offset: Int, test: Boolean = false) {
        testAttribute = false
        declarations += Declaration((scopes.filter { it.isNotEmpty() } + name).joinToString("."), offset, test = test)
    }

    private fun readScope(token: Token) {
        when {
            previous in SCOPES && token.isName -> {
                scopeName = token.text
                readingScope = true
            }
            readingScope && previous == "." && token.isName -> scopeName += ".${token.text}"
            token.text != "." -> readingScope = false
        }
        when (token.text) {
            "{" -> {
                scopes.add(scopeName.orEmpty())
                scopeName = null
            }
            "}" -> {
                scopes.removeLastOrNull()
                scopeName = null
            }
            ";" -> scopeName = null
        }
    }
}

private class Token(val text: String, val offset: Int, val test: Boolean) {
    val isName = text.first().isLetter() || text.first() == '_'
}

// Splits the source into words and single symbols. Skips comments, literals and attributes.
private class Tokens(private val text: CharSequence, private val checkCancelled: () -> Unit) {
    private var position = 0
    private var attributeDepth = 0
    private var test = false

    fun next(): Token? {
        while (position < text.length) {
            checkCancelled()
            if (skipTrivia()) continue
            val token = read()
            if (attributeDepth == 0) return token.also { test = false }
            when (token.text) {
                "{" -> attributeDepth++
                "}" -> attributeDepth--
            }
        }
        return null
    }

    private fun read(): Token {
        val start = position++
        if (text[start].isLetterOrDigit() || text[start] == '_') {
            while (position < text.length && (text[position].isLetterOrDigit() || text[position] in "_?'")) position++
        }
        return Token(text.substring(start, position), start, test)
    }

    private fun skipTrivia(): Boolean {
        when {
            text[position].isWhitespace() -> position++
            starts("//") -> position = text.indexOf('\n', position).let { if (it < 0) text.length else it + 1 }
            starts("/*") -> skipComment()
            starts("@\"") -> skipString(verbatim = true)
            starts("\"") -> skipString(verbatim = false)
            starts("'") -> return skipCharacter()
            starts("{:") -> {
                attributeDepth++
                position += 2
                val name = text.subSequence(position, minOf(position + 5, text.length)).trimEnd { !it.isLetterOrDigit() && it != '_' }
                if (attributeDepth == 1 && name.contentEquals("test")) test = true
            }
            else -> return false
        }
        return true
    }

    private fun starts(prefix: String) = text.startsWith(prefix, position)

    private fun skipCharacter(): Boolean {
        val closing = if (text.getOrNull(position + 1) == '\\') position + 3 else position + 2
        if (text.getOrNull(closing) != '\'') return false
        position = closing + 1
        return true
    }

    private fun skipString(verbatim: Boolean) {
        position += if (verbatim) 2 else 1
        while (position < text.length) {
            if (position % CHECK_INTERVAL == 0) checkCancelled()
            when {
                verbatim && starts("\"\"") -> position += 2
                !verbatim && text[position] == '\\' -> position += 2
                text[position++] == '"' -> return
            }
        }
    }

    private fun skipComment() {
        var depth = 1
        position += 2
        while (depth > 0 && position < text.length) {
            if (position % CHECK_INTERVAL == 0) checkCancelled()
            when {
                starts("/*") -> { depth++; position += 2 }
                starts("*/") -> { depth--; position += 2 }
                else -> position++
            }
        }
    }

    private companion object {
        const val CHECK_INTERVAL = 1024
    }
}
