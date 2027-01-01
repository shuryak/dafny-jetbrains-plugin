package com.github.shuryak.dafny.names

/** Types of expressions, as far as [names] can tell them without real type inference. */
internal class Types(private val names: Names) {
    /** Where a type is written. Its names are resolved at that place. */
    class Type(val source: Source, val at: Int, val element: Type? = null)

    /** Declarations of the type itself. Built-in types have none. */
    fun declarations(type: Type, depth: Int = 0) =
        if (type.element != null) emptyList() else names.last(type.source, type.at, depth)

    /** Type of the expression that ends before [dot], or null if it needs real type inference. */
    fun before(source: Source, dot: Int, depth: Int = 0): Type? {
        if (depth > LIMIT) return null
        val at = dot - 1
        return when (source.text(at)) {
            ")" -> {
                val open = source.pair[at]
                if (open < 0) return null
                if (source.text(open - 1) == ".") return before(source, open - 1, depth + 1)
                val callable = source.isName(open - 1) || source.text(open - 1) == ">"
                if (callable) names.callee(source, open, depth + 1).firstNotNullOfOrNull { of(it, depth + 1) }
                else ofExpression(source, open + 1, at, depth + 1)
            }
            "]" -> {
                val open = source.pair[at]
                if (open < 1) return null
                val collection = before(source, open, depth + 1) ?: return null
                // A slice and an update keep the type of the collection.
                val whole = (open + 1 until at).any { source.text(it) in WHOLE && source.outer[it] == open }
                if (whole) collection else argumentOf(collection, last = true, depth)
            }
            "this" -> source.owners(at).firstOrNull { it.kind == SymbolKind.TYPE }
                ?.let { Type(it.source, it.at) }
            else -> names.resolve(source, at, depth + 1).firstNotNullOfOrNull { of(it, depth + 1) }
        }
    }

    private fun of(symbol: Symbol, depth: Int): Type? {
        if (depth > LIMIT) return null
        val source = symbol.source
        return when {
            symbol.kind == SymbolKind.CONSTRUCTOR -> symbol.parent?.let { Type(source, it.at) }
            symbol.kind == SymbolKind.TYPE -> Type(source, symbol.at)
            symbol.type >= 0 -> Type(source, symbol.type)
            symbol.origin == Origin.VALUE ->
                ofExpression(source, symbol.value, source.expressionEnd(symbol.value), depth + 1)
            symbol.origin == Origin.ELEMENT && symbol.value >= 0 ->
                ofExpression(source, symbol.value, source.primaryEnd(symbol.value), depth + 1)
                    ?.let { argumentOf(it, last = false, depth) }
            symbol.origin == Origin.PATTERN -> field(symbol, depth)?.let { of(it, depth + 1) }
            else -> null
        }
    }

    /** Field that a pattern variable is bound to. */
    private fun field(variable: Symbol, depth: Int): Symbol? {
        val source = variable.source
        val open = source.outer[variable.at]
        if (open < 1 || source.text(open) != "(" || !source.isName(open - 1)) return null
        val position = (open until variable.at).count { source.outer[it] == open && source.text(it) == "," }
        return names.resolve(source, open - 1, depth + 1).firstOrNull { it.kind == SymbolKind.CONSTRUCTOR }
            ?.children?.getOrNull(position)
    }

    private fun ofExpression(source: Source, from: Int, end: Int, depth: Int): Type? {
        if (from !in 0 until end || end > source.tokens.size) return null
        if (source.text(from) == "new") {
            // `new Name.Make()` calls a constructor, while `new Module.Name()` creates a type of another module.
            fun typeAt(name: Int) = names.resolve(source, name, depth + 1).firstOrNull { it.kind == SymbolKind.TYPE }
            var created = typeAt(from + 1)
            var next = source.skipArguments(from + 2)
            while (source.text(next) == ".") {
                created = typeAt(next + 1) ?: break
                next = source.skipArguments(next + 2)
            }
            return created?.let { Type(it.source, it.at) }
        }
        when (source.text(from)) {
            "if" -> {
                val then = generateSequence(from) { source.skip(it) }.first { it >= end || source.text(it) == "then" }
                val otherwise = generateSequence(then) { if (it < end) source.skip(it) else it }
                    .first { it >= end || source.text(it) == "else" }
                return ofExpression(source, then + 1, otherwise, depth + 1)
            }
            "{", "[" -> {
                val close = source.skip(from) - 1
                val first = generateSequence(from + 1) { source.skip(it) }
                    .first { it >= close || source.text(it) == "," }
                return ofExpression(source, from + 1, first, depth + 1)?.let { Type(source, from, it) }
            }
            "set", "iset" -> source.declared[from + 1]?.let { bound ->
                val term = generateSequence(from + 1) { source.skip(it) }
                    .first { it >= end || source.text(it) == "::" }
                val element = if (term < end) ofExpression(source, term + 1, end, depth + 1)
                    else of(bound, depth + 1)
                return element?.let { Type(source, from, it) }
            }
        }
        // Set and sequence operations keep the type of the left operand.
        val first = source.primaryEnd(from)
        if (first == end || source.text(first) in setOf("+", "-", "*")) return before(source, first, depth + 1)
        return null
    }

    /** Element type of a collection: the last argument when indexing a map, otherwise the first one. */
    private fun argumentOf(type: Type, last: Boolean, depth: Int): Type? {
        type.element?.let { return it }
        val source = type.source
        val word = source.text(type.at)
        if (word in COLLECTIONS || word.startsWith("array")) {
            if (source.text(type.at + 1) != "<") return null
            val first = type.at + 2
            if (!last) return Type(source, first)
            val next = source.skipType(first)
            return Type(source, if (source.text(next) == ",") next + 1 else first)
        }
        // Follow a synonym such as `type Facts = set<Fact>`.
        val synonym = names.last(source, type.at, depth + 1)
            .firstOrNull { it.kind == SymbolKind.TYPE && it.type >= 0 }
        if (synonym == null || depth > LIMIT) return null
        return argumentOf(Type(synonym.source, synonym.type), last, depth + 1)
    }

    private companion object {
        val WHOLE = setOf("..", ":=")
    }
}

internal val COLLECTIONS = setOf("set", "iset", "seq", "multiset", "map", "imap")
