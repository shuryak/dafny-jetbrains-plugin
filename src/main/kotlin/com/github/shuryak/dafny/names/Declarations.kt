package com.github.shuryak.dafny.names

private val TYPES = setOf("datatype", "codatatype", "type", "newtype", "class", "trait")
private val CALLABLES = setOf("function", "predicate", "method", "lemma", "constructor", "iterator")
private val STARTS = TYPES + CALLABLES + setOf("module", "import", "export", "include", "const")
private val CLAUSES = setOf("requires", "ensures", "reads", "modifies", "decreases", "invariant", "witness")
private val QUANTIFIERS = setOf("forall", "exists", "set", "iset", "map", "imap")

/** Fills [Source.root] with everything that has a name. */
internal class Declarations(private val source: Source) {
    private fun text(index: Int) = source.text(index)

    private fun declare(kind: SymbolKind, at: Int, parent: Symbol, extent: IntRange = parent.extent): Symbol =
        Symbol(source, kind, at, parent, extent).also {
            parent.children += it
            source.declared[at] = it
        }

    /** Whether the attributes, modifiers or the keyword of a declaration start at [index]. */
    private fun isStart(index: Int, inType: Boolean): Boolean {
        val keyword = source.skipModifiers(index)
        if (text(keyword) == "var") return inType
        return text(keyword) in STARTS && text(index - 1) != "by" && text(keyword + 1) !in setOf(":", ":=", ".", ",", ")")
    }

    /** Whether `var` at [index] starts an expression rather than a field, for example after `ensures`. */
    private fun isLet(index: Int): Boolean {
        val before = source.tokens.getOrNull(index - 1) ?: return false
        return text(index) == "var" && when (before.kind) {
            TokenKind.SYMBOL -> before.text !in setOf(")", "]", "}", ">", "{", ";", "*")
            TokenKind.WORD -> before.text in CLAUSES + setOf("then", "else", "in")
            TokenKind.LITERAL -> false
        }
    }

    private fun declarationEnd(from: Int, limit: Int, inType: Boolean): Int {
        var at = from
        while (at < limit) {
            if (isLet(at)) {
                // The body of `var x := 1; var y := 2; x + y` follows the last semicolon.
                while (at < limit && text(at) == "var") {
                    at = generateSequence(at + 1, source::skip)
                        .first { it >= limit || text(it) == ";" || isStart(it, false) }
                    if (text(at) == ";") at++
                }
                continue
            }
            if (isStart(at, inType)) return at
            at = source.skip(at)
        }
        return limit
    }

    fun collect(module: Symbol, from: Int, limit: Int) = members(module, from, limit, false)

    private fun members(owner: Symbol, from: Int, limit: Int, inType: Boolean) {
        var at = from
        while (at < limit) {
            if (!isStart(at, inType)) {
                at = source.skip(at)
                continue
            }
            val keyword = source.skipModifiers(at)
            val next = declarationEnd(keyword + 1, limit, inType)
            val extent = at until next
            when (text(keyword)) {
                "module" -> module(owner, keyword, extent)
                "import" -> import(owner, keyword)
                "export" -> if (source.isName(keyword + 1)) declare(SymbolKind.EXPORT, keyword + 1, owner, extent)
                "const", "var" -> fields(owner, keyword, extent)
                in TYPES -> type(owner, keyword, extent)
                in CALLABLES -> callable(owner, keyword, extent)
            }
            at = next
        }
    }

    private fun module(owner: Symbol, keyword: Int, extent: IntRange) {
        val limit = extent.last + 1
        var at = attributes(keyword + 1)
        while (source.isName(at) && text(at + 1) == ".") at += 2
        if (!source.isName(at)) return
        val module = declare(SymbolKind.MODULE, at, owner, extent)
        while (at < limit && text(at) != "{") {
            if (text(at) == "refines") module.path = at + 1
            at++
        }
        if (at < limit) collect(module, at + 1, source.skip(at) - 1)
    }

    private fun import(owner: Symbol, keyword: Int) {
        var at = keyword + 1
        val opened = text(at) == "opened"
        if (opened) at++
        if (!source.isName(at)) return
        val path = if (text(at + 1) == "=") at + 2 else at
        if (path == at) while (text(at + 1) == "." && source.isName(at + 2)) at += 2
        val import = Symbol(source, SymbolKind.IMPORT, at, owner, owner.extent)
        owner.children += import
        // `import A` only mentions the module. `import B = A` also introduces a name.
        if (path != at && text(path - 1) == "=") source.declared[at] = import
        import.path = path
        import.opened = opened
    }

