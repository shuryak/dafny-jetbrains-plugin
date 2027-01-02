package com.github.shuryak.dafny.editor

import com.github.shuryak.dafny.DafnyCommand
import com.github.shuryak.dafny.DafnyOptions
import com.github.shuryak.dafny.command
import com.github.shuryak.dafny.execution.coverageArguments
import com.github.shuryak.dafny.names.Source
import com.github.shuryak.dafny.output
import com.github.shuryak.dafny.realDafny
import com.github.shuryak.dafny.useVerifierLocale
import com.intellij.execution.configurations.GeneralCommandLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.io.path.extension
import kotlin.io.path.readText
import kotlin.io.path.walk
import kotlin.io.path.writeText

class CoverageTest {
    @get:Rule val temporary = TemporaryFolder()

    /** Colored pieces of [text], one line for each. */
    private fun CoverageReport.show(text: String) = ranges(Source("file", text), text)
        .map { (range, coverage) -> "$coverage ${range.substring(text)}" }

    private fun page(vararg marks: Pair<String, String>): String {
        val pieces = marks.joinToString("") { (place, state) -> "<span class=\"$state\" id=\"$place\">text < & </span>" }
        return "<h1>S.dfy</h1>\n<h1 hidden>file:///shop/S%20x.dfy</h1>\n<pre>$pieces</pre>"
    }

    @Test fun realDafnyShowsWhatProofsUsed() {
        val root = temporary.root.toPath().toRealPath()
        val text = """
            method Ok(x: int) returns (y: int)
              requires x > 0
              requires x < 100
              ensures y > 0
            {
              var unused := "é😀<b>"; /* a
                comment & */ y := x + 1;
            }
            method NoBody(x: int)
        """.trimIndent()
        val source = root.resolve("With [space] & é.dfy").apply { writeText(text) }
        val report = root.resolve("report")
        val arguments = DafnyOptions(cliPath = realDafny()).command(DafnyCommand.PROOF_COVERAGE, source.toString())
        GeneralCommandLine(arguments).withWorkingDirectory(root).useVerifierLocale()
            .withParameters("--verification-coverage-report:$report").toProcessBuilder().output().success()
        val pages = report.walk().filter { it.extension == "html" }.mapNotNull { readCoverage(it.readText(), false) }
        val page = pages.single()
        assertEquals(source, page.file)
        val shown = page.show(text)
        assertEquals(shown.toString(), setOf("PARTIAL x > 0", "NONE x < 100", "PARTIAL y > 0",
            "FULL y := x + 1;", "FULL }"),
            shown.filter { "unused" !in it }.toSet())
        assertEquals("NONE unused := \"é😀<b>\";", shown.single { "unused" in it })
    }

    // Copied from `dafny test --coverage-report`, which needs the .NET SDK.
    @Test fun testsColorWholeBlocks() {
        val text = """
            module Shop {
              method Sign(x: int) returns (s: string)
              {
                if x < 0 {
                  // Nobody asks.
                  s := "neg";
                } else {
                  s := "pos";
                }
              }
              function F(x: int): int { if x > 3 then 1 else 2 }
              method Unused() { }
            }
        """.trimIndent()
        val html = page("1:1" to "na", "1:1" to "fc", "2:1" to "na", "3:1" to "fc", "4:1" to "nc", "5:1" to "na",
            "7:1" to "fc", "8:1" to "na", "11:1" to "pc", "12:1" to "nc", "13:1" to "na")
        val report = checkNotNull(readCoverage(html, true))
        assertEquals("""
            FULL {
            FULL if x < 0
            NONE {
            NONE s := "neg";
            NONE }
            FULL else {
            FULL s := "pos";
            FULL }
            FULL }
            PARTIAL function F(x: int): int { if x > 3 then 1 else 2 }
            NONE method Unused() { }
        """.trimIndent(), report.show(text).joinToString("\n"))
    }

    @Test fun aReportForOtherTextDoesNotFail() {
        val report = checkNotNull(readCoverage(page("1:1" to "fc", "2:90" to "nc", "700:3" to "pc"), false))
        for (text in listOf("", "method", "method M() {\n}\n", "method M() {")) report.show(text)
        assertEquals("S x.dfy", report.file.fileName.toString())
    }

    @Test fun indexAndLibrariesHaveNoSource() {
        assertNull(readCoverage("<h1>Verification coverage</h1>", false))
        assertNull(readCoverage("<h1 hidden>dllresource://DafnyPipeline/Std.dfy</h1>", false))
    }

    @Test fun onlyTheBackendOfTheTestsChanges() {
        assertEquals(listOf("--target:cs"), coverageArguments(emptyList()))
        for (target in listOf("--target:py", "--target=py", "--target py", "-t py", "-t:py").map { it.split(' ') }) {
            assertEquals(listOf("--no-verify:false", "extern.cs", "--target:cs"),
                coverageArguments(listOf("--no-verify:false") + target + "extern.cs"))
        }
        assertEquals(listOf("--target-like:1", "--target:cs"),
            coverageArguments(listOf("--output:bin/a", "--target-like:1", "-o", "x")))
    }
}
