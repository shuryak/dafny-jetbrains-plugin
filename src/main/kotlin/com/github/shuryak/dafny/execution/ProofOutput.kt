package com.github.shuryak.dafny.execution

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

    override fun accept(line: String): List<ResultEvent> {
        val text = line.trimEnd('\r', '\n')
        SYMBOL.matchEntire(text)?.let { match ->
            val (total, name) = match.destructured
            return buildList {
                addAll(finish())
                if (!announced) add(ResultEvent.Total(total.toInt()))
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
        if (text.startsWith(SUMMARY)) return finish() + ResultEvent.Text(line) + findings()
        // A file that does not parse or resolve has no proofs. Report it like a failed one.
        val opened = if (current == null && !announced && ERROR in text) listOf(start(SOURCE_CHECK)) else emptyList()
        if (current == null) return listOf(ResultEvent.Text(line))
        if (FINDING.containsMatchIn(text)) findings += text
        diagnostics.append(text).append('\n')
        return opened
    }

    // The process ended. A proof without a verdict was stopped, unless the sources were rejected.
    override fun end(exitCode: Int): List<ResultEvent> = if (current == SOURCE_CHECK) finish() else emptyList()

    // Findings do not fail a proof, so without a list at the end nobody would notice them.
    private fun findings(): List<ResultEvent> {
        if (findings.isEmpty()) return emptyList()
        val title = "\nParts of proofs to review: ${findings.size}\n"
        return listOf(ResultEvent.Text(findings.joinToString("\n", title, "\n")))
    }

    private fun start(name: String): ResultEvent {
        current = name
        return ResultEvent.Started(name)
    }

    /** Ends the last proof when no summary follows it. */
    fun finish(): List<ResultEvent> {
        val name = current ?: return emptyList()
        val result = batches.remove(name) ?: Batches()
        val text = diagnostics.toString().trim('\n')
        val failed = result.failed || ERROR in text
        // Warnings do not fail a proof, but they belong next to it.
        val log = if (failed || text.isEmpty()) result.log.toString() else "${result.log}$text\n"
        current = null
        diagnostics.clear()
        return listOf(ResultEvent.Finished(name, log, text.takeIf { failed }, result.millis, result.resources))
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
