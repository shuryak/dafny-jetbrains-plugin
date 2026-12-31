package com.github.shuryak.dafny.execution

import com.github.shuryak.dafny.DafnyOptions
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeUnit
import kotlin.io.path.readText

class TestOutputTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun events(output: String, exitCode: Int = 3): List<ProofEvent> {
        val reader = TestOutput()
        // The last line of a crashed program has no line break.
        return output.split(Regex("(?<=\n)")).filter(String::isNotEmpty).flatMap(reader::accept) + reader.end(exitCode)
    }
    private fun List<ProofEvent>.results() = filterIsInstance<ProofEvent.Finished>()
    private val header = "\nDafny program verifier did not attempt verification\n"

    @Test fun printedTextAndMultilineMessagesStayWithTheirTests() {
        val events = events(header + "A.Prints: check PASSED\nPASSED\nA.Ok?: PASSED\nA.Bad: got 5 FAILED\nFAILED\n" +
            "\ta.dfy(3,39): two\nlines\nReturns: FAILED\n\tR.Bad(\"oops\")\nLast': donePASSED\n" +
            "[Program halted] a.dfy(1,0): Test failures occurred: see above.\n\n")
        val (prints, ok, bad, returns, last) = events.results()
        assertEquals(listOf("A.Prints", "A.Ok?", "A.Bad", "Returns", "Last'"), events.results().map { it.name })
        assertEquals("check PASSED\n", prints.log)
        assertEquals("" to null, ok.log to ok.failure)
        assertEquals("got 5 FAILED\n", bad.log)
        assertEquals("a.dfy(3,39): two\nlines", bad.failure)
        assertEquals("two", failureSummary(bad.failure!!))
        assertEquals("R.Bad(\"oops\")", failureSummary(returns.failure!!))
        assertEquals("done\n" to null, last.log to last.failure)
        assertTrue(events.filterIsInstance<ProofEvent.Text>().any { "[Program halted]" in it.text })
    }

    @Test fun crashFailsTheRunningTestButStoppingDoesNot() {
        val output = header + "Fine: PASSED\nCrash: before"
        val (fine, crash) = events(output).results()
        assertNull(fine.failure)
        assertEquals("before\n", crash.log)
        assertTrue(crash.failure!!.startsWith("The program crashed"))
        assertEquals(listOf("Fine"), events(output, 143).results().map { it.name })
        assertTrue(ProofEvent.Started("Crash") in events(output, 143))
    }

    @Test fun rejectedSourcesAndCompilerNotesAreNotTests() {
        val rejected = events("a.dfy(1,15): Error: bad signature\n  |\n\n1 resolution/type errors detected in a\n", 2)
        assertEquals("bad signature", failureSummary(rejected.results().single().failure!!))
        assertEquals(SOURCE_CHECK, rejected.results().single().name)
        assertTrue(events("Note: something\n$header", 0).results().isEmpty())
    }

    @Test fun realDafnyRunsExactlyTheChosenTest() {
        val cli = System.getenv("DAFNY_TEST_CLI")
        assumeTrue("Set DAFNY_TEST_CLI to run real tests", !cli.isNullOrBlank())
        val source = temporary.newFile("Shop.dfy")
        source.writeText("""
            module Shop {
              method {:test} Free?() { print "PASSED\n"; expect 1 == 2, "not free"; }
              method {:test} Free() { expect true; }
              method {:test} Fre() { expect true; }
              method {:test} Freed() { expect true; }
            }
            module Big.Shop { @Test method Free() { expect false; } }
        """.trimIndent())
        val names = runnableMethods(source.readText()).map { it.name }
        assertEquals(listOf("Shop.Free?", "Shop.Free", "Shop.Fre", "Shop.Freed", "Big.Shop.Free"), names)
        fun run(name: String?): List<ProofEvent.Finished> {
            val options = DafnyRunOptions().apply { start(source.path, name, true); target = "py" }
            val plan = options.commandLine(DafnyOptions(cliPath = cli), temporary.root.toPath())
            val output = temporary.newFile().toPath()
            val process = plan.toProcessBuilder().redirectErrorStream(true).redirectOutput(output.toFile()).start()
            try {
                assertTrue(process.waitFor(45, TimeUnit.SECONDS))
                return events(output.readText(), process.exitValue()).results()
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
        }
        assertEquals(listOf("Shop.Free"), run("Shop.Free").map { it.name })
        val question = run("Shop.Free?").single()
        assertEquals("Shop.Free?" to "PASSED\n", question.name to question.log)
        assertEquals("not free", failureSummary(question.failure!!))
        val all = run(null)
        assertEquals(names.toSet(), all.map { it.name }.toSet())
        assertEquals(setOf("Shop.Free?", "Big.Shop.Free"), all.filter { it.failure != null }.map { it.name }.toSet())
    }

    @Test fun onlyMethodsMarkedAsTestsAreTests() {
        val source = """
            method {:testing} A() {}
            method {:doc "{:test}"} {:test} B() {}
            ghost method {:test} C() {}
            @Test @Other(1) method D() { E(); }
            method E() { assert old@Test(x) == 1; }
            method F() {}
            // method {:test} G() {}
        """.trimIndent()
        assertEquals(listOf("B", "D"), runnableMethods(source).map { it.name })
        assertEquals("D", testAt(source, source.indexOf("E();"))?.name)
        assertEquals("B", testAt(source, source.indexOf("method {:doc"))?.name)
        assertNull(testAt(source, source.indexOf("assert old")))
    }

    @Test fun testConfigurationReplacesDefaultsAndDropsProgramArguments() {
        val source = temporary.newFile("a.dfy")
        val run = DafnyRunOptions().apply {
            start(source.path, "M.T?", true)
            mainMethod = "M.Main"
            programArguments = "one"
        }
        val defaults = DafnyOptions(dafnyRunArguments = "--methods-to-test\n.*\n--target:py")
        assertEquals(listOf("test", "--no-verify", "--target:py", "--methods-to-test:^M\\.T\\?$", source.path),
            run.commandLine(defaults, temporary.root.toPath()).parametersList.list)
        run.testMethod = ""
        assertEquals(listOf("test", "--no-verify", source.path),
            run.commandLine(DafnyOptions(), temporary.root.toPath()).parametersList.list)
        assertTrue(run.starts(source.path, null, true))
        assertFalse(run.starts(source.path, "M.Main", false))
    }
}
