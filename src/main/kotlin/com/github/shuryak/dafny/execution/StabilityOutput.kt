package com.github.shuryak.dafny.execution

import java.util.Locale

/** Each run gives the solver the same proofs with other names, another order and another random seed. */
internal const val STABILITY_RUNS = 10

// Reads `dafny measure-complexity --progress:Batch`: the output of `dafny verify` once per run.
// A proof has no verdict until the last run, so the tree fills at the end, expensive proofs first.
internal class StabilityOutput : ResultReader {
    private class Run(val seed: String, val result: ResultEvent.Finished)

    private var reader = ProofOutput()
    private var seed: String? = null
    private var done = false
    private val runs = linkedMapOf<String, MutableList<Run>>()

    override fun accept(line: String): List<ResultEvent> {
        // Dafny ends with its own list, which has positions instead of names.
        if (done) return emptyList()
        val text = line.trimEnd('\r', '\n')
        START.matchEntire(text)?.let { match ->
            val before = close()
            seed = match.groupValues[3]
            return before + ResultEvent.Text("Run ${match.groupValues[1]} of ${match.groupValues[2]}\n")
        }
        if (text.startsWith(TOTAL)) {
            done = true
            return close() + report()
        }
        return collect(reader.accept(line))
    }

    override fun end(exitCode: Int): List<ResultEvent> = if (done || seed != null) emptyList() else reader.end(exitCode)

    private fun close(): List<ResultEvent> = collect(reader.finish()).also { reader = ProofOutput() }

    private fun collect(events: List<ResultEvent>): List<ResultEvent> {
        // Before the first run Dafny only reports that it can't read the sources.
        val current = seed ?: return events
        for (event in events) {
            if (event is ResultEvent.Finished) runs.getOrPut(event.name, ::mutableListOf) += Run(current, event)
        }
        return emptyList()
    }

    private fun report(): List<ResultEvent> {
        val costly = runs.entries.sortedByDescending { (_, runs) -> runs.maxOf { it.result.resources } }
        if (costly.isEmpty()) return emptyList()
        return buildList {
            add(ResultEvent.Total(costly.size))
            for ((name, runs) in costly) {
                add(ResultEvent.Started(name))
                add(result(name, runs))
            }
            add(ResultEvent.Text(summary(costly.map { it.key to it.value })))
        }
    }

    private fun result(name: String, runs: List<Run>): ResultEvent.Finished {
        val log = runs.withIndex().joinToString("") { (index, run) ->
            val verdict = if (run.result.failure == null) "verified" else "failed"
            "Run ${index + 1}: $verdict, resources ${run.result.resources.grouped()}, " +
                "${run.result.millis} ms, seed ${run.seed}\n"
        }
        val failures = runs.mapNotNull { it.result.failure }
        val details = failures.firstOrNull(String::isNotEmpty) ?: failures.firstOrNull()
        val message = if (failures.isEmpty()) null
            else if (failures.size == runs.size) "Failed in all ${runs.size} runs"
            else "Unstable: verified in ${runs.size - failures.size} of ${runs.size} runs"
        return ResultEvent.Finished(name, log, details, runs.sumOf { it.result.millis ?: 0 }, message = message)
    }

    private fun summary(proofs: List<Pair<String, List<Run>>>) = buildString {
        val unstable = proofs.map { (name, runs) -> Triple(name, runs.count { it.result.failure == null }, runs.size) }
            .filter { (_, verified, all) -> verified in 1 until all }
        if (unstable.isNotEmpty()) {
            append("\nUnstable proofs: ${unstable.size}\n")
            for ((name, verified, all) in unstable) append("  $name: verified in $verified of $all runs\n")
        }
        // Dafny proves the simplest declarations without the solver.
        val solved = proofs.filter { (_, runs) -> runs.any { it.result.resources > 0 } }
        if (solved.isNotEmpty()) append("\nMost expensive proofs, by solver resources in the worst run\n")
        for ((name, runs) in solved.take(LISTED)) {
            val costs = runs.map { it.result.resources }
            val ratio = costs.max().toDouble() / maxOf(costs.min(), 1)
            append("  ${costs.max().grouped()}  $name")
            if (ratio >= NOTABLE_RATIO) append(String.format(Locale.ROOT, "  (%.1f times the best run)", ratio))
            append('\n')
        }
    }

    private fun Long.grouped() = String.format(Locale.ROOT, "%,d", this)

    private companion object {
        const val TOTAL = "The total consumed resources are"
        const val LISTED = 10
        const val NOTABLE_RATIO = 2.0
        val START = Regex("""Starting verification of mutation (\d+)/(\d+) with seed (\d+)""")
    }
}
