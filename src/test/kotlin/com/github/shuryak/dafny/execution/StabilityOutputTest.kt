package com.github.shuryak.dafny.execution

import com.github.shuryak.dafny.DafnyCommand
import com.github.shuryak.dafny.DafnyOptions
import com.github.shuryak.dafny.command
import com.github.shuryak.dafny.useVerifierLocale
import com.intellij.execution.configurations.GeneralCommandLine
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeUnit
import kotlin.io.path.readText
import kotlin.io.path.writeText

class StabilityOutputTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun events(output: String, exitCode: Int = 0): List<ProofEvent> {
        val reader = StabilityOutput()
        return output.lineSequence().flatMap { reader.accept("$it\n") }.toList() + reader.end(exitCode)
    }
    private fun List<ProofEvent>.results() = filterIsInstance<ProofEvent.Finished>()
    private fun batch(name: String, passed: Boolean, resources: Int, number: String = "1/1") =
        "Verified $number of $name: entire body - ${if (passed) "verified successfully" else "could not be verified"} " +
            "(time: 0:00:00.010, resource count: $resources)"

    private val measured = """
        Starting verification of mutation 1/2 with seed 0
        Verified 0/4 symbols. Waiting for Sq to verify.
        Verified 1/4 symbols. Waiting for Cheap to verify.
        ${batch("Flaky", true, 1000)}
        ${batch("Cheap", true, 10)}
        Verified 2/4 symbols. Waiting for Flaky to verify.
        Verified 3/4 symbols. Waiting for Bad to verify.
        ${batch("Bad", false, 200, "1/2")}
        ${batch("Bad", true, 50, "2/2")}
        a.dfy(9,2): Error: assertion might not hold
        Starting verification of mutation 2/2 with seed 77
        Verified 0/4 symbols. Waiting for Sq to verify.
        Verified 1/4 symbols. Waiting for Cheap to verify.
        ${batch("Cheap", true, 11)}
        Verified 2/4 symbols. Waiting for Flaky to verify.
        ${batch("Flaky", false, 1234567)}
        a.dfy(5,1): Error: a postcondition could not be proved
        Verified 3/4 symbols. Waiting for Bad to verify.
        ${batch("Bad", false, 200, "1/2")}
        ${batch("Bad", true, 50, "2/2")}
        a.dfy(9,2): Error: assertion might not hold
    """.trimIndent()
    private val end = "\nThe total consumed resources are 1\nThe most demanding 10 verification tasks consumed these resources:\na.dfy(5,1): 1"

    @Test fun aProofThatPassesOnlySometimesIsUnstable() {
        val events = events(measured + end)
        val (flaky, bad, cheap) = events.results()
        assertEquals(listOf("Flaky", "Bad", "Cheap", "Sq"), events.results().map { it.name })
        assertEquals("Unstable: verified in 1 of 2 runs", flaky.message)
        assertEquals("a.dfy(5,1): Error: a postcondition could not be proved", flaky.failure)
        assertEquals("Run 1: verified, resources 1,000, 10 ms, seed 0\nRun 2: failed, resources 1,234,567, 10 ms, seed 77\n", flaky.log)
        assertEquals("Failed in all 2 runs", bad.message)
        // The batches of one run add up.
        assertTrue(bad.log, "resources 250, 20 ms" in bad.log)
        assertNull(cheap.failure)
        assertNull(cheap.message)
        assertEquals(1, events.count { it is ProofEvent.Total })
        val text = events.filterIsInstance<ProofEvent.Text>().joinToString("") { it.text }
        assertTrue(text, "Run 1 of 2\nRun 2 of 2\n" in text && "Unstable proofs: 1\n  Flaky: verified in 1 of 2 runs" in text)
        assertTrue(text, "1,234,567  Flaky  (1234.6 times the best run)" in text && "  11  Cheap\n" in text)
        // A proof without solver work still belongs to the tree, but not to the expensive ones.
        assertNull(events.results().last().failure)
        assertFalse(text, "Sq" in text)
        assertFalse(text, "most demanding" in text || "a.dfy(5,1): 1" in text)
    }

    @Test fun stoppedMeasurementHasNoVerdictsAndBrokenSourcesFail() {
        assertTrue(events(measured, 143).results().isEmpty())
        val broken = events("a.dfy(1,13): Error: unresolved identifier: y\n1 resolution/type errors detected in a.dfy\n" +
            "Starting verification of mutation 1/1 with seed 0$end", 2)
        assertEquals("unresolved identifier: y", broken.results().single().message)
        assertEquals(SOURCE_CHECK, broken.results().single().name)
    }

    @Test fun realDafnyMeasuresOneFileOfAProject() {
        val cli = System.getenv("DAFNY_TEST_CLI")
        assumeTrue("Set DAFNY_TEST_CLI to measure real proofs", !cli.isNullOrBlank())
        val root = temporary.root.toPath()
        val project = root.resolve("dfyconfig.toml").apply { writeText("includes = [\"**/*.dfy\"]") }
        temporary.newFolder("src")
        val source = root.resolve("src/Shop.dfy")
        source.writeText("import opened Library\nmethod Pay(x: int) requires x > 0 { assert Twice(x) > x; }\n" +
            "method Wrong(x: int) { assert Twice(x) > 0; }\n")
        root.resolve("src/OldShop.dfy").writeText("module Old { lemma Other() { assert 1 + 1 == 2; } }")
        root.resolve("Library.dfy").writeText("module Library { function Twice(x: int): int { 2 * x } lemma Unused() { assert Twice(1) == 2; } }")
        assertNull(positionFilter(source, source))
        val line = GeneralCommandLine(DafnyOptions(cliPath = cli).command(DafnyCommand.MEASURE, project.toString()))
            .withParameters("--mutations:3", PROOF_PROGRESS, checkNotNull(positionFilter(source, project))).useVerifierLocale()
        val output = root.resolve("output.log")
        val process = line.toProcessBuilder().redirectErrorStream(true).redirectOutput(output.toFile()).start()
        try {
            assertTrue(process.waitFor(60, TimeUnit.SECONDS))
            val events = events(output.readText(), process.exitValue())
            val results = events.results().associateBy { it.name }
            assertEquals(output.readText(), setOf("Pay", "Wrong"), results.keys)
            assertNull(results.getValue("Pay").failure)
            assertEquals(3, results.getValue("Pay").log.lines().count { ": verified, resources " in it })
            assertEquals("Failed in all 3 runs", results.getValue("Wrong").message)
            assertTrue("Shop.dfy(3,23): Error: assertion might not hold" in results.getValue("Wrong").failure!!)
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }
}
