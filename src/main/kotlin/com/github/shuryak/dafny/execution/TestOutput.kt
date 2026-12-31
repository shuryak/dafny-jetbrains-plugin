package com.github.shuryak.dafny.execution

/** Turns the console output of a Dafny command into entries of the test tree. */
internal interface ResultReader {
    fun accept(line: String): List<ProofEvent>
    fun end(exitCode: Int): List<ProofEvent>
}

// Dafny prints `Name: `, then whatever the test prints, then PASSED or FAILED. A test can print the
// same words, so a verdict only counts once the next line shows that the test is over.
internal class TestOutput : ResultReader {
    private var name: String? = null
    private var verdict: String? = null
    private val log = StringBuilder()
    private val failure = StringBuilder()
    private var running = false

    override fun accept(line: String): List<ProofEvent> {
        val text = line.trimEnd('\r', '\n')
        val current = name ?: return open(line, text)
        if (current == SOURCE_CHECK) {
            if (!text.startsWith(SUMMARY)) {
                failure.append(text).append('\n')
                return emptyList()
            }
            return finish() + open(line, text)
        }
        if (verdict != null) {
            if (START.matches(text) || text.startsWith(HALTED)) {
                if (verdict == PASSED || failure.isNotEmpty()) return finish() + open(line, text)
            } else if (verdict == FAILED && (failure.isNotEmpty() || text.startsWith("\t"))) {
                failure.append(text.removePrefix("\t")).append('\n')
                return emptyList()
            }
        }
        read(text)
        return emptyList()
    }

    override fun end(exitCode: Int): List<ProofEvent> {
        val current = name ?: return emptyList()
        if (current != SOURCE_CHECK && verdict == null) {
            // Without this exit code somebody stopped the process, and the tree says so itself.
            if (exitCode != PROGRAM_FAILED) return emptyList()
            verdict = FAILED
            failure.append("The program crashed. See the output for details.\n")
        }
        return finish()
    }

    private fun open(line: String, text: String): List<ProofEvent> {
        if (text.startsWith(SUMMARY)) running = true
        if (!running && ERROR in text) {
            name = SOURCE_CHECK
            verdict = FAILED
            failure.append(text).append('\n')
            return listOf(ProofEvent.Started(SOURCE_CHECK))
        }
        val (started, rest) = START.matchEntire(text)?.takeIf { running }?.destructured
            ?: return listOf(ProofEvent.Text(line))
        name = started
        read(rest)
        return listOf(ProofEvent.Started(started))
    }

    private fun read(text: String) {
        log.append(text).append('\n')
        verdict = listOf(PASSED, FAILED).firstOrNull(text::endsWith)
    }

    private fun finish(): List<ProofEvent> {
        val finished = checkNotNull(name)
        val printed = log.removeSuffix("\n").removeSuffix(verdict.orEmpty()).toString()
        val details = failure.toString().trim('\n').takeIf { verdict == FAILED }
        name = null
        verdict = null
        log.clear()
        failure.clear()
        return listOf(ProofEvent.Finished(finished, if (printed.isBlank()) "" else "${printed.trimEnd('\n')}\n", details, null))
    }

    private companion object {
        const val PASSED = "PASSED"
        const val FAILED = "FAILED"
        const val SUMMARY = "Dafny program verifier "
        const val HALTED = "[Program halted]"
        const val PROGRAM_FAILED = 3
        val START = Regex("""((?:[\w'?]+\.)*[\w'?]+): (.*)""")
    }
}
