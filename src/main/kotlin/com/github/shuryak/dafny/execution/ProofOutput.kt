package com.github.shuryak.dafny.execution

internal sealed interface ProofEvent {
    data class Total(val count: Int) : ProofEvent
    data class Started(val name: String) : ProofEvent
    data class Finished(
        val name: String, val log: String, val failure: String?, val millis: Long?,
        val resources: Long = 0, val message: String? = failure?.let(::failureSummary),
    ) : ProofEvent
    data class Text(val text: String) : ProofEvent
}

internal const val SOURCE_CHECK = "Syntax and types"
internal const val ERROR = ": Error: "

// Reads the output of `dafny verify --progress:Batch`. Batches finish in any order, but Dafny awaits
// declarations one by one, so diagnostics always follow the line that names their declaration.
internal class ProofOutput : ResultReader {
    private class Batches(val log: StringBuilder = StringBuilder(), var failed: Boolean = false, var millis: Long = 0,
        var resources: Long = 0)

    private val batches = mutableMapOf<String, Batches>()
    private val diagnostics = StringBuilder()
    private val findings = linkedSetOf<String>()
    private var current: String? = null
    private var announced = false

    override fun accept(line: String): List<ProofEvent> {
        val text = line.trimEnd('\r', '\n')
        SYMBOL.matchEntire(text)?.let { match ->
            val (total, name) = match.destructured
            return buildList {
                addAll(finish())
                if (!announced) add(ProofEvent.Total(total.toInt()))
                announced = true
                add(start(name))
            }
        }
        BATCH.matchEntire(text)?.let { match ->
            val (name, outcome, hours, minutes, seconds, fraction, resources) = match.destructured
            batches.getOrPut(name, ::Batches).apply {
                this.resources += resources.toLong()
                log.append(text).append('\n')
                if (outcome != "verified successfully") failed = true
                millis += ((hours.toLong() * 60 + minutes.toLong()) * 60 + seconds.toLong()) * 1000 +
                    fraction.padEnd(3, '0').take(3).toLong()
            }
            return emptyList()
        }
        if (text.startsWith(SUMMARY)) return finish() + ProofEvent.Text(line) + findings()
        // A file that does not parse or resolve has no proofs. Report it like a failed one.
        val opened = if (current == null && !announced && ERROR in text) listOf(start(SOURCE_CHECK)) else emptyList()
        if (current == null) return listOf(ProofEvent.Text(line))
        if (FINDING.containsMatchIn(text)) findings += text
        diagnostics.append(text).append('\n')
        return opened
    }

    // The process ended. A proof without a verdict was stopped, unless the sources were rejected.
    override fun end(exitCode: Int): List<ProofEvent> = if (current == SOURCE_CHECK) finish() else emptyList()

    // Findings do not fail a proof, so without a list at the end nobody would notice them.
    private fun findings(): List<ProofEvent> = if (findings.isEmpty()) emptyList()
        else listOf(ProofEvent.Text(findings.joinToString("\n", "\nParts of proofs to review: ${findings.size}\n", "\n")))

    private fun start(name: String): ProofEvent {
        current = name
        return ProofEvent.Started(name)
    }

    /** Ends the last proof when no summary follows it. */
    fun finish(): List<ProofEvent> {
        val name = current ?: return emptyList()
        val result = batches.remove(name) ?: Batches()
        val text = diagnostics.toString().trim('\n')
        val failed = result.failed || ERROR in text
        // Warnings do not fail a proof, but they belong next to it.
        val log = if (failed || text.isEmpty()) result.log.toString() else "${result.log}$text\n"
        current = null
        diagnostics.clear()
        return listOf(ProofEvent.Finished(name, log, text.takeIf { failed }, result.millis, result.resources))
    }

    private companion object {
        const val SUMMARY = "Dafny program verifier finished"
        val FINDING = Regex("""\): Warning: (unnecessary |(ensures clause )?proved using contradictory assumptions)""")
        val SYMBOL = Regex("""Verified \d+/(\d+) symbols\. Waiting for (.+) to verify\.""")
        val BATCH = Regex(
            """Verified \d+/\d+ of (\S+): .+ - (.+) \(time: (\d+):(\d+):(\d+)(?:\.(\d+))?, resource count: (\d+)\)"""
        )
    }
}

internal fun failureSummary(diagnostics: String): String {
    diagnostics.lineSequence().firstOrNull { ERROR in it }?.let { return it.substringAfter(ERROR) }
    // A failed test starts with the place and the message of `expect`, or with the returned value.
    val first = diagnostics.lineSequence().first()
    val message = sourceLink(first)?.let { first.drop(it.range.last + 1).removePrefix(": ") } ?: first
    return message.ifBlank { "Could not be verified" }
}
