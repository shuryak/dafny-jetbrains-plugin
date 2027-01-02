package com.github.shuryak.dafny.names

/**
 * Finds declarations by scopes and modules when Dafny has no answer: the file does not resolve,
 * another file is not part of the project, or the server does not track the name.
 */
internal class Names(
    val sources: List<Source>,
    /** Throws when the IDE needs the read lock back, for example because the user types. */
    private val checkCanceled: () -> Unit = {},
) {
    val modules by lazy {
        sources.flatMap { it.root.children }.filter { it.kind == SymbolKind.MODULE }.groupBy { it.name }
    }
    private val everyType by lazy { sources.flatMap { everyType(it.root) } }
    val types = Types(this)
    private val anyMember = HashMap<String, List<Symbol>>()

    /** The declaration at [offset] or the ones that the name refers to. */
    fun find(source: Source, offset: Int): List<Symbol> {
        val index = source.indexAt(offset)
        if (!source.isName(index)) return emptyList()
        return resolve(source, index).distinctBy { it.source.id to it.start }
    }

    /** Occurrences of [symbol] in [places] except its declaration. */
    fun usages(symbol: Symbol, places: List<Source> = sources): List<Pair<Source, Token>> {
        val local = symbol.kind == SymbolKind.LOCAL || symbol.kind == SymbolKind.LABEL
        val names = setOf(symbol.name, symbol.name + "?")
        return (if (local) listOf(symbol.source) else places).flatMap { source ->
            source.tokens.indices.filter { index ->
                val token = source.tokens[index]
                token.text in names && token.isName && !(source === symbol.source && index == symbol.at) &&
                    resolve(source, index).any { it.source === symbol.source && it.at == symbol.at }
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
                    val targets = resolve(source, path)
                    if (targets.isNotEmpty() && targets.none { it.source.id in visible }) result += source.text(path)
                }
                if (child.kind == SymbolKind.MODULE) visit(child)
            }
        }
        visit(source.root)
        return result.toList()
    }

    fun resolve(source: Source, index: Int, depth: Int = 0): List<Symbol> {
        checkCanceled()
        if (depth > LIMIT || !source.isName(index)) return emptyList()
        source.declared[index]?.let { declaration ->
            // A bare name in a pattern is a constructor if there is one.
            if (declaration.origin == Origin.PATTERN) {
                val constructors = inScope(source, index, declaration.name, depth)
                    .filter { it.kind == SymbolKind.CONSTRUCTOR }
                if (constructors.isNotEmpty()) return constructors
            }
            return listOf(declaration)
        }
        val name = source.text(index)
        val before = source.text(index - 1)
        if (before == "{:") return emptyList()
        if (before == "`") return exports(source, index, name, depth)
        if (before == ".") return member(source, index, name, depth)
        if (before in setOf("break", "continue", "@")) return source.labels(index).filter { it.name == name }
        if (source.isModulePath(index)) return module(source, index, name, depth)
        argument(source, index, name, depth)?.let { return it }
        val found = inScope(source, index, name, depth)
        // `datatype Pair = Pair(…)` gives one name to a type and its constructor.
        if (source.text(index + 1) != "(" || before == "new") return found
        return found.map { type ->
            type.constructors.firstOrNull { it.name == name } ?: type
        }
    }

    private fun matches(symbol: Symbol, name: String) =
        symbol.name == name || name.endsWith('?') && symbol.name == name.dropLast(1) &&
            (symbol.kind == SymbolKind.CONSTRUCTOR || symbol.kind == SymbolKind.TYPE)

    private fun inScope(source: Source, index: Int, name: String, depth: Int): List<Symbol> {
        for (owner in source.owners(index)) {
            if (owner.kind == SymbolKind.MODULE) {
                val found = inModule(owner, name, depth, mutableSetOf(), inherited = true)
                if (found.isNotEmpty()) return found
                continue
            }
            val local = locals(owner, index, depth) { it.name == name }.firstOrNull()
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

    /** Locals and type parameters of [owner] that can be used at [index], the closest one first. */
    fun locals(owner: Symbol, index: Int, depth: Int = 0, fits: (Symbol) -> Boolean) = owner.children.filter {
        (it.kind == SymbolKind.LOCAL || it.isTypeParameter) && index in it.extent && fits(it) &&
            !isConstructor(it, depth)
    }.sortedByDescending { it.at }

    private fun isConstructor(symbol: Symbol, depth: Int) = symbol.origin == Origin.PATTERN &&
        resolve(symbol.source, symbol.at, depth + 1).any { it.kind == SymbolKind.CONSTRUCTOR }

    /** Types that [type] takes members from: the refined one, its traits and the right side of a synonym. */
    fun bases(type: Symbol, depth: Int = 0): List<Symbol> {
        val named = (type.bases + type.type).filter { it >= 0 }.flatMap { last(type.source, it, depth) }
        return refined(type, depth) + named.filter { it.kind == SymbolKind.TYPE }
    }

    /** The same type in the module that the one around [type] refines. Members that don't change stay there. */
    fun refined(type: Symbol, depth: Int = 0): List<Symbol> =
        type.parent?.takeIf { it.path >= 0 }?.let { target(it, depth) }.orEmpty()
            .flatMap { it.children }.filter { it.kind == SymbolKind.TYPE && it.name == type.name }

    /** Modules whose names [module] sees without a qualifier. */
    fun openedBy(module: Symbol, depth: Int = 0) =
        module.children.filter { it.kind == SymbolKind.IMPORT && it.opened }.flatMap { target(it, depth) }

    private fun members(type: Symbol, name: String, depth: Int, seen: MutableSet<Symbol>): List<Symbol> {
        if (depth > LIMIT || !seen.add(type)) return emptyList()
        type.members.firstOrNull { matches(it, name) }?.let { return listOf(it) }
        type.constructors.flatMap { it.children }.firstOrNull { it.name == name }?.let { return listOf(it) }
        return bases(type, depth + 1).flatMap { members(it, name, depth + 1, seen) }
    }

    private fun inModule(
        module: Symbol, name: String, depth: Int, seen: MutableSet<Symbol>, inherited: Boolean,
    ): List<Symbol> {
        if (depth > LIMIT || !seen.add(module)) return emptyList()
        val own = module.children.filter { it.kind != SymbolKind.EXPORT && matches(it, name) }
        own.firstOrNull { it.kind != SymbolKind.IMPORT }?.let { return listOf(it) }
        own.firstOrNull()?.let { import ->
            return if (import.hasOwnName) listOf(import) else target(import, depth + 1)
        }
        module.children.filter { it.kind == SymbolKind.TYPE }.flatMap { it.constructors }
            .firstOrNull { matches(it, name) }?.let { return listOf(it) }
        if (module.kind == SymbolKind.MODULE && module.path >= 0) {
            val refined = target(module, depth + 1).flatMap { inModule(it, name, depth + 1, seen, inherited) }
            if (refined.isNotEmpty()) return refined
        }
        if (!inherited) return emptyList()
        return openedBy(module, depth + 1).flatMap { inModule(it, name, depth + 1, seen, inherited = false) }
    }

    /** Modules that a path starting at [index] can begin with. Files of the same project come from [sources]. */
    private fun module(source: Source, index: Int, name: String, depth: Int): List<Symbol> {
        for (owner in source.owners(index).filter { it.kind == SymbolKind.MODULE }) {
            val near = owner.children.filter { it.name == name && it.at != index }
            near.firstOrNull { it.kind == SymbolKind.MODULE }?.let { return listOf(it) }
            near.firstOrNull { it.hasOwnName && it.path != index }?.let { return target(it, depth + 1) }
        }
        return nearest(source, modules[name].orEmpty())
    }

    /** Module at the end of an import or `refines` path. */
    fun target(symbol: Symbol, depth: Int = 0): List<Symbol> = last(symbol.source, symbol.path, depth)
        .flatMap { if (it.kind == SymbolKind.IMPORT) target(it, depth + 1) else listOf(it) }
        .filter { it.kind == SymbolKind.MODULE }

    /** Declaration of the last name in a qualified path. */
    fun last(source: Source, from: Int, depth: Int = 0): List<Symbol> {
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
            return types.before(source, open - 1, depth + 1)?.let { members(it, name, depth + 1) }.orEmpty()
        }
        return callee(source, open, depth + 1).flatMap { called ->
            // `new C(…)` calls the constructor without a name.
            if (called.kind != SymbolKind.TYPE) called.children
            else members(called, "_ctor", depth + 1, mutableSetOf()).flatMap { it.children }
        }.filter { it.name == name }.take(1)
    }

    fun callee(source: Source, open: Int, depth: Int = 0) = resolve(source, source.calleeAt(open), depth)

    private fun member(source: Source, index: Int, name: String, depth: Int): List<Symbol> {
        val dot = index - 1
        val left = source.calleeAt(dot)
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
            if (qualifiers.any { it.kind in QUALIFIERS }) return emptyList()
        }
        val type = types.before(source, dot, depth + 1)
        if (type != null) return members(type, name, depth + 1)
        // Without a type, offer every member with this name. The IDE asks which one to open.
        return anyMember.getOrPut(name) { everyType.flatMap { candidate ->
            candidate.members.filter { matches(it, name) } +
                candidate.constructors.flatMap { it.children }.filter { it.name == name }.take(1)
        } }
    }

    private fun everyType(module: Symbol): List<Symbol> = module.children.flatMap {
        when (it.kind) {
            SymbolKind.MODULE -> everyType(it)
            SymbolKind.TYPE -> listOf(it)
            else -> emptyList()
        }
    }

    private fun members(type: Types.Type, name: String, depth: Int) = types.declarations(type, depth)
        .filter { it.kind == SymbolKind.TYPE }.flatMap { members(it, name, depth, mutableSetOf()) }
}

/** Stops cyclic imports, synonyms and values. */
internal const val LIMIT = 40

private val QUALIFIERS = setOf(SymbolKind.MODULE, SymbolKind.IMPORT, SymbolKind.TYPE)
