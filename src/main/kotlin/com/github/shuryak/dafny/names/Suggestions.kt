package com.github.shuryak.dafny.names

/** A name or a keyword to insert. Built-in members and keywords have no [symbol]. */
internal class Suggestion(val text: String, val symbol: Symbol?, val role: Role, val type: String? = null) {
    enum class Role { KEYWORD, NAME, ARGUMENT, MEMBER, LOCAL, CASE }
}

/**
 * Names that can be typed at a place. Dafny suggests only class members after a dot,
 * so this follows the same scopes, imports and types as [Names].
 */
internal class Suggestions(
    private val names: Names,
    /** Whether Dafny compiles a file together with the current one. */
    private val visible: (Source) -> Boolean = { true },
) {
    private class Found {
        val symbols = LinkedHashMap<String, Symbol>()
        fun add(name: String, symbol: Symbol) { symbols.putIfAbsent(name, symbol) }
        fun add(symbol: Symbol) { if (symbol.source.isName(symbol.at)) add(symbol.name, symbol) }
    }

    /** Suggestions for the word that ends at [offset]. An empty list means that the place is unknown. */
    fun at(source: Source, offset: Int): List<Suggestion> {
        if (source.commentAt(offset) != null) return emptyList()
        val touched = source.indexAt(offset - 1)
        val token = source.tokens.getOrNull(touched)
        if (token?.kind == TokenKind.LITERAL) return emptyList()
        val typed = token?.kind == TokenKind.WORD
        // Without a typed word, this is the token after the caret.
        val index = if (typed) touched else source.tokens.indexOfFirst { it.start >= offset }
            .let { if (it < 0) source.tokens.size else it }
        val before = source.text(index - 1)
        return when {
            before == "{:" || before == "@" -> emptyList()
            before == "." -> members(source, index - 1)
            before == "`" -> frame(source, index - 1)
            before == "break" || before == "continue" -> labels(source, index - 1)
            names.isModulePath(source, index) -> modules(source, index)
            declares(source, index, typed) -> emptyList()
            else -> scope(source, index, if (typed) index else index - 1, before)
        }
    }

    /** The user invents a name here. */
    private fun declares(source: Source, index: Int, typed: Boolean): Boolean {
        val before = source.text(index - 1)
        if (before in NAMED || before == "opened") return true
        if (typed) source.declared[index]?.let { return it.origin != Origin.PATTERN }
        if (before != "(" && before != ",") return false
        val open = if (before == "(") index - 1 else source.outer[index - 1]
        if (open < 1 || source.text(open) != "(") return false
        var owner = open - 1
        if (source.text(owner) == ">") owner = names.argumentsStart(source, owner) - 1
        return source.text(owner) in setOf("returns", "yields", "constructor") ||
            source.declared[owner]?.kind in setOf(SymbolKind.CALLABLE, SymbolKind.CONSTRUCTOR, SymbolKind.TYPE)
    }

    private fun Found.suggest(role: Suggestion.Role) = symbols.map { (name, symbol) -> Suggestion(name, symbol, role) }

    private fun labels(source: Source, index: Int) = Found().apply {
        names.owners(source, index).flatMap { it.children }.filter { it.kind == SymbolKind.LABEL }.forEach(::add)
    }.suggest(Suggestion.Role.NAME)

    private fun modules(source: Source, index: Int): List<Suggestion> {
        val around = names.owners(source, index - 1).filter { it.kind == SymbolKind.MODULE }
        return Found().apply {
            for (owner in around) {
                owner.children.filter { child ->
                    child.kind == SymbolKind.MODULE || child.kind == SymbolKind.IMPORT &&
                        source.declared[child.at] === child && child.path != index && index != child.at
                }.forEach(::add)
            }
            names.modules.values.forEach { add(it.first()) }
            around.forEach { symbols.remove(it.name) }
        }.suggest(Suggestion.Role.NAME)
    }

    private fun scope(source: Source, index: Int, place: Int, before: String): List<Suggestion> {
        val found = Found()
        val local = mutableSetOf<Symbol>()
        for (owner in names.owners(source, place)) {
            if (owner.kind == SymbolKind.MODULE) {
                found.module(owner, inherited = true)
                continue
            }
            owner.children.filter {
                (it.kind == SymbolKind.LOCAL || it.isTypeParameter) && place in it.extent &&
                    source.isName(it.at) && it.at != index && !names.isConstructor(it, 0)
            }.sortedByDescending { it.at }.forEach { found.add(it); local += it }
            if (owner.kind == SymbolKind.TYPE) found.type(owner)
        }
        for (other in names.sources) if (other !== source && visible(other)) found.module(other.root, inherited = false)

        val update = updatedType(source, index)
        if (update != null) return update
        val typeOnly = isType(source, index)
        val roles = found.symbols.filterValues { !typeOnly || it.kind in TYPE_KINDS }.map { (name, symbol) ->
            Suggestion(name, symbol, when {
                before == "case" && symbol.kind == SymbolKind.CONSTRUCTOR -> Suggestion.Role.CASE
                symbol in local -> Suggestion.Role.LOCAL
                else -> Suggestion.Role.NAME
            })
        }
        val words = if (typeOnly) TYPE_WORDS else KEYWORDS
        return roles + arguments(source, index) + words.map { Suggestion(it, null, Suggestion.Role.KEYWORD) }
    }

    /** Only a type fits here. */
    private fun isType(source: Source, index: Int): Boolean = when (source.text(index - 1)) {
        "new", "extends", "as", "is" -> true
        ":" -> source.text(index - 2) == ")" ||
            source.declared[index - 2]?.kind in setOf(SymbolKind.LOCAL, SymbolKind.FIELD, SymbolKind.CALLABLE)
        "<" -> source.text(index - 2) in COLLECTIONS
        else -> false
    }

    /** Fields in `value.(field := …)`. */
    private fun updatedType(source: Source, index: Int): List<Suggestion>? {
        val open = argumentsAround(source, index) ?: return null
        if (source.text(open - 1) != ".") return null
        val types = names.typeBefore(source, open - 1, 0)?.let { names.declarations(it, 0) }.orEmpty()
        return Found().apply {
            types.flatMap { it.children }.filter { it.kind == SymbolKind.CONSTRUCTOR }.flatMap { it.children }.forEach(::add)
        }.suggest(Suggestion.Role.ARGUMENT)
    }

    /** Names of parameters for `Call(parameter := …)`. */
    private fun arguments(source: Source, index: Int): List<Suggestion> {
        val open = argumentsAround(source, index) ?: return emptyList()
        return Found().apply {
            names.callee(source, open, 0).filter { it.kind == SymbolKind.CALLABLE || it.kind == SymbolKind.CONSTRUCTOR }
                .flatMap(::parameters).forEach(::add)
        }.suggest(Suggestion.Role.ARGUMENT)
    }

    private fun argumentsAround(source: Source, index: Int): Int? {
        val open = when (source.text(index - 1)) {
            "(" -> index - 1
            "," -> source.outer[index - 1]
            else -> return null
        }
        return open.takeIf { it > 0 && source.text(it) == "(" }
    }

    private fun parameters(callable: Symbol): List<Symbol> {
        val source = callable.source
        val open = source.parametersOf(callable) ?: return emptyList()
        return callable.children.filter { source.outer[it.at] == open }
    }

    private fun members(source: Source, dot: Int): List<Suggestion> {
        val found = Found()
        var left = dot - 1
        if (source.text(left) == ">") left = names.argumentsStart(source, left) - 1
        val exported = isExport(source, left)
        for (qualifier in names.resolve(source, left, 0)) {
            when (qualifier.kind) {
                SymbolKind.MODULE -> found.module(qualifier, inherited = false)
                SymbolKind.IMPORT -> names.target(qualifier, 0).forEach { found.module(it, inherited = false) }
                SymbolKind.TYPE -> found.type(qualifier) {
                    exported || it.kind == SymbolKind.CONSTRUCTOR || it.isStatic || it.keyword == "constructor"
                }
                else -> continue
            }
            return found.suggest(Suggestion.Role.MEMBER)
        }
        val type = names.typeBefore(source, dot, 0) ?: return emptyList()
        for (declaration in names.declarations(type, 0).filter { it.kind == SymbolKind.TYPE }) {
            found.type(declaration) { it.kind != SymbolKind.CONSTRUCTOR && it.keyword != "constructor" }
            found.discriminators(declaration)
        }
        return found.suggest(Suggestion.Role.MEMBER) +
            builtIn(type, 0).map { (name, result) -> Suggestion(name, null, Suggestion.Role.MEMBER, result) }
    }

    /** An export list names any member of a type. */
    private fun isExport(source: Source, index: Int): Boolean {
        var at = index
        while (source.isName(at) || source.text(at) in setOf(".", ",", "provides", "reveals")) at--
        return source.text(at) == "export"
    }

    /** Fields in ``object`field``. */
    private fun frame(source: Source, tick: Int): List<Suggestion> {
        val type = names.typeBefore(source, tick, 0)
        val owners = if (type != null) names.declarations(type, 0)
            else names.owners(source, tick).filter { it.kind == SymbolKind.TYPE }
        return Found().apply { owners.forEach { owner -> type(owner) { it.kind == SymbolKind.FIELD } } }
            .suggest(Suggestion.Role.MEMBER)
    }

    private fun builtIn(type: Names.Type, depth: Int): List<Pair<String, String>> {
        if (type.element != null || depth > MAX_SYNONYMS) return emptyList()
        val word = type.source.text(type.at)
        return when {
            word == "map" || word == "imap" -> listOf("Keys" to "set", "Values" to "set", "Items" to "set")
            word == "real" -> listOf("Floor" to "int")
            word.matches(ARRAY) -> word.filter(Char::isDigit).toIntOrNull()?.takeIf { it in 2..16 }
                ?.let { size -> List(size) { "Length$it" to "int" } } ?: listOf("Length" to "int")
            else -> names.declarations(type, depth).filter { it.kind == SymbolKind.TYPE && it.type >= 0 }
                .flatMap { builtIn(Names.Type(it.source, it.type), depth + 1) }
        }
    }

    private fun Found.discriminators(type: Symbol) = type.children.filter { it.kind == SymbolKind.CONSTRUCTOR }
        .forEach { add(it.name + "?", it) }

    // The order matters: the first declaration with a name hides the rest, as in Names.
    private fun Found.type(type: Symbol, seen: MutableSet<Symbol> = mutableSetOf(), fits: (Symbol) -> Boolean = { true }) {
        if (!seen.add(type)) return
        val own = type.children.filter { !it.isTypeParameter && it.kind != SymbolKind.LOCAL }
        own.filter(fits).forEach(::add)
        for (constructor in own.filter { it.kind == SymbolKind.CONSTRUCTOR }) {
            constructor.children.filter { !it.name.endsWith('?') && fits(it) }.forEach(::add)
        }
        val refined = type.parent?.takeIf { it.path >= 0 }?.let { names.target(it, 0) }.orEmpty()
            .flatMap { it.children }.filter { it.kind == SymbolKind.TYPE && it.name == type.name }
        val bases = (type.bases + type.type).filter { it >= 0 }.flatMap { names.last(type.source, it, 0) }
        (refined + bases).filter { it.kind == SymbolKind.TYPE }.forEach { type(it, seen, fits) }
    }

    private fun Found.module(module: Symbol, inherited: Boolean, seen: MutableSet<Symbol> = mutableSetOf()) {
        if (!seen.add(module)) return
        val own = module.children.filter { it.kind != SymbolKind.EXPORT }
        own.filter { it.kind != SymbolKind.IMPORT }.forEach(::add)
        for (import in own.filter { it.kind == SymbolKind.IMPORT }) {
            if (import.source.declared[import.at] === import) add(import)
            else names.target(import, 0).forEach { add(import.name, it) }
        }
        own.filter { it.kind == SymbolKind.TYPE }.flatMap { it.children }
            .filter { it.kind == SymbolKind.CONSTRUCTOR }.forEach(::add)
        if (module.path >= 0) names.target(module, 0).forEach { module(it, inherited, seen) }
        if (inherited) own.filter { it.kind == SymbolKind.IMPORT && it.opened }.flatMap { names.target(it, 0) }
            .forEach { module(it, inherited = false, seen) }
    }

    private companion object {
        const val MAX_SYNONYMS = 10
        val ARRAY = Regex("array\\d*\\??")
        val TYPE_KINDS = setOf(SymbolKind.TYPE, SymbolKind.MODULE, SymbolKind.IMPORT)
        val COLLECTIONS = setOf("set", "iset", "seq", "multiset", "map", "imap", "array")
        val TYPE_WORDS = COLLECTIONS + setOf("bool", "char", "int", "nat", "object", "real", "string", "ORDINAL")
        /** Words that a new name follows. */
        val NAMED = setOf("module", "class", "trait", "datatype", "codatatype", "type", "newtype", "const", "var", "label",
            "method", "function", "predicate", "lemma", "iterator", "constructor", "export")
    }
}

