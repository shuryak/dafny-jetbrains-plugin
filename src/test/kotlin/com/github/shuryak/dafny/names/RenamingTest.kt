package com.github.shuryak.dafny.names

import com.github.shuryak.dafny.DafnyCommand
import com.github.shuryak.dafny.DafnyOptions
import com.github.shuryak.dafny.command
import com.github.shuryak.dafny.output
import com.github.shuryak.dafny.realDafny
import com.github.shuryak.dafny.useVerifierLocale
import com.intellij.execution.configurations.GeneralCommandLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.io.path.writeText

class RenamingTest {
    @get:Rule val temporary = TemporaryFolder()

    /** Renames the name after `<caret>` and returns all texts. */
    private fun rename(newName: String, vararg files: String): List<String> {
        val sources = files.mapIndexed { index, text -> Source("file$index", text.replace("<caret>", "")) }
        val file = files.indexOfFirst { "<caret>" in it }
        val offset = files[file].indexOf("<caret>")
        val found = Renaming(sources).rename(sources[file], offset, newName).groupBy({ it.source }, { it.start })
        val length = checkNotNull(identifierAt(files[file].replace("<caret>", ""), offset))
            .substring(files[file].replace("<caret>", "")).removeSuffix("?").length
        return sources.map { it.replace(found[it.id].orEmpty().sorted(), length, newName) }
    }

    private fun refuses(newName: String, vararg files: String): String =
        assertThrows(RenameProblem::class.java) { rename(newName, *files) }.message.orEmpty()

    @Test fun localNamesKeepTheirNeighbors() {
        assertEquals(
            listOf("method M(sum: int) { { var a := 2; print a; } print sum, c.a; } method N(a: int)"),
            rename("sum", "method M(<caret>a: int) { { var a := 2; print a; } print a, c.a; } method N(a: int)"),
        )
        assertEquals(listOf("method M() { var n := 1; n := n + 1; }"),
            rename("n", "method M() { var long := 1; long := <caret>long + 1; }"))
    }

    @Test fun declarationsChangeInEveryFile() {
        assertEquals(
            listOf("module A { const Size := 1 }", "module B { import opened A const y := Size + A.Size }"),
            rename("Size", "module A { const F := 1 }", "module B { import opened A const y := <caret>F + A.F }"),
        )
        assertEquals(listOf("datatype T = Sure(id: int) | No function F(t: T): bool { t.Sure? && t == Sure(1) }"),
            rename("Sure", "datatype T = <caret>Is(id: int) | No function F(t: T): bool { t.Is? && t == Is(1) }"))
    }

    @Test fun relatedDeclarationsChangeTogether() {
        assertEquals(
            listOf("trait T { method Say() } class C extends T { method Say() {} } method M(c: C) { c.Say(); }"),
            rename("Say",
                "trait T { method A() } class C extends T { method <caret>A() {} } method M(c: C) { c.A(); }"),
        )
        assertEquals(listOf("datatype T = A(key: int) | B(key: int) function F(t: T): int { t.key }"),
            rename("key", "datatype T = A(id: int) | B(<caret>id: int) function F(t: T): int { t.id }"))
    }

    @Test fun aTakenNameIsRefused() {
        val message = "b already means something else here."
        for (text in listOf(
            "method M(<caret>a: int) { var b := 1; print a; }",
            "method M(a: int, b: int) { print <caret>a; }",
            "const <caret>a := 1 const b := 2",
            "const <caret>a := 1 method M(b: int) { print a; }",
            "const b := 1 method M(<caret>a: int) { print b; }",
            "class C { var <caret>a: int var b: int }",
        )) assertEquals(text, message, refuses("b", text))
        // Another scope may repeat the name.
        rename("b", "method M(<caret>a: int) { print a; } method N(b: int) { print b; }")
    }

    @Test fun anUnclearUseIsRefused() {
        val types = "datatype A = A(id: int) datatype B = B(<caret>id: int)"
        val unclear = "method M() { print unknown().id; }"
        assertEquals("It isn't clear what id means on line 2 of file0.", refuses("key", "$types\n$unclear"))
        // Another program in the same directory doesn't matter.
        val sources = listOf(Source("here", types.replace("<caret>", "")), Source("there", unclear))
        assertEquals(1, Renaming(sources, setOf("here")).rename(sources[0], types.indexOf("<caret>"), "key").size)
        assertTrue("isn't in the project" in refuses("x", "method M() { <caret>missing(); }"))
    }

    @Test fun realDafnyAcceptsTheResult() {
        val text = """
            trait Shape { function Area(): nat reads this method Grow(more: nat) modifies this }
            class Square extends Shape {
              var side: nat
              constructor(side: nat) ensures this.side == side { this.side := side; }
              function Area(): nat reads this { side * side }
              method Grow(more: nat) modifies this { side := side + more; }
            }
            datatype Plan = Fixed(size: nat) | Free(size: nat, note: string)
            function Size(plan: Plan): nat { match plan case Fixed(size) => size case Free(size, _) => size }
            method Use(plan: Plan) {
              var square := new Square(side := plan.size);
              square.Grow(more := 1);
              label here: while square.side < 3 decreases 3 - square.side { square.Grow(1); break here; }
              var all := set size | size in {1, 2} && size > 1;
              assert plan.Fixed? ==> plan.(size := 2).size == 2;
            }
        """.trimIndent()
        val root = temporary.root.toPath()
        val original = Source("file", text)
        var renamed = 0
        for (token in original.tokens.filter { it.isName }.distinctBy { it.text }) {
            val result = try {
                rename("renamed'", text.replaceRange(token.start, token.start, "<caret>")).single()
            } catch (_: RenameProblem) {
                continue
            }
            val file = root.resolve("Renamed${renamed++}.dfy").apply { writeText("module M$renamed {\n$result\n}\n") }
            val line = DafnyOptions(cliPath = realDafny()).command(DafnyCommand.VERIFY, file.toString())
            val (_, output) = GeneralCommandLine(line.map { if (it == "verify") "resolve" else it })
                .withWorkingDirectory(root).useVerifierLocale().toProcessBuilder().output()
            assertTrue("$token\n$result\n$output", "Error" !in output)
        }
        assertTrue("Renamed only $renamed names", renamed > 12)
    }
}