    private fun fields(owner: Symbol, keyword: Int, extent: IntRange) {
        val limit = extent.last + 1
        var at = attributes(keyword + 1)
        while (at < limit && source.isName(at)) {
            val field = declare(SymbolKind.FIELD, at, owner, extent)
            at++
            if (text(at) == ":") {
                field.type = at + 1
                at = source.skipType(at + 1)
            }
            if (text(at) == ":=") {
                field.origin = Origin.VALUE
                field.value = at + 1
                locals(field, at + 1, limit)
            }
            if (text(at) != ",") return
            at++
        }
    }

    private fun type(owner: Symbol, keyword: Int, extent: IntRange) {
        val limit = extent.last + 1
        val name = attributes(keyword + 1)
        if (!source.isName(name)) return
        val type = declare(SymbolKind.TYPE, name, owner, extent)
        var at = typeParameters(type, name + 1)
        while (at < limit && text(at) != "=" && text(at) != "{") {
            if (text(at) == "extends" || type.bases.isNotEmpty() && text(at) == ",") type.bases += at + 1
            at = source.skip(at)
        }
        if (text(at) == "=" && at < limit) {
            at++
            if (text(keyword).endsWith("datatype")) at = constructors(type, at, limit)
            else if (source.isName(at) && text(at + 1) in setOf(":", "|")) {
                val body = bodyStart(at + 1, limit)
                val bound = declare(SymbolKind.LOCAL, at, type, at until body)
                if (text(at + 1) == ":") {
                    bound.type = at + 2
                    type.type = at + 2
                }
                locals(type, at + 1, body)
                at = body
            } else {
                type.type = at
                at = source.skipType(at)
            }
        }
        if (at < limit && text(at) == "{") members(type, at + 1, source.skip(at) - 1, true)
    }

    private fun constructors(type: Symbol, from: Int, limit: Int): Int {
        var at = from
        while (at < limit) {
            if (text(at) == "|" || text(at) == "ghost") { at++; continue }
            at = attributes(at)
            if (!source.isName(at)) return at
            val constructor = declare(SymbolKind.CONSTRUCTOR, at, type)
            at++
            if (text(at) == "(") {
                formals(constructor, at, SymbolKind.FIELD, type.extent)
                at = source.skip(at)
            }
        }
        return at
    }

    private fun callable(owner: Symbol, keyword: Int, extent: IntRange) {
        val limit = extent.last + 1
        var at = attributes(keyword + 1)
        if (text(at) == "method") at++
        val kind = if (text(keyword) == "iterator") SymbolKind.TYPE else SymbolKind.CALLABLE
        val callable = if (source.isName(at)) declare(kind, at++, owner, extent)
            else Symbol(source, kind, keyword, owner, extent).also { owner.children += it }
        at = typeParameters(callable, at)
        if (text(at) == "[") at = source.skip(at)
        while (at < limit && text(at) == "(") {
            formals(callable, at, SymbolKind.LOCAL, callable.extent)
            at = source.skip(at)
        }
        if (text(at) == ":" && at < limit) {
            if (text(at + 1) == "(" && source.isName(at + 2) && text(at + 3) == ":") {
                formals(callable, at + 1, SymbolKind.LOCAL, callable.extent, result = true)
                callable.type = at + 4
            } else callable.type = at + 1
            at = source.skipType(at + 1)
        }
        if (text(at) in setOf("returns", "yields") && text(at + 1) == "(") {
            formals(callable, at + 1, SymbolKind.LOCAL, callable.extent, result = true)
            at = source.skip(at + 1)
        }
        locals(callable, at, limit)
    }

    private fun attributes(from: Int): Int {
        var at = from
        while (text(at) == "{:") at = source.skip(at)
        return at
    }

    private fun typeParameters(owner: Symbol, from: Int): Int {
        val end = source.skipArguments(from)
        var at = from
        while (at < end) {
            if (source.isName(at)) declare(SymbolKind.TYPE, at, owner, owner.extent)
            at = source.skip(at)
        }
        return end
    }