/** Index of the bracket that opens the parameters of [callable], or null if it has none. */
internal fun Source.parametersOf(callable: Symbol): Int? {
    var at = skipArguments(callable.at + 1)
    if (text(at) == "[") at = skip(at)
    return at.takeIf { text(it) == "(" && pair[it] > it }
}

/** Parameters as written in the source, such as `(x: int)`. */
internal val Symbol.parameters: String?
    get() = if (kind != SymbolKind.CALLABLE && kind != SymbolKind.CONSTRUCTOR) null
        else source.parametersOf(this)?.let { source.text(it..source.pair[it]) }

/** The declared type or results, or the word that declares a symbol without them. */
internal val Symbol.typeText: String?
    get() {
        if (type >= 0 && kind != SymbolKind.TYPE) return source.text(type until source.skipType(type))
        return when (kind) {
            SymbolKind.CONSTRUCTOR -> parent?.name
            SymbolKind.CALLABLE -> {
                val open = source.parametersOf(this)?.let { source.pair[it] + 1 }?.takeIf { source.text(it) == "returns" }
                if (open == null || source.text(open + 1) != "(") keyword else source.text(open + 1..source.pair[open + 1])
            }
            SymbolKind.MODULE -> "module"
            SymbolKind.IMPORT -> "import"
            SymbolKind.TYPE -> if (isTypeParameter) "type parameter" else keyword
            else -> null
        }
    }
