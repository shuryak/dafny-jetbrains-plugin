package com.github.shuryak.dafny.execution

import java.util.Locale

/** An assertion that Dafny proved on its own, apart from the rest of its declaration. */
private class Assertion(val kind: String) {
    var outcome = ""
    var millis = 0L
    var resources = 0L
    /** Places as `File.dfy(line,column): description`. Columns start at one here, unlike in diagnostics. */
    val places = mutableListOf<String>()
    val link get() = places.firstOrNull()?.let(::sourceLink)
    val failed get() = outcome != "Valid"
}

// Reads `dafny verify --isolate-assertions --progress:Batch --log-format:text`. The progress appears at once,
// but only the log after the verdict describes the assertions, so the tree fills at the end, expensive ones first.
internal class AssertionOutput : ResultReader {
    // Before the first declaration Dafny can only report that it can't read the sources.
    private val sources = ProofOutput()
    private var proving = false
    private var logging = false
    private var kind = ""
    private val assertions = mutableListOf<Assertion>()
    /** An error and the lines after it that belong to the same problem. */
    private val problems = mutableListOf<String>()

    override fun accept(line: String): List<ResultEvent> {
        val text = line.trimEnd('\r', '\n')
        if (text.startsWith(PROGRESS)) proving = true
        if (!proving) return sources.accept(line)
        RESULTS.matchEntire(text)?.let {
            logging = true
            kind = it.groupValues[1]
        }
        if (logging) read(text.trim())
        else if (ERROR in text) problems += text
        else if (text.startsWith(PROGRESS) || text.startsWith(SUMMARY) || problems.isEmpty()) return listOf(ResultEvent.Text(line))
        else problems[problems.lastIndex] += "\n$text"
        return emptyList()
    }

    private fun read(text: String) {
        if (text.startsWith("Assertion batch ")) assertions += Assertion(kind)
        val assertion = assertions.lastOrNull() ?: return
        val value = text.substringAfter(": ")
        when {
            text.startsWith("Outcome: ") -> assertion.outcome = value
            text.startsWith("Duration: ") -> assertion.millis = millis(value)
            text.startsWith("Resource count: ") -> assertion.resources = value.toLongOrNull() ?: 0
            sourceLink(text) != null -> assertion.places += text
        }
    }

    override fun end(exitCode: Int): List<ResultEvent> {
        if (!proving) return sources.end(exitCode)
        // Somebody stopped the process before the log.
        if (!logging) return problems.map { ResultEvent.Text("$it\n") }
        val total = assertions.sumOf { it.resources }.coerceAtLeast(1)
        // Dafny reports a postcondition where the method returns, not where it is declared.
        val own = assertions.associateWith { assertion -> problems.filter { assertion.isAt(it) } }
        val others = problems - own.values.flatten().toSet()
        return buildList {
            add(ResultEvent.Total(assertions.size))
            for (assertion in assertions.sortedByDescending { it.resources }) {
                val link = assertion.link
                val description = assertion.places.firstOrNull()?.let { it.drop(link!!.range.last + 1).removePrefix(": ") }
                // Two checks of one place must differ, such as both bounds of an index.
                val name = if (link == null) assertion.kind else "${link.line}:${link.column} $description"
                val cost = "${assertion.kind}, resources ${assertion.resources.grouped()} " +
                    "(${assertion.resources * 100 / total}%), ${assertion.millis} ms\n"
                val failure = if (!assertion.failed) null
                    else own.getValue(assertion).ifEmpty { others }.joinToString("\n")
                add(ResultEvent.Started(name))
                add(ResultEvent.Finished(name, cost, failure, assertion.millis, assertion.resources,
                    if (assertion.failed) verdict(assertion.outcome) else null))
            }
        }
    }

    private fun Assertion.isAt(problem: String): Boolean {
        val error = sourceLink(problem) ?: return false
        return link?.let { it.line == error.line && it.column == error.column + 1 } == true
    }

    private fun verdict(outcome: String) = when (outcome) {
        "TimeOut" -> "Timed out"
        "OutOfResource" -> "Ran out of solver resources"
        "OutOfMemory" -> "Ran out of memory"
        else -> "Could not be verified"
    }

    private companion object {
        const val PROGRESS = "Verified "
        const val SUMMARY = "Dafny program verifier finished"
        val RESULTS = Regex("""Results for .+ \((.+)\)""")
    }
}

/** Reads a duration of .NET, such as `0:00:03.1462946`. */
internal fun millis(duration: String): Long {
    val (hours, minutes, seconds) = duration.split(':').takeIf { it.size == 3 } ?: return 0
    val fraction = seconds.substringAfter('.', "").padEnd(3, '0').take(3)
    return ((hours.toLong() * 60 + minutes.toLong()) * 60 + seconds.substringBefore('.').toLong()) * 1000 + fraction.toLong()
}

internal fun Long.grouped() = String.format(Locale.ROOT, "%,d", this)
