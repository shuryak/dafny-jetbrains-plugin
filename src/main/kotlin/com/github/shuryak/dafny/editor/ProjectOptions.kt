package com.github.shuryak.dafny.editor

import com.github.shuryak.dafny.DafnyBackend

/** A key of dfyconfig.toml. [values] lists everything that Dafny accepts, if the list is short. */
internal class ProjectOption(
    val name: String, val kind: Kind, val description: String, val values: List<String> = emptyList(),
) {
    enum class Kind { FLAG, NUMBER, TEXT, CHOICE, LIST }
}

internal val PROJECT_KEYS = listOf(
    ProjectOption("includes", ProjectOption.Kind.LIST, "source files, as globs"),
    ProjectOption("excludes", ProjectOption.Kind.LIST, "files to leave out, as globs"),
    ProjectOption("base", ProjectOption.Kind.TEXT, "project file to inherit from"),
)

// Options of Dafny 4.11 that make sense for a whole project. An older version warns about a name it doesn't know.
internal val PROJECT_OPTIONS = buildList {
    fun flag(name: String, description: String) =
        add(ProjectOption(name, ProjectOption.Kind.FLAG, description, listOf("true", "false")))
    fun number(name: String, description: String) = add(ProjectOption(name, ProjectOption.Kind.NUMBER, description))
    fun text(name: String, description: String) = add(ProjectOption(name, ProjectOption.Kind.TEXT, description))
    fun list(name: String, description: String) = add(ProjectOption(name, ProjectOption.Kind.LIST, description))
    fun choice(name: String, description: String, vararg values: String) =
        add(ProjectOption(name, ProjectOption.Kind.CHOICE, description, values.toList()))

    choice("target", "language to compile to", *DafnyBackend.entries.map { it.id }.toTypedArray())
    text("output", "name and location of the compiled program")
    flag("no-verify", "skip verification")
    flag("standard-libraries", "use the libraries shipped with Dafny")
    list("library", "files to use without verifying or compiling them")
    number("cores", "cores for the verifier")

    number("verification-time-limit", "seconds for each assertion batch")
    number("resource-limit", "solver resources for each assertion batch")
    number("error-limit", "errors to report, 0 for all")
    flag("isolate-assertions", "verify each assertion on its own")
    flag("disable-nonlinear-arithmetic", "know less about *, / and %")
    flag("manual-lemma-induction", "no automatic induction for lemmas")
    choice("default-function-opacity", "what proofs know about functions",
        "Transparent", "AutoRevealDependencies", "Opaque")
    flag("verify-included-files", "also verify included files")
    flag("dont-verify-dependencies", "accept unverified dependencies")
    text("solver-path", "Z3 executable")
    list("boogie", "arguments for Boogie")

    flag("allow-warnings", "succeed in spite of warnings")
    flag("allow-axioms", "no warnings about assumptions")
    flag("allow-deprecation", "no warnings about deprecated features")
    flag("allow-external-contracts", "no warnings about contracts of external code")
    flag("warn-shadowing", "warn about variables that hide others")
    flag("warn-missing-constructor-parentheses", "warn about patterns without parentheses")
    flag("analyze-proofs", "suggest ways to refine proofs")
    flag("show-snippets", "show source lines in messages")

    flag("enforce-determinism", "only allow deterministic statements")
    flag("relax-definite-assignment", "allow reading unassigned variables")
    flag("track-print-effects", "require {:print} on methods that print")
    flag("reads-clauses-on-methods", "allow reads clauses on methods")
    choice("function-syntax", "syntax version for functions", "3", "4", "migration3to4", "experimentalDefaultGhost",
        "experimentalDefaultCompiled", "experimentalPredicateAlwaysGhost")
    choice("quantifier-syntax", "syntax version for quantifiers", "3", "4")

    choice("test-assumptions", "check assumptions at run time", "None", "Externs")
    flag("emit-uncompilable-code", "keep going when code can't be compiled")
    flag("optimize-erasable-datatype-wrapper", "drop wrappers of single-field datatypes")
    flag("spill-translation", "keep the translated sources")
}

/** What can be typed at a place in dfyconfig.toml. The typed part begins at [start]. */
internal sealed class ConfigPlace(val start: Int) {
    class Key(start: Int, val section: String) : ConfigPlace(start)
    class Value(start: Int, val section: String, val key: String, val quoted: Boolean) : ConfigPlace(start)
}

// Not every IDE has a TOML parser, and this needs only sections, keys and strings.
internal fun configPlace(text: CharSequence, offset: Int): ConfigPlace? {
    var section = ""
    var line = 0
    var header = false
    var complete = false
    var equals = -1
    var depth = 0
    var comment = false
    var quote = -1
    var at = 0
    while (at < offset) {
        val char = text[at]
        when {
            char == '\n' -> {
                comment = false
                quote = -1
                header = false
                if (depth == 0) {
                    line = at + 1
                    equals = -1
                    complete = false
                }
            }
            comment -> Unit
            quote >= 0 -> if (char == '\\' && text[quote] == '"') at++ else if (char == text[quote]) quote = -1
            char == '#' -> comment = true
            equals < 0 -> when (char) {
                '=' -> equals = at
                '[' -> header = true
                ']' -> if (header) {
                    section = text.substring(line, at).trim(' ', '\t', '[')
                    complete = true
                }
            }
            char == '"' || char == '\'' -> quote = at
            char == '[' -> depth++
            char == ']' -> depth--
        }
        at++
    }
    if (comment || depth > 0 || complete) return null
    val key = if (equals < 0) "" else text.substring(line, equals).trim().trim('"')
    if (quote >= 0) return ConfigPlace.Value(quote + 1, section, key, true)
    var start = if (equals < 0) line else equals + 1
    while (start < offset && text[start].isWhitespace()) start++
    val typed = text.substring(start, offset)
    if (!typed.removePrefix("[").all { it.isLetterOrDigit() || it == '-' || it == '_' }) return null
    return if (equals < 0) ConfigPlace.Key(start, section) else ConfigPlace.Value(start, section, key, false)
}

private val HEADER = Regex("""\s*\[\s*([^]]+?)\s*].*""")
private val ASSIGNMENT = Regex("""\s*"?([\w-]+)"?\s*=.*""")

/** Options for [place] that its section doesn't set yet, or the values of an option. */
internal fun projectOptions(text: CharSequence, place: ConfigPlace): List<ProjectOption> {
    val (section, all) = when (place) {
        is ConfigPlace.Key -> place.section to options(place.section)
        is ConfigPlace.Value -> return options(place.section).filter { it.name == place.key }
    }
    val used = mutableSetOf<String>()
    var current = ""
    var start = 0
    for (line in text.lineSequence()) {
        val end = start + line.length
        HEADER.matchEntire(line)?.let { current = it.groupValues[1] }
        val own = place.start in start..end
        if (current == section && !own) ASSIGNMENT.matchEntire(line)?.let { used += it.groupValues[1] }
        start = end + 1
    }
    return all.filter { it.name !in used }
}

private fun options(section: String) = when (section) {
    "" -> PROJECT_KEYS
    "options" -> PROJECT_OPTIONS
    else -> emptyList()
}
