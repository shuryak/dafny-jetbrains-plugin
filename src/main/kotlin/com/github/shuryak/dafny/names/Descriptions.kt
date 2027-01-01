package com.github.shuryak.dafny.names

/** The declaration without its body and contract, such as `function Weight(fact: Fact): nat`. */
internal val Symbol.header: String
    get() {
        val typed = if (type >= 0) ": $typeText" else ""
        return when (kind) {
            SymbolKind.LOCAL -> name + typed
            // Fields of a datatype have no word of their own.
            SymbolKind.FIELD -> (if (keyword == "const" || keyword == "var") "$keyword " else "") + name + typed
            SymbolKind.CONSTRUCTOR -> name + parameterText.orEmpty() + ": $typeText"
            SymbolKind.CALLABLE -> source.text(source.skipModifiers(extent.first)..signatureEnd)
            SymbolKind.TYPE -> if (isTypeParameter) "type parameter $name" else {
                val body = (at..extent.last).firstOrNull {
                    source.text(it) == "{" && source.outer[it] == source.outer[at]
                }
                source.text(source.skipModifiers(extent.first) until (body ?: (extent.last + 1))).removeSuffix(";")
            }
            SymbolKind.MODULE -> "module $qualifiedName"
            SymbolKind.IMPORT, SymbolKind.EXPORT -> "$keyword $name"
            SymbolKind.LABEL -> "label $name"
        }
    }

/** What to call the declaration, such as `lemma` or `field`. */
internal val Symbol.kindName: String
    get() = when (kind) {
        SymbolKind.TYPE -> if (isTypeParameter) "type parameter" else keyword
        SymbolKind.CALLABLE -> keyword
        SymbolKind.LOCAL -> "variable"
        else -> kind.name.lowercase()
    }

/** Last token of the parameters and results. */
private val Symbol.signatureEnd: Int
    get() {
        val end = parametersAt?.let { source.pair[it] } ?: (source.skipArguments(at + 1) - 1)
        return when (source.text(end + 1)) {
            ":" -> source.skipType(end + 2) - 1
            "returns", "yields" -> source.skip(end + 2) - 1
            else -> end
        }
    }

/** The comment right above the declaration without its stars and slashes. */
internal val Symbol.documentation: String
    get() = source.commentAbove(extent.first).lines()
        .map { it.trim().removePrefix("/**").removePrefix("/*").removeSuffix("*/").trim().trimStart('*', '/').trim() }
        .joinToString("\n").trim()
