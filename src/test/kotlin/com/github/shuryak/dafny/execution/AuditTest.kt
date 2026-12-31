package com.github.shuryak.dafny.execution

import com.github.shuryak.dafny.DafnyCommand
import com.github.shuryak.dafny.DafnyOptions
import com.github.shuryak.dafny.command
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeUnit

class AuditTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun onlyAuditFindingsAreAssumptions() {
        val found = assumptions("""
            a.dfy(7,4): Warning: assume statement has no {:axiom} annotation
            C:\my dir\a.dfy(7,4): Warning: Pay: Definition has `assume` statement in body. Possible mitigation: Replace with `assert` and prove or add `{:axiom}`.
            a.dfy(2,17): Warning: Ok?: Declaration has explicit `{:axiom}` attribute. Possible mitigation: Provide a proof or test.
            a.dfy(2,17): Warning: Ok?: Declaration has explicit `{:axiom}` attribute. Possible mitigation: Provide a proof or test.
            Dafny auditor completed with 2 findings
        """.trimIndent())
        assertEquals(listOf("Pay", "Ok?"), found.map { it.declaration })
        val (hidden, axiom) = found
        assertEquals(listOf("C:\\my dir\\a.dfy", 7, 4), hidden.link.run { listOf(path, line, column) })
        assertEquals("Definition has assume statement in body. Replace with assert and prove or add {:axiom}", hidden.title)
        assertFalse(hidden.intended)
        assertTrue(axiom.intended)
        assertEquals("Trusted on purpose: declaration has explicit {:axiom} attribute. Provide a proof or test", axiom.title)
        assertEquals(listOf(hidden.title, axiom.title), listOf(axiom.title, hidden.title).sorted())
    }

    @Test fun realDafnyReportsEveryKindAtItsSource() {
        val cli = System.getenv("DAFNY_TEST_CLI")
        assumeTrue("Set DAFNY_TEST_CLI to run a real audit", !cli.isNullOrBlank())
        val source = temporary.newFile("Bank.dfy")
        source.writeText("""
            module Bank {
              lemma {:axiom} Trusted(x: int) ensures x * x >= 0
              lemma NoBody(x: int) ensures x == x
              method Pay(x: int) { assume x > 0; assume {:axiom} x > 1; }
              method {:verify false} Skipped() {}
              method Proved() { assert true; }
            }
        """.trimIndent())
        fun audit(): Pair<Int, String> {
            val process = ProcessBuilder(DafnyOptions(cliPath = cli).command(DafnyCommand.AUDIT, source.path))
                .redirectErrorStream(true).start()
            try {
                val output = process.inputStream.bufferedReader().readText()
                assertTrue(process.waitFor(30, TimeUnit.SECONDS))
                return process.exitValue() to output
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
        }
        val (code, output) = audit()
        assertEquals(output, 0, code)
        val lines = source.readLines()
        val places = assumptions(output).map { it.declaration to lines[it.link.line - 1].drop(it.link.column).substringBefore(' ').substringBefore('(') }
        assertEquals(output, setOf("Trusted" to "Trusted", "NoBody" to "NoBody", "Pay" to "assume", "Skipped" to "Skipped"), places.toSet())
        assertEquals(5, places.size)
        assertEquals(2, assumptions(output).count { it.intended })
        source.appendText("\nmethod Broken( {")
        assertNotEquals(0, audit().first)
    }
}