    private fun formals(owner: Symbol, open: Int, kind: SymbolKind, extent: IntRange, result: Boolean = false) {
        val close = source.skip(open) - 1
        var at = open + 1
        while (at < close) {
            if (source.isName(at) && text(at + 1) == ":") {
                declare(kind, at, owner, extent).apply {
                    type = at + 2
                    opened = result
                }
                at = source.skipType(at + 2)
                val value = at
                while (at < close && text(at) != ",") at = source.skip(at)
                if (text(value) == ":=") locals(owner, value + 1, at)
            } else at++
        }
    }

    /** End of the bracket, branch or clause that contains [index]. */
    private fun scopeEnd(index: Int, limit: Int, stops: Set<String> = emptySet()): Int {
        val bracket = source.outer[index]
        val close = if (bracket >= 0) source.pair[bracket].takeIf { it > index } ?: limit else limit
        val end = minOf(close, limit)
        var at = index
        var matching = false
        while (at < end) {
            val word = text(at)
            // Branches after a nested `match` belong to it.
            if (word == "match") matching = true
            if (word == "case" && !matching || word in stops && !(word == "{" && isDisplay(at))) return at
            at = source.skip(at)
        }
        return end
    }

    // A brace after an operator is a set. After a complete expression it starts a body.
    private fun isDisplay(brace: Int): Boolean {
        val before = source.tokens.getOrNull(brace - 1) ?: return false
        return when (before.kind) {
            TokenKind.SYMBOL -> before.text !in setOf(")", "]", "}", ">", "|") && text(brace - 2) != "witness"
            TokenKind.WORD -> before.text in setOf("in", "then", "else", "return", "case", "print")
            TokenKind.LITERAL -> false
        }
    }

    /** The brace that starts a body after [from], or [limit]. */
    private fun bodyStart(from: Int, limit: Int): Int =
        generateSequence(from, source::skip).first { it >= limit || text(it) == "{" && !isDisplay(it) }

    private fun local(owner: Symbol, at: Int, extent: IntRange, origin: Origin? = null, value: Int = -1) =
        declare(SymbolKind.LOCAL, at, owner, extent).also {
            it.origin = origin
            it.value = value
            if (text(at + 1) == ":") it.type = at + 2
        }

    private fun locals(owner: Symbol, from: Int, limit: Int) {
        var at = from
        while (at < limit) {
            val word = text(at)
            when {
                word == "{:" -> at = source.skip(at)
                text(at - 1) == "." -> at++
                word == "var" -> at = variables(owner, at + 1, limit)
                word == "label" -> {
                    if (source.isName(at + 1)) declare(SymbolKind.LABEL, at + 1, owner)
                    at += 2
                }
                word == "for" && source.isName(at + 1) -> {
                    val body = bodyStart(at + 1, limit)
                    local(owner, at + 1, at + 1 until if (body < limit) source.skip(body) else limit)
                    at += 2
                }
                word == "case" -> at = pattern(owner, at + 1, limit)
                word in QUANTIFIERS && source.isName(at + 1) -> at = quantifier(owner, at + 1, limit)
                word == "if" && source.isName(at + 1) && binds(at + 1) -> {
                    val body = bodyStart(at + 1, limit)
                    local(owner, at + 1, at + 1 until if (body < limit) source.skip(body) else limit)
                    at += 2
                }
                word == "(" && isLambda(at) -> {
                    val end = scopeEnd(at, limit, setOf(",", ";"))
                    var name = at + 1
                    while (name < source.skip(at) - 1) {
                        if (source.isName(name)) {
                            local(owner, name, at until end)
                            name = if (text(name + 1) == ":") source.skipType(name + 2) else name + 1
                        } else name++
                    }
                    at = source.skip(at)
                }
                source.isName(at) && text(at + 1) == "=>" -> {
                    local(owner, at, at until scopeEnd(at, limit, setOf(",", ";")))
                    at += 2
                }
                else -> at++
            }
        }
    }

    private fun binds(name: Int): Boolean {
        val after = if (text(name + 1) == ":") source.skipType(name + 2) else name + 1
        return text(after) == ":|"
    }

    private fun isLambda(open: Int): Boolean {
        var at = source.skip(open)
        while (text(at) in setOf("requires", "reads")) {
            at++
            while (at < source.tokens.size && text(at) !in setOf("requires", "reads", "=>", ";", ")", "}")) at = source.skip(at)
        }
        return text(at) == "=>"
    }

