package com.github.shuryak.dafny.names

/** Why a name can't be changed safely. */
internal class RenameProblem(message: String) : Exception(message)

/**
 * Finds what to change together with one name. It refuses when names alone don't give a certain answer:
 * a half-finished rename is worse than none.
 */
internal class Renaming(
    private val sources: List<Source>,
    /** Sources that form one program with the name. What is unclear in the others has nothing to do with it. */
    private val linked: Set<String> = sources.map { it.id }.toSet(),
    private val checkCanceled: () -> Unit = {},
) {
    /** A name in a source, without the question mark of `Known?`. */
    data class Occurrence(val source: String, val start: Int)

    private val names = Names(sources, checkCanceled)
    private val inheritance = Inheritance(names)

    /** The name at [offset], its declarations and uses, or a [RenameProblem]. */
    fun occurrences(source: Source, offset: Int): Pair<String, Set<Occurrence>> {
        val symbols = names.find(source, offset)
        val first = symbols.firstOrNull() ?: throw RenameProblem("The declaration of this name isn't in the project.")
        val family = family(first)
        if (!family.containsAll(symbols)) throw RenameProblem("This name can refer to several declarations.")
        if (family.any { it.source.text(it.at) != it.name }) {
            throw RenameProblem("This declaration has no name to change.")
        }
        val found = linkedSetOf<Occurrence>()
        val isLocal = first.kind == SymbolKind.LOCAL || first.kind == SymbolKind.LABEL
        for (place in if (isLocal) listOf(first.source) else sources) for (index in place.tokens.indices) {
            val token = place.tokens[index]
            val matches = token.text == first.name || token.text == first.name + "?"
            if (!matches || !token.isName || place.text(index - 1) in ATTRIBUTES) continue
            val targets = names.resolve(place, index)
            val own = targets.count { it in family }
            // A member after a dot is never a local name.
            val unknown = targets.isEmpty() && !(isLocal && place.text(index - 1) == ".")
            if (unknown || own > 0 && own < targets.size) {
                if (place.id !in linked) continue
                val line = "line ${place.line(token.start)} of ${place.id.substringAfterLast('/')}"
                throw RenameProblem("It isn't clear what ${token.text} means on $line.")
            }
            if (own > 0) found += Occurrence(place.id, token.start)
        }
        return first.name to found
    }

    /** What to change to call the name at [offset] [newName]. The result must mean the same as before. */
    fun rename(source: Source, offset: Int, newName: String): Set<Occurrence> {
        val (oldName, found) = occurrences(source, offset)
        val changes = found.groupBy({ it.source }, { it.start }).mapValues { it.value.sorted() }
        val growth = newName.length - oldName.length
        fun Occurrence.moved() = copy(start = start + growth * changes[this.source].orEmpty().count { it < start })
        val renamed = sources.map { place ->
            changes[place.id]?.let { Source(place.id, place.replace(it, oldName.length, newName)) } ?: place
        }
        val origin = found.first { it.source == source.id && offset in it.start..it.start + oldName.length + 1 }.moved()
        val after = Renaming(renamed, linked, checkCanceled)
        val place = renamed.first { it.id == source.id }
        val same = try {
            after.occurrences(place, origin.start).second == found.map { it.moved() }.toSet()
        } catch (_: RenameProblem) {
            false
        }
        if (!same || after.isDeclaredTwice(place, origin.start)) {
            throw RenameProblem("$newName already means something else here.")
        }
        return found
    }

    private fun isDeclaredTwice(source: Source, offset: Int): Boolean {
        val family = family(names.find(source, offset).first())
        return family.any { symbol ->
            symbol.parent?.children.orEmpty().any {
                it !in family && it.name == symbol.name && it.at >= 0 && it.kind != SymbolKind.EXPORT &&
                    // Blocks of one method can repeat a name.
                    it.source.outer[it.at] == symbol.source.outer[symbol.at]
            }
        }
    }

    /** Declarations that must keep one name: overridden members and fields that constructors share. */
    private fun family(symbol: Symbol): Set<Symbol> {
        val found = linkedSetOf(symbol)
        val queue = ArrayDeque(found)
        while (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            val shared = next.parent?.takeIf { it.kind == SymbolKind.CONSTRUCTOR }?.parent?.constructors.orEmpty()
                .flatMap { it.children }
            queue += (shared + inheritance.supers(next) + inheritance.implementations(next))
                .filter { it.name == symbol.name && found.add(it) }
        }
        return found
    }

    private companion object {
        val ATTRIBUTES = setOf("{:", "@")
    }
}
