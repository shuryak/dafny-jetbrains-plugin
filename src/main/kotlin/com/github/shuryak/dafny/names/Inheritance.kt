package com.github.shuryak.dafny.names

/** Links traits with the types that extend them, and modules with the ones that refine them. */
internal class Inheritance(private val names: Names) {
    private val inheritors: Map<Symbol, List<Symbol>> by lazy {
        val pairs = names.sources.flatMap { scopes(it.root) }.flatMap { scope -> parents(scope).map { it to scope } }
        pairs.groupBy({ it.first }, { it.second })
    }

    /** Types that extend [symbol], modules that refine it or members that implement it, also indirectly. */
    fun implementations(symbol: Symbol): List<Symbol> {
        if (symbol.isScope) return heirs(symbol)
        val owner = symbol.owner ?: return emptyList()
        return heirs(owner).mapNotNull { it.member(symbol.name) }
    }

    /** What [symbol] extends, refines or implements directly. */
    fun supers(symbol: Symbol): List<Symbol> {
        if (symbol.isScope) return parents(symbol).distinct()
        val seen = mutableSetOf<Symbol>()
        fun above(owner: Symbol): List<Symbol> = parents(owner).filter(seen::add)
            .flatMap { parent -> parent.member(symbol.name)?.let(::listOf) ?: above(parent) }
        return symbol.owner?.let(::above).orEmpty() - symbol
    }

    private fun heirs(symbol: Symbol): List<Symbol> {
        val found = linkedSetOf(symbol)
        val queue = ArrayDeque(found)
        while (queue.isNotEmpty()) queue += inheritors[queue.removeFirst()].orEmpty().filter(found::add)
        return found.drop(1)
    }

    private fun parents(scope: Symbol): List<Symbol> {
        if (scope.kind == SymbolKind.MODULE) return if (scope.path >= 0) names.target(scope) else emptyList()
        return names.refined(scope) + scope.bases.flatMap { original(scope.source, it) }
    }

    /** The type at [at] behind synonyms such as `type Alias = Trait`. */
    private fun original(source: Source, at: Int, depth: Int = 0): List<Symbol> =
        if (depth > LIMIT) emptyList() else names.last(source, at).filter { it.kind == SymbolKind.TYPE }.flatMap {
            if (it.keyword == "type" && it.type >= 0) original(it.source, it.type, depth + 1) else listOf(it)
        }

    private fun scopes(owner: Symbol): List<Symbol> =
        owner.children.filter { it.isScope }.flatMap { listOf(it) + scopes(it) }

    private val Symbol.isScope get() = kind == SymbolKind.MODULE || kind == SymbolKind.TYPE && !isTypeParameter

    /** The type or the named module of a member that others can implement. */
    private val Symbol.owner get() = parent?.takeIf { kind in MEMBERS && it.at >= 0 && it.isScope && name != "_ctor" }

    private fun Symbol.member(name: String) = children.firstOrNull { it.kind in MEMBERS && it.name == name }

    private companion object {
        val MEMBERS = setOf(SymbolKind.CALLABLE, SymbolKind.FIELD)
    }
}
