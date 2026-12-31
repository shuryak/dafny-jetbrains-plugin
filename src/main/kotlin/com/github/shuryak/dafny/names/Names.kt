package com.github.shuryak.dafny.names

/**
 * Finds declarations by scopes and modules when Dafny has no answer: the file does not resolve,
 * another file is not part of the project, or the server does not track the name.
 */
internal class Names(
    private val sources: List<Source>,
    /** Throws when the IDE needs the read lock back, for example because the user types. */
    private val checkCanceled: () -> Unit = {},
) {
    private val modules by lazy {
        sources.flatMap { it.root.children }.filter { it.kind == SymbolKind.MODULE }.groupBy { it.name }
    }
    private val types by lazy { sources.flatMap { everyType(it.root) } }
    private val anyMember = HashMap<String, List<Symbol>>()

    /** Where a type is written. Its names are resolved at that place. */
    private class Type(val source: Source, val at: Int, val element: Type? = null)

    /** The declaration at [offset] or the ones that the name refers to. */
    fun find(source: Source, offset: Int): List<Symbol> {
        val index = source.indexAt(offset)
        if (!source.isName(index)) return emptyList()
        return resolve(source, index, 0).distinctBy { it.source.id to it.start }
    }

    /** Occurrences of [symbol] except its declaration. */
    fun usages(symbol: Symbol): List<Pair<Source, Token>> {
        val local = symbol.kind == SymbolKind.LOCAL || symbol.kind == SymbolKind.LABEL
        val names = setOf(symbol.name, symbol.name + "?")
        return (if (local) listOf(symbol.source) else sources).flatMap { source ->
            source.tokens.indices.filter { index ->
                val token = source.tokens[index]
                token.text in names && token.isName && !(source === symbol.source && index == symbol.at) &&
                    resolve(source, index, 0).any { it.source === symbol.source && it.at == symbol.at }
            }.map { source to source.tokens[it] }
        }
    }

    /** Modules named by `import` and `refines` in [source] that only other files declare. */
    fun missingModules(source: Source, visible: Set<String>): List<String> {
        val result = linkedSetOf<String>()
        fun visit(module: Symbol) {
            for (child in module.children) {
                val path = child.path
                if (path >= 0 && (child.kind == SymbolKind.IMPORT || child.kind == SymbolKind.MODULE)) {
                    val targets = resolve(source, path, 0)
                    if (targets.isNotEmpty() && targets.none { it.source.id in visible }) result += source.text(path)
                }
                if (child.kind == SymbolKind.MODULE) visit(child)
            }
        }
        visit(source.root)
        return result.toList()
    }

    private fun resolve(source: Source, index: Int, depth: Int): List<Symbol> {
        checkCanceled()
        if (depth > LIMIT || !source.isName(index)) return emptyList()
        source.declared[index]?.let { declaration ->
            // A bare name in a pattern is a constructor if there is one.
            if (declaration.origin == Origin.PATTERN) {
                val constructors = inScope(source, index, declaration.name, depth).filter { it.kind == SymbolKind.CONSTRUCTOR }
                if (constructors.isNotEmpty()) return constructors
            }
            return listOf(declaration)
        }
        val name = source.text(index)
        val before = source.text(index - 1)
        if (before == "{:") return emptyList()
        if (before == "`") return exports(source, index, name, depth)
        if (before == ".") return member(source, index, name, depth)
        if (before in setOf("break", "continue", "@")) {
            return owners(source, index).flatMap { it.children }.filter { it.kind == SymbolKind.LABEL && it.name == name }
        }
        if (isModulePath(source, index)) return module(source, index, name, depth)
        argument(source, index, name, depth)?.let { return it }
        val found = inScope(source, index, name, depth)
        // `datatype Pair = Pair(…)` gives one name to a type and its constructor.
        if (source.text(index + 1) != "(" || before == "new") return found
        return found.map { type ->
            type.children.firstOrNull { it.kind == SymbolKind.CONSTRUCTOR && it.name == name } ?: type
        }
    }

    /** Declarations around [index], innermost first. */
    private fun owners(source: Source, index: Int): List<Symbol> {
        val chain = mutableListOf(source.root)
        while (true) {
            val inner = chain.last().children.firstOrNull {
                it.kind != SymbolKind.LOCAL && it.kind != SymbolKind.IMPORT && it.kind != SymbolKind.LABEL &&
                    it.kind != SymbolKind.CONSTRUCTOR && !it.isTypeParameter && index in it.extent
            } ?: break
            chain += inner
        }
        return chain.reversed()
    }

    private fun matches(symbol: Symbol, name: String) =
        symbol.name == name || name.endsWith('?') && symbol.name == name.dropLast(1) &&
            (symbol.kind == SymbolKind.CONSTRUCTOR || symbol.kind == SymbolKind.TYPE)

    private fun inScope(source: Source, index: Int, name: String, depth: Int): List<Symbol> {
        for (owner in owners(source, index)) {
            if (owner.kind == SymbolKind.MODULE) {
                val found = inModule(owner, name, depth, mutableSetOf(), inherited = true)
                if (found.isNotEmpty()) return found
                continue
            }
            val local = owner.children.filter {
                (it.kind == SymbolKind.LOCAL || it.isTypeParameter) &&
                    it.name == name && index in it.extent && !isConstructor(it, depth)
            }.maxByOrNull { it.at }
            if (local != null) return listOf(local)
            if (owner.kind == SymbolKind.TYPE) {
                val members = members(owner, name, depth, mutableSetOf())
                if (members.isNotEmpty()) return members
            }
        }
        // Files without modules share one implicit module.
        return nearest(source, sources.filter { it !== source }
            .flatMap { inModule(it.root, name, depth, mutableSetOf(), inherited = false) })
    }

    /** Independent programs in one project can repeat names. Prefer the ones closest to [source]. */
    private fun nearest(source: Source, symbols: List<Symbol>): List<Symbol> {
        fun distance(symbol: Symbol): Int {
            val common = source.id.commonPrefixWith(symbol.source.id).count { it == '/' }
            return symbol.source.id.count { it == '/' } + source.id.count { it == '/' } - 2 * common
        }
        val best = symbols.minOfOrNull(::distance) ?: return symbols
        return symbols.filter { distance(it) == best }
    }

    private fun isConstructor(symbol: Symbol, depth: Int) =
        symbol.origin == Origin.PATTERN && resolve(symbol.source, symbol.at, depth + 1).any { it.kind == SymbolKind.CONSTRUCTOR }

    private fun members(type: Symbol, name: String, depth: Int, seen: MutableSet<Symbol>): List<Symbol> {
        if (depth > LIMIT || !seen.add(type)) return emptyList()
        type.children.filter { !it.isTypeParameter }
            .firstOrNull { it.kind != SymbolKind.LOCAL && matches(it, name) }?.let { return listOf(it) }
        type.children.filter { it.kind == SymbolKind.CONSTRUCTOR }.flatMap { it.children }
            .firstOrNull { it.name == name }?.let { return listOf(it) }
        // Class members after a refinement stay in the refined declaration.
        val refined = type.parent?.takeIf { it.path >= 0 }?.let { target(it, depth + 1) }.orEmpty()
            .flatMap { it.children }.filter { it.kind == SymbolKind.TYPE && it.name == type.name }
        val bases = type.bases.flatMap { last(type.source, it, depth + 1) } +
            (if (type.type >= 0) last(type.source, type.type, depth + 1) else emptyList())
        return (refined + bases).filter { it.kind == SymbolKind.TYPE }.flatMap { members(it, name, depth + 1, seen) }
    }

    private fun inModule(
        module: Symbol, name: String, depth: Int, seen: MutableSet<Symbol>, inherited: Boolean,
    ): List<Symbol> {
        if (depth > LIMIT || !seen.add(module)) return emptyList()
        val own = module.children.filter { it.kind != SymbolKind.EXPORT && matches(it, name) }
        own.firstOrNull { it.kind != SymbolKind.IMPORT }?.let { return listOf(it) }
        own.firstOrNull()?.let { import ->
            return if (import.source.declared[import.at] === import) listOf(import) else target(import, depth + 1)
        }
        module.children.filter { it.kind == SymbolKind.TYPE }.flatMap { it.children }
            .firstOrNull { it.kind == SymbolKind.CONSTRUCTOR && matches(it, name) }?.let { return listOf(it) }
        if (module.kind == SymbolKind.MODULE && module.path >= 0) {
            val refined = target(module, depth + 1).flatMap { inModule(it, name, depth + 1, seen, inherited) }
            if (refined.isNotEmpty()) return refined
        }
        if (!inherited) return emptyList()
        return module.children.filter { it.kind == SymbolKind.IMPORT && it.opened }
            .flatMap { target(it, depth + 1) }
            .flatMap { inModule(it, name, depth + 1, seen, inherited = false) }
    }

    private fun isModulePath(source: Source, index: Int): Boolean {
        val before = source.text(index - 1)
        if (before in setOf("refines", "import", "opened")) return true
        return before == "=" && (source.text(index - 3) == "import" || source.text(index - 3) == "opened")
    }

    /** Modules that a path starting at [index] can begin with. Files of the same project come from [sources]. */
    private fun module(source: Source, index: Int, name: String, depth: Int): List<Symbol> {
        for (owner in owners(source, index).filter { it.kind == SymbolKind.MODULE }) {
            val near = owner.children.filter { it.name == name && it.at != index }
            near.firstOrNull { it.kind == SymbolKind.MODULE }?.let { return listOf(it) }
            near.firstOrNull { source.declared[it.at] === it && it.path != index }?.let { return target(it, depth + 1) }
        }
        return nearest(source, modules[name].orEmpty())
    }

    /** Module at the end of an import or `refines` path. */
    private fun target(symbol: Symbol, depth: Int): List<Symbol> = last(symbol.source, symbol.path, depth)
        .flatMap { if (it.kind == SymbolKind.IMPORT) target(it, depth + 1) else listOf(it) }
        .filter { it.kind == SymbolKind.MODULE }

    /** Declaration of the last name in a qualified path. */
    private fun last(source: Source, from: Int, depth: Int): List<Symbol> {
        if (depth > LIMIT) return emptyList()
        var at = from
        while (true) {
            val next = source.skipArguments(at + 1)
            if (source.text(next) == "." && source.isName(next + 1)) at = next + 1 else break
        }
        return resolve(source, at, depth + 1)
    }

    private fun exports(source: Source, index: Int, name: String, depth: Int): List<Symbol> {
        val left = resolve(source, index - 2, depth + 1)
        val exports = left.flatMap { if (it.kind == SymbolKind.IMPORT) target(it, depth + 1) else listOf(it) }
            .flatMap { it.children }.filter { it.kind == SymbolKind.EXPORT && it.name == name }
        return exports.ifEmpty { member(source, index, name, depth) }
    }

    /** A named argument or a field in a datatype update. */
    private fun argument(source: Source, index: Int, name: String, depth: Int): List<Symbol>? {
        if (source.text(index + 1) != ":=" || source.text(index - 1) !in setOf("(", ",")) return null
        val open = source.outer[index]
        if (open < 1 || source.text(open) != "(") return null
        if (source.text(open - 1) == ".") {
            return typeBefore(source, open - 1, depth + 1)?.let { members(it, name, depth + 1) }.orEmpty()
        }
        return callee(source, open, depth + 1).flatMap { it.children }.filter { it.name == name }.take(1)
    }

    private fun callee(source: Source, open: Int, depth: Int): List<Symbol> {
        var at = open - 1
        if (source.text(at) == ">") at = argumentsStart(source, at) - 1
        return resolve(source, at, depth)
    }

    private fun argumentsStart(source: Source, close: Int): Int {
        var level = 0
        var at = close
        while (at > 0) {
            when (source.text(at)) {
                ">" -> level++
                "<" -> if (--level == 0) return at
                ";", "{", "}" -> return close
            }
            at--
        }
        return close
    }

    private fun member(source: Source, index: Int, name: String, depth: Int): List<Symbol> {
        val dot = index - 1
        var left = dot - 1
        if (source.text(left) == ">") left = argumentsStart(source, left) - 1
        if (source.isName(left)) {
            val qualifiers = resolve(source, left, depth + 1)
            for (qualifier in qualifiers) {
                val found = when (qualifier.kind) {
                    SymbolKind.MODULE -> inModule(qualifier, name, depth + 1, mutableSetOf(), inherited = false)
                    SymbolKind.IMPORT -> target(qualifier, depth + 1)
                        .flatMap { inModule(it, name, depth + 1, mutableSetOf(), inherited = false) }
                    SymbolKind.TYPE -> members(qualifier, name, depth + 1, mutableSetOf())
                    else -> continue
                }
                if (found.isNotEmpty()) return found
            }
            if (qualifiers.any { it.kind in setOf(SymbolKind.MODULE, SymbolKind.IMPORT, SymbolKind.TYPE) }) return emptyList()
        }
        val type = typeBefore(source, dot, depth + 1)
        if (type != null) return members(type, name, depth + 1)
        // Without a type, offer every member with this name. The IDE asks which one to open.
        return anyMember.getOrPut(name) { types.flatMap { candidate ->
            val own = candidate.children.filter { !it.isTypeParameter }
            own.filter { it.kind != SymbolKind.LOCAL && matches(it, name) } +
                own.filter { it.kind == SymbolKind.CONSTRUCTOR }.flatMap { it.children }.filter { it.name == name }.take(1)
        } }
    }

    private fun everyType(module: Symbol): List<Symbol> = module.children.flatMap {
        when (it.kind) {
            SymbolKind.MODULE -> everyType(it)
            SymbolKind.TYPE -> listOf(it)
            else -> emptyList()
        }
    }

    private fun members(type: Type, name: String, depth: Int) = declarations(type, depth)
        .filter { it.kind == SymbolKind.TYPE }.flatMap { members(it, name, depth, mutableSetOf()) }

    private fun declarations(type: Type, depth: Int) =
        if (type.element != null) emptyList() else last(type.source, type.at, depth)

    /** Type of the expression that ends before [dot], or null if it needs real type inference. */
    private fun typeBefore(source: Source, dot: Int, depth: Int): Type? {
        if (depth > LIMIT) return null
        val at = dot - 1
        return when (source.text(at)) {
            ")" -> {
                val open = source.pair[at]
                if (open < 0) return null
                if (source.text(open - 1) == ".") return typeBefore(source, open - 1, depth + 1)
                val callable = source.isName(open - 1) || source.text(open - 1) == ">"
                if (callable) callee(source, open, depth + 1).firstNotNullOfOrNull { typeOf(it, depth + 1) }
                else typeOfExpression(source, open + 1, at, depth + 1)
            }
            "]" -> {
                val open = source.pair[at]
                if (open < 1) return null
                val collection = typeBefore(source, open, depth + 1) ?: return null
                val slice = (open + 1 until at).any { source.text(it) == ".." && source.outer[it] == open } ||
                    (open + 1 until at).any { source.text(it) == ":=" && source.outer[it] == open }
                if (slice) collection else argumentOf(collection, last = true, depth)
            }
            "this" -> owners(source, at).firstOrNull { it.kind == SymbolKind.TYPE }
                ?.let { Type(it.source, it.at) }
            else -> resolve(source, at, depth + 1).firstNotNullOfOrNull { typeOf(it, depth + 1) }
        }
    }

    private fun typeOf(symbol: Symbol, depth: Int): Type? {
        if (depth > LIMIT) return null
        val source = symbol.source
        return when {
            symbol.kind == SymbolKind.CONSTRUCTOR -> symbol.parent?.let { Type(source, it.at) }
            symbol.kind == SymbolKind.TYPE -> Type(source, symbol.at)
            symbol.type >= 0 -> Type(source, symbol.type)
            symbol.origin == Origin.VALUE -> typeOfExpression(source, symbol.value, expressionEnd(source, symbol.value), depth + 1)
            symbol.origin == Origin.ELEMENT && symbol.value >= 0 ->
                typeOfExpression(source, symbol.value, primaryEnd(source, symbol.value), depth + 1)
                    ?.let { argumentOf(it, last = false, depth) }
            symbol.origin == Origin.PATTERN -> field(symbol, depth)?.let { typeOf(it, depth + 1) }
            else -> null
        }
    }

    /** Field that a pattern variable is bound to. */
    private fun field(variable: Symbol, depth: Int): Symbol? {
        val source = variable.source
        val open = source.outer[variable.at]
        if (open < 1 || source.text(open) != "(" || !source.isName(open - 1)) return null
        val position = (open until variable.at).count { source.outer[it] == open && source.text(it) == "," }
        return resolve(source, open - 1, depth + 1).firstOrNull { it.kind == SymbolKind.CONSTRUCTOR }
            ?.children?.getOrNull(position)
    }

    private fun primaryEnd(source: Source, from: Int): Int {
        var at = from
        if (source.text(at) == "new") at++
        if (at >= source.tokens.size) return at
        at = source.skip(at)
        while (at < source.tokens.size) {
            val arguments = source.skipArguments(at)
            at = when {
                arguments > at && source.text(arguments) in setOf("(", ".") -> arguments
                source.text(at) == "(" || source.text(at) == "[" -> source.skip(at)
                source.text(at) == "." -> source.skip(minOf(at + 1, source.tokens.size - 1))
                else -> return at
            }
        }
        return at
    }

    private fun expressionEnd(source: Source, from: Int): Int {
        var at = from
        while (at < source.tokens.size && source.text(at) !in setOf(";", ",", ")", "}")) at = source.skip(at)
        return at
    }

    private fun typeOfExpression(source: Source, from: Int, end: Int, depth: Int): Type? {
        if (from !in 0 until end || end > source.tokens.size) return null
        if (source.text(from) == "new") {
            // `new Name.Make()` calls a constructor, while `new Module.Name()` creates a type of another module.
            var name = from + 1
            while (true) {
                val next = source.skipArguments(name + 1)
                if (source.text(next) != "." || resolve(source, next + 1, depth + 1).none { it.kind == SymbolKind.TYPE }) break
                name = next + 1
            }
            return resolve(source, name, depth + 1).firstOrNull { it.kind == SymbolKind.TYPE }?.let { Type(it.source, it.at) }
        }
        when (source.text(from)) {
            "if" -> {
                val then = generateSequence(from) { source.skip(it) }.first { it >= end || source.text(it) == "then" }
                val otherwise = generateSequence(then) { if (it < end) source.skip(it) else it }
                    .first { it >= end || source.text(it) == "else" }
                return typeOfExpression(source, then + 1, otherwise, depth + 1)
            }
            "{", "[" -> {
                val close = source.skip(from) - 1
                val first = generateSequence(from + 1) { source.skip(it) }.first { it >= close || source.text(it) == "," }
                return typeOfExpression(source, from + 1, first, depth + 1)?.let { Type(source, from, it) }
            }
            "set", "iset" -> source.declared[from + 1]?.let { bound ->
                val term = generateSequence(from + 1) { source.skip(it) }.first { it >= end || source.text(it) == "::" }
                val element = if (term < end) typeOfExpression(source, term + 1, end, depth + 1) else typeOf(bound, depth + 1)
                return element?.let { Type(source, from, it) }
            }
        }
        // Set and sequence operations keep the type of the left operand.
        val first = primaryEnd(source, from)
        if (first == end || source.text(first) in setOf("+", "-", "*")) return typeBefore(source, first, depth + 1)
        return null
    }

    /** Element type of a collection: the last argument when indexing a map, otherwise the first one. */
    private fun argumentOf(type: Type, last: Boolean, depth: Int): Type? {
        type.element?.let { return it }
        val source = type.source
        val word = source.text(type.at)
        if (word in setOf("set", "iset", "seq", "multiset", "map", "imap") || word.startsWith("array")) {
            if (source.text(type.at + 1) != "<") return null
            val first = type.at + 2
            if (!last) return Type(source, first)
            val next = source.skipType(first)
            return Type(source, if (source.text(next) == ",") next + 1 else first)
        }
        // Follow a synonym such as `type Facts = set<Fact>`.
        val synonym = last(source, type.at, depth + 1).firstOrNull { it.kind == SymbolKind.TYPE && it.type >= 0 } ?: return null
        return if (depth > LIMIT) null else argumentOf(Type(synonym.source, synonym.type), last, depth + 1)
    }

    private companion object {
        /** Stops cyclic imports, synonyms and values. */
        const val LIMIT = 40
    }
}
