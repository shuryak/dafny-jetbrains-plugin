package com.github.shuryak.dafny.execution

import com.github.shuryak.dafny.DafnyCommand
import com.github.shuryak.dafny.DafnyOptions
import com.github.shuryak.dafny.command
import com.github.shuryak.dafny.output
import com.github.shuryak.dafny.realDafny
import com.github.shuryak.dafny.useVerifierLocale
import com.intellij.execution.configurations.GeneralCommandLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.io.path.Path
import kotlin.io.path.writeText

class AssertionOutputTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun events(output: String, exitCode: Int = 4): List<ResultEvent> {
        val reader = AssertionOutput()
        return output.lineSequence().flatMap { reader.accept("$it\n") }.toList() + reader.end(exitCode)
    }
    private fun List<ResultEvent>.results() = filterIsInstance<ResultEvent.Finished>()

    private val progress = """
        Verified 0/1 symbols. Waiting for M.Hard to verify.
        Verified 1/3 of M.Hard: assertion at line 8 - verified successfully (time: 0:00:00.2113072, resource count: 250)
        Verified 2/3 of M.Hard: assertion at line 7 - timed out (time: 0:00:03.1462946, resource count: 9000)
        sub/A.dfy(7,4): Error: Verification of 'M.Hard' timed out after 3 seconds.
        sub/A.dfy(9,2): Error: a postcondition could not be proved on this return path
        sub/A.dfy(5,12): Related location: this is the postcondition that could not be proved
    """.trimIndent()

    private fun batch(number: Int, outcome: String, duration: String, resources: Int, place: String) = """
          Assertion batch $number:
            Outcome: $outcome
            Duration: $duration
            Resource count: $resources

            Assertions:
              $place
    """

    private val log = "\nDafny program verifier finished with 1 assertions verified, 1 error, 1 time out\n\n" +
        "Results for M.Hard (correctness)\n  Overall outcome: TimedOut\n  Overall resource count: 10000\n" +
        batch(1, "Valid", "00:00:00.2113072", 250, "A.dfy(8,5): assertion always holds") +
        batch(2, "TimeOut", "00:00:03.1462946", 9000, "A.dfy(7,5): assertion always holds") +
        batch(3, "Invalid", "00:00:00.0500000", 750, "A.dfy(5,13): this postcondition holds")

    @Test fun expensiveAssertionsComeFirstWithTheirOwnErrors() {
        val events = events(progress + log)
        val (slow, postcondition, cheap) = events.results()
        assertEquals(3, events.filterIsInstance<ResultEvent.Total>().single().count)
        assertEquals("7:5 assertion always holds", slow.name)
        assertEquals("Timed out", slow.message)
        assertEquals("sub/A.dfy(7,4): Error: Verification of 'M.Hard' timed out after 3 seconds.", slow.failure)
        assertEquals("correctness, resources 9,000 (90%), 3146 ms\n", slow.log)
        assertEquals("5:13 this postcondition holds", postcondition.name)
        val failure = checkNotNull(postcondition.failure)
        assertTrue(failure, failure.startsWith("sub/A.dfy(9,2): Error:"))
        assertTrue(failure, "Related location" in failure && "timed out" !in failure)
        assertNull(cheap.failure)
        assertNull(cheap.message)
        assertTrue("Progress appears at once", events.first() == ResultEvent.Text(progress.lines().first() + "\n"))
    }

    @Test fun aStoppedRunKeepsItsErrors() {
        val events = events(progress, exitCode = 130)
        assertTrue(events.results().isEmpty())
        assertTrue(events.filterIsInstance<ResultEvent.Text>().any { "timed out after" in it.text })
    }

    @Test fun realDafnyProvesOnlyTheChosenDeclaration() {
        val root = temporary.root.toPath()
        val source = root.resolve("A.dfy")
        source.writeText("""
            lemma Other() { assert 1 == 2; }
            lemma Chosen(x: nat, s: seq<int>)
              requires |s| > 2
            {
              assert x * x >= x;
              assert s[2] == 7;
            }
            class C { var n: nat constructor() ensures n == 1 { n := 1; } }
            lemma Empty() { }
        """.trimIndent())
        fun run(line: Int): List<ResultEvent> {
            val arguments = DafnyOptions(cliPath = realDafny()).command(DafnyCommand.ISOLATE, source.toString())
            val command = GeneralCommandLine(arguments).withWorkingDirectory(root).useVerifierLocale()
                .withParameters(PROOF_PROGRESS, checkNotNull(positionFilter(source, source, line)))
            val (code, text) = command.toProcessBuilder().output()
            return events(text, code)
        }
        val results = run(2).results()
        assertEquals(setOf("5:3 assertion always holds", "6:11 index in range", "6:3 assertion always holds"),
            results.map { it.name }.toSet())
        assertTrue(results.single { it.failure != null }.failure!!, results.all { it.resources > 0 })
        assertTrue("A.dfy(6,2): Error: assertion might not hold" in results.single { it.failure != null }.failure!!)
        assertTrue(run(8).results().let { it.isNotEmpty() && it.all { result -> result.failure == null } })
        assertTrue(run(9).results().isEmpty())
        source.writeText("lemma Broken() { missing(); }")
        assertEquals(SOURCE_CHECK, run(1).results().single().name)
    }

    @Test fun positionsAreSuffixesOfPaths() {
        val (source, input) = Path("/p/src/A.dfy") to Path("/p/dfyconfig.toml")
        assertEquals("--filter-position:/src/A.dfy:4", positionFilter(source, input, 4))
        assertEquals("--filter-position:/src/A.dfy", positionFilter(source, input))
        assertEquals("--filter-position:/A.dfy:4", positionFilter(source, source, 4))
    }
}
