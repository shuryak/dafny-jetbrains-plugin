package com.github.shuryak.dafny.names

/** Arguments that start with the bracket at the offset [start]. */
internal class Call(
    val start: Int, val signatures: List<Signature>, private val source: Source, private val open: Int,
) {
    /** Which of the parameters in [signature] gets the argument at [offset]. */
    fun parameter(signature: Signature, offset: Int): Int {
        val commas = source.tokens.indices.filter {
            source.outer[it] == open && source.text(it) == "," && source.tokens[it].start < offset
        }
        val first = (commas.lastOrNull() ?: open) + 1
        if (source.text(first + 1) != ":=") return commas.size
        return signature.names.indexOf(source.text(first))
    }
}

/** Parameters of a declaration as written in its source. Unnamed ones make a single item in [parameters]. */
internal class Signature(val names: List<String>, val parameters: List<String>)

/** Declarations that take the arguments after the bracket at [open]. */
internal fun Names.called(source: Source, open: Int): List<Symbol> = callee(source, open)
    // `new Name(…)` calls the constructor without a name.
    .flatMap { if (it.kind == SymbolKind.TYPE) it.members.filter { member -> member.name == "_ctor" } else listOf(it) }
    .filter { it.kind == SymbolKind.CALLABLE || it.kind == SymbolKind.CONSTRUCTOR }

/** The innermost call around [offset], or the one that starts at [start] if it is still there. */
internal fun Names.callAround(source: Source, offset: Int, start: Int? = null): Call? {
    val before = source.tokens.indexOfLast { it.start < offset }
    var open = if (source.text(before) == "(") before else source.outer.getOrElse(before) { -1 }
    while (open > 0 && source.text(open) != "{") {
        val at = source.tokens[open].start
        if (source.text(open) == "(" && (start == null || at == start)) {
            val declares = source.declared[source.calleeAt(open)]?.parametersAt == open
            val signatures = if (declares) emptyList() else called(source, open).mapNotNull(Symbol::signature)
            if (signatures.isNotEmpty()) return Call(at, signatures, source, open)
        }
        open = source.outer[open]
    }
    return null
}

/** Index of the bracket that opens the parameters, or null if there are none. */
internal val Symbol.parametersAt: Int?
    get() {
        var open = source.skipArguments(at + 1)
        if (source.text(open) == "[") open = source.skip(open)
        return open.takeIf { source.text(it) == "(" && source.pair[it] > it }
    }

/** Parameters with a name. */
internal val Symbol.parameters: List<Symbol>
    get() = parametersAt?.let { open -> children.filter { source.outer[it.at] == open } }.orEmpty()

private val Symbol.signature: Signature?
    get() {
        val open = parametersAt ?: return null
        val named = parameters
        // A type such as `map<int, int>` has commas too, so each parameter starts at the one before its name.
        val starts = named.map { parameter ->
            (parameter.at downTo open).first { it == open || source.text(it) == "," } + 1
        }
        val ends = starts.drop(1).map { it - 2 } + (source.pair[open] - 1)
        val written = starts.zip(ends) { first, last -> source.text(first..last) }.ifEmpty {
            listOf(source.text(open + 1 until source.pair[open])).filter(String::isNotEmpty)
        }
        return Signature(named.map { it.name }, written)
    }
