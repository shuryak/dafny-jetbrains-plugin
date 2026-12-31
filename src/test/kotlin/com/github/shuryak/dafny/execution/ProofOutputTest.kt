package com.github.shuryak.dafny.execution

import com.github.shuryak.dafny.DafnyCommand
import com.github.shuryak.dafny.DafnyOptions
import com.github.shuryak.dafny.command
import com.github.shuryak.dafny.sdk.DafnyInstallation
import com.github.shuryak.dafny.useVerifierLocale
import com.intellij.execution.configurations.GeneralCommandLine
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.io.path.readText
import kotlin.io.path.writeText

class ProofOutputTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun events(output: String): List<ProofEvent> {
        val parser = ProofOutput()
        return output.lineSequence().flatMap { parser.accept("$it\n") }.toList() + parser.end(0)
    }
    private fun List<ProofEvent>.results() = filterIsInstance<ProofEvent.Finished>()

    @Test fun parallelBatchesAndDiagnosticsStayWithTheirDeclarations() {
        val events = events("""
            Verified 0/3 symbols. Waiting for Main.A to verify.
            Verified 1/1 of Main.B: entire body - could not be verified (time: 0:00:01.5, resource count: 10)
            Verified 1/2 of Main.A: contract consistency - verified successfully (time: 0:01:00.0333489, resource count: 20)
            Verified 2/2 of Main.A: entire body - verified successfully (time: 0:00:00.002, resource count: 30)
            Verified 1/3 symbols. Waiting for Main.B to verify.
            a.dfy(5,15): Error: assertion might not hold
              |
            5 |   assert false;

            Verified 2/3 symbols. Waiting for Main.C to verify.
            a.dfy(9,1): Warning: unusual trigger

            Dafny program verifier finished with 2 verified, 1 error
        """.trimIndent())
        assertEquals(ProofEvent.Total(3), events.first())
        assertEquals(1, events.count { it is ProofEvent.Total })
        val (a, b, c) = events.results()
        assertEquals(listOf("Main.A", "Main.B", "Main.C"), listOf(a.name, b.name, c.name))
        assertNull(a.failure)
        assertEquals(60_035L, a.millis)
        assertEquals(2, a.log.lines().count { "Main.A" in it })
        assertTrue(b.failure!!.startsWith("a.dfy(5,15): Error:"))
        assertEquals("assertion might not hold", failureSummary(b.failure))
        assertEquals(1_500L, b.millis)
        assertNull(c.failure)
        assertTrue("Warning" in c.log)
        val summary = events.filterIsInstance<ProofEvent.Text>().last().text
        assertTrue(summary.startsWith("Dafny program verifier finished"))
    }

    @Test fun findingsAreListedOnceAfterTheVerdict() {
        val unused = "a.dfy(4,9): Warning: unnecessary requires clause"
        val vacuous = "a.dfy(9,2): Warning: proved using contradictory assumptions: index in range"
        val events = events("""
            Verified 0/2 symbols. Waiting for A to verify.
            Verified 1/1 of A: entire body - verified successfully (time: 0:00:00.1, resource count: 1)
            $unused
            $unused
            Verified 1/2 symbols. Waiting for B to verify.
            $vacuous
            a.dfy(9,7): Warning: unusual trigger

            Dafny program verifier finished with 2 verified, 0 errors
        """.trimIndent())
        assertTrue(events.results().all { it.failure == null })
        val texts = events.filterIsInstance<ProofEvent.Text>().map { it.text }
        assertEquals("\nParts of proofs to review: 2\n$unused\n$vacuous\n",
            texts[texts.indexOfFirst { it.startsWith("Dafny program verifier") } + 1])
    }

    @Test fun timeoutWithoutDiagnosticsIsAFailureAndAStoppedProofHasNoVerdict() {
        val start = "Verified 0/2 symbols. Waiting for Slow to verify.\n"
        assertTrue(events(start).results().isEmpty())
        val timeout = events(
            start + "Verified 1/1 of Slow: entire body - timed out (time: 0:00:30, resource count: 5)\n" +
                "Verified 1/2 symbols. Waiting for Next to verify."
        ).results().single()
        assertEquals("", timeout.failure)
        assertEquals("Could not be verified", failureSummary(timeout.failure!!))
        assertEquals(30_000L, timeout.millis)
    }

    @Test fun rejectedSourcesBecomeOneFailureInsteadOfAnEmptyTree() {
        val output = "a.dfy(1,10): Error: closeparen expected\n  |\n\n1 parse errors detected in a.dfy"
        val failure = events(output).results().single()
        assertEquals(SOURCE_CHECK, failure.name)
        assertEquals("closeparen expected", failureSummary(failure.failure!!))
        assertTrue(events("\nDafny program verifier finished with 0 verified, 0 errors").results().isEmpty())
    }

    @Test fun declarationsCoverEveryKindWithAProof() {
        val source = """
            module Outer.Inner {
              const bad: nat := -1
              datatype D = D(x: int) { function F(): int { 1 / x } }
              newtype small = x: int | 0 <= x < 10
              least predicate P[nat](x: int) { true }
              iterator It() yields (x: int) { }
              class C { constructor () { } constructor Named() { } static ghost method G<T>(x: T) { } }
              function Twice(x: int): int { x } by method { return x; }
            }
            twostate lemma {:induction false} L() { /* method No() */ }
        """.trimIndent()
        val found = declarations(source)
        val scope = "Outer.Inner"
        val names = listOf("$scope.bad", "$scope.D", "$scope.D.F", "$scope.small", "$scope.P", "$scope.It", "$scope.C",
            "$scope.C._ctor", "$scope.C.Named", "$scope.C.G", "$scope.Twice", "L")
        assertEquals(names, found.map { it.name }.filter { it in names })
        assertFalse(found.any { "No" in it.name })
        for (declaration in found.filter { it.name in names && !it.name.endsWith("_ctor") }) {
            assertTrue(source.startsWith(declaration.name.substringAfterLast('.'), declaration.offset))
        }
        assertTrue(entryMethods(source).isEmpty())
    }

    @Test fun diagnosticsLinkToTheirSource() {
        val line = "/src/my dir (1)/a.dfy(12,4): Related location: this"
        val link = sourceLink(line)!!
        assertEquals(listOf("/src/my dir (1)/a.dfy", 12, 4), listOf(link.path, link.line, link.column))
        assertEquals("/src/my dir (1)/a.dfy(12,4)", line.substring(link.range))
        assertNull(sourceLink("5 |   call.dfy(1,2);"))
        assertNull(sourceLink("a.dfy(99999999999,1): Error: x"))
    }

    @Test fun onlyRecentToolchainsReceiveTheProgressOption() {
        fun reports(version: String?): Boolean {
            val home = temporary.newFolder().toPath()
            val executable = Files.createFile(home.resolve(DafnyInstallation.executable))
            executable.toFile().setExecutable(true)
            version?.let { home.resolve("Dafny.deps.json").writeText("""{"targets": {"Dafny/$it": {}}}""") }
            return DafnyInstallation.reportsProofs(DafnyOptions(cliPath = executable.toString()))
        }
        assertTrue(reports("4.10.0"))
        assertTrue(reports("4.11.0"))
        assertFalse(reports("4.9.1"))
        assertFalse(reports(null))
        val tools = temporary.newFolder("tools").toPath()
        val launcher = Files.createFile(tools.resolve(DafnyInstallation.executable))
        launcher.toFile().setExecutable(true)
        Files.createDirectories(tools.resolve(".store/dafny/4.11.0/dafny"))
        assertEquals("4.11.0", DafnyInstallation.inspect(tools)?.version)
        assertTrue(DafnyInstallation.reportsProofs(DafnyOptions(cliPath = launcher.toString())))
        assertFalse(DafnyInstallation.reportsProofs(DafnyOptions(cliPath = "dafny")))
    }

    @Test fun actualVerifierReportsEveryProof() {
        val cli = System.getenv("DAFNY_TEST_CLI")
        assumeTrue("Set DAFNY_TEST_CLI to verify a program", !cli.isNullOrBlank())
        val source = temporary.newFile("Shop.dfy").toPath()
        val text = """
            module Shop {
              method Bad(x: int) { assert x > 1; }
              class Till { method Open() { assert true; } }
              const limit: nat := -1
            }
            function Half(x: int): int requires x > 0 { x / 2 }
            method Worse() { assert false; }
        """.trimIndent()
        fun verify(program: String, analyze: Boolean = false): List<ProofEvent> {
            val options = DafnyOptions(cliPath = cli, analyzeProofs = analyze)
            source.writeText(program)
            val output = temporary.root.toPath().resolve("verify.log")
            val command = options.command(DafnyCommand.VERIFY, source.toString())
            val process = GeneralCommandLine(command)
                .withParameters(PROOF_PROGRESS).withParameters(options.analysisFlags).withWorkingDirectory(source.parent).useVerifierLocale()
                .toProcessBuilder().redirectErrorStream(true).redirectOutput(output.toFile()).start()
            try {
                assertTrue(process.waitFor(60, TimeUnit.SECONDS))
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
            return events(output.readText())
        }
        val results = verify(text).results()
        val failures = mapOf(
            "Half" to false, "Worse" to true, "Shop.Bad" to true, "Shop.Till.Open" to false, "Shop.limit" to true
        )
        assertEquals(failures, results.associate { it.name to (it.failure != null) })
        val link = sourceLink(results.single { it.name == "Shop.Bad" }.failure!!.lines().first())!!
        assertTrue(text.lines()[link.line - 1].startsWith("assert x > 1", link.column))
        val declared = declarations(text).map { it.name }
        assertTrue(declared.containsAll(results.map { it.name }))
        // The suggestions of `--analyze-proofs` crash on a lemma without a body.
        val analyzed = verify("""
            function Square(x: int): int { x * x }
            lemma {:axiom} Trusted(x: int) ensures Square(x) >= 0
            method Shift(x: int, limit: int) requires x > 0 requires limit > 10 { assert x + 1 > 1; }
            method Never(x: int) requires x > 0 && x < 0 { assert x == 5; }
        """.trimIndent(), analyze = true)
        assertTrue(analyzed.results().isNotEmpty() && analyzed.results().all { it.failure == null })
        val report = analyzed.filterIsInstance<ProofEvent.Text>().single { "to review" in it.text }.text
        assertTrue(report, "to review: 2" in report && "(3,57): Warning: unnecessary requires" in report &&
            "(4,47): Warning: proved using contradictory" in report)
        assertEquals(SOURCE_CHECK, verify("method M() { x := 1; }").results().single().name)
    }
}
