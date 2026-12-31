package com.github.shuryak.dafny.execution

/** Turns the console output of a Dafny command into entries of the test tree. */
internal interface ResultReader {
    fun accept(line: String): List<ResultEvent>
    fun end(exitCode: Int): List<ResultEvent>
}

internal sealed interface ResultEvent {
    data class Total(val count: Int) : ResultEvent
    data class Started(val name: String) : ResultEvent
    data class Finished(
        val name: String, val log: String, val failure: String?, val millis: Long?,
        val resources: Long = 0, val message: String? = failure?.let(::failureSummary),
    ) : ResultEvent
    data class Text(val text: String) : ResultEvent
}

internal const val SOURCE_CHECK = "Syntax and types"
internal const val ERROR = ": Error: "

internal fun failureSummary(diagnostics: String): String {
    diagnostics.lineSequence().firstOrNull { ERROR in it }?.let { return it.substringAfter(ERROR) }
    // A failed test starts with the place and the message of `expect`, or with the returned value.
    val first = diagnostics.lineSequence().first()
    val message = sourceLink(first)?.let { first.drop(it.range.last + 1).removePrefix(": ") } ?: first
    return message.ifBlank { "Could not be verified" }
}