    private fun variables(owner: Symbol, from: Int, limit: Int): Int {
        val names = mutableListOf<Int>()
        var pattern = false
        var at = attributes(from)
        while (at < limit && text(at) !in setOf(":=", ":|", ":-", ";", "}")) {
            when {
                text(at) == ":" -> { at = source.skipType(at + 1); continue }
                source.isName(at) && text(at + 1) == "(" || text(at) == "(" -> pattern = true
                source.isName(at) -> names += at
            }
            at++
        }
        val assignment = text(at)
        val end = scopeEnd(from, limit)
        // The right side of an assignment still sees the outer variable of the same name.
        var visible = at
        if (assignment != ":|") while (visible < end && text(visible) != ";") visible = source.skip(visible)
        for (name in names) {
            val single = names.size == 1 && !pattern && assignment != ":|"
            val extent = visible until maxOf(end, visible + 1)
            val element = if (assignment == ":|") elementOf(name, at, end) else -1
            if (element >= 0) local(owner, name, extent, Origin.ELEMENT, element)
            else local(owner, name, extent, Origin.VALUE.takeIf { single }, at + 1)
        }
        return if (at < limit && assignment != "}") at + 1 else at
    }

    private fun pattern(owner: Symbol, from: Int, limit: Int): Int {
        val end = generateSequence(from) { source.skip(it) }
            .first { it >= limit || text(it) in setOf("=>", ";", "}", "case") }
        if (text(end) != "=>") return from
        if (source.isName(from) && binds(from)) {
            local(owner, from, from until scopeEnd(end, limit))
            return from + 1
        }
        // A guard of `if case` is an expression rather than a pattern.
        val plain = (from until end).all {
            source.tokens[it].kind != TokenKind.SYMBOL || text(it) in setOf("(", ")", ",", ":", "<", ">", ".", "-", "|")
        }
        if (!plain) return from
        val extent = from until scopeEnd(end, limit)
        var at = from
        while (at < end) {
            if (text(at) == ":") { at = source.skipType(at + 1); continue }
            if (source.isName(at) && text(at + 1) != "(" && text(at + 1) != "." && text(at - 1) != ".") {
                local(owner, at, extent, Origin.PATTERN)
            }
            at++
        }
        return end + 1
    }

    private fun quantifier(owner: Symbol, from: Int, limit: Int): Int {
        val names = mutableListOf<Pair<Int, Int>>()
        var at = from
        while (at < limit && source.isName(at)) {
            val name = at++
            var collection = -1
            if (text(at) == ":") at = source.skipType(at + 1)
            if (text(at) == "<-") {
                collection = ++at
                while (at < limit && text(at) !in setOf(",", "|", "::", ")", "}", ";", "{", "ensures")) at = source.skip(at)
            }
            names += name to collection
            if (text(at) != "," || !source.isName(at + 1)) break
            at++
        }
        val statement = text(from - 1) == "forall" && isStatement(at, limit)
        val end = if (statement) {
            generateSequence(at) { source.skip(it) }
                .first { it >= limit || text(it) in setOf(";", "}") || text(it) == "{" && !isDisplay(it) }
                .let { if (it < limit && text(it) == "{") source.skip(it) else minOf(it, limit) }
        } else scopeEnd(at, limit, CLAUSES + setOf(",", ";", "then", "else", "{", "by"))
        for ((name, collection) in names) {
            local(owner, name, from until maxOf(end, at), Origin.ELEMENT, if (collection >= 0) collection else elementOf(name, at, end))
        }
        return at
    }

    private fun isStatement(from: Int, limit: Int): Boolean {
        var at = from
        while (at < limit) {
            when (text(at)) {
                "::", ";", "}", ")", "," -> return false
                "ensures" -> return true
                "{" -> if (!isDisplay(at)) return true
            }
            at = source.skip(at)
        }
        return false
    }

    /** Finds `name in collection` in the range of a comprehension. */
    private fun elementOf(name: Int, from: Int, limit: Int): Int =
        (from until limit).firstOrNull {
            text(it) == text(name) && text(it + 1) == "in" && text(it - 1) != "."
        }?.plus(2) ?: -1
}
