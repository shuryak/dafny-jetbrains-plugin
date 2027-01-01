package com.github.shuryak.dafny.names

import org.junit.Assert.*
import org.junit.Test

/** The server isn't involved here: see NamesAgainstDafnyTest for the comparison with Dafny. */
class DafnyNamesTest {
    /** Text with one `<caret>` in the name to look up and `<1>`, `<2>`… before the expected declarations. */
    private fun check(vararg files: String) {
        val markers = Regex("<caret>|<\\d>")
        val expected = mutableSetOf<Pair<String, Int>>()
        var caret: Pair<Int, Int>? = null
        val sources = files.mapIndexed { index, text ->
            var removed = 0
            for (marker in markers.findAll(text)) {
                val offset = marker.range.first - removed
                if (marker.value == "<caret>") caret = index to offset else expected += "file$index" to offset
                removed += marker.value.length
            }
            Source("file$index", text.replace(markers, ""))
        }
        val (file, offset) = checkNotNull(caret)
        val found = Names(sources).find(sources[file], offset).map { it.source.id to it.start }.toSet()
        assertEquals(files.joinToString("\n---\n"), expected, found)
    }

    @Test fun hoverSelectsOnlyTheIdentifierUnderTheMouse() {
        val text = "assert obj.Valid_name2?'(n ) && 12 > 0"
        val word = "Valid_name2?'"
        val start = text.indexOf(word)
        for (index in word.indices) {
            assertEquals(word, identifierAt(text, start + index)?.substring(text))
        }
        // The IDE reports the offset after the word for the right half of its last letter.
        assertEquals(word, identifierAt(text, start + word.length)?.substring(text))
        assertEquals("obj", identifierAt(text, text.indexOf('.'))?.substring(text))
        for (offset in listOf(-1, text.indexOf(')'), text.indexOf("&&"), text.indexOf("12"), text.length)) {
            assertNull(identifierAt(text, offset))
        }
    }

    @Test fun findsDeclarationsInOtherFilesWithoutAProject() {
        val facts = "module Facts { datatype <1>Fact = Known(id: int) }"
        check(facts, "module Core { import opened Facts\n function After(f: set<<caret>Fact>): int }")
        check("module <1>Facts { }", "module Core { import opened <caret>Facts }")
        check("module Facts { function <1>Size(): int }", "module Core { import F = Facts\n const x := F.<caret>Size() }")
        check("replaceable module <1>Plan { }", "module Core replaces <caret>Plan { }")
        check("class C { var <1>f: int } predicate P(older c: C) { c.<caret>f > 0 }")
        check("method M() { var <1>older := 1; print <caret>older; }")
        check("module Plan { function <1>Decide(): int }", "module Core refines Plan { const x := <caret>Decide() }")
    }

    @Test fun findsParametersAndBoundNames() {
        check("function Go(<1>steps: seq<int>): int decreases |<caret>steps| { 0 }")
        check("lemma L() ensures forall <1>a, b | a < b :: b > <caret>a { }")
        check("function F(s: S): int { match s case A(<1>x) => <caret>x case B(x) => x }")
        check("method M() { var <1>x := 1; { var x := 2; } print <caret>x; }")
        check("method M() { var <1>x := 1; { var x := <caret>x; } }")
        check("method M() { var f := (<1>x: int) => <caret>x + 1; }")
        check("method M() { label <1>here: while true { break <caret>here; } }")
    }

    @Test fun usesTheTypeToChooseAMember() {
        val types = "datatype A = A(<1>id: int) datatype B = B(id: int)"
        check("$types function F(a: A): int { a.<caret>id }")
        check("$types function F(all: seq<A>): int { all[0].<caret>id }")
        check("$types function F(all: set<A>): bool { exists x :: x in all && x.<caret>id == 0 }")
        // An unknown type gives every member with this name.
        check("datatype A = A(<1>id: int) datatype B = B(<2>id: int) method M() { print unknown().<caret>id; }")
    }

    @Test fun findsMembersOfTypesWithAConstraint() {
        for (type in listOf(
            "newtype N = x: int | 0 <= x < 10", "newtype N = x | x in {1, 3} witness 3", "newtype N = x: int | true ghost witness *",
            "datatype N = A | ghost B(x: int)", "datatype N = ghost A | B",
        )) check("$type { const <1>Top := 9 } const y := N.<caret>Top")
        // The constraint sees the bound variable, the members don't.
        check("newtype N = <1>x: int | 0 <= <caret>x { }")
        check("newtype N = x: int | 0 <= x { static const <1>x := 1 static const y := <caret>x }")
    }

    @Test fun aLetExpressionInAContractIsNotAField() {
        val contract = "ensures var a := x; var b := a; a == b"
        check("class C { method M(x: int) $contract { var <1>y := 1; print <caret>y; } }")
        check("class C { method M(x: int) $contract var <1>b: int method N() { print <caret>b; } }")
        check("class C { method M() decreases * var <1>b: int method N() { print <caret>b; } }")
        // Without the semicolon, the next declaration is still there.
        check("class C { method M() ensures var a := method <1>N() { <caret>N(); } }")
    }

    @Test fun someKeywordsAreNamesToo() {
        check("method <1>least() { <caret>least(); }")
        check("const <1>to := 1 least predicate P() { <caret>to == 1 }")
    }

    @Test fun fieldsDifferFromCallsConstructorsAndTypes() {
        val source = Source("file", "assert p.Accept(p.state, q.convert<int>(42), Lib.list<T>, xs[0..n]) == Shape.Dot" +
            " && a.size < b.size && (c) > d; // e.f")
        assertEquals(listOf("state", "size", "size"), source.tokens.indices.filter(source::isField).map(source::text))
    }

    @Test fun brokenCodeStillNavigates() {
        check("function <1>F(x: int): int { x\nmethod M() { var y := <caret>F(1; }")
        check("module M { function <1>F(): int { ) } }\nlemma L() { M.<caret>F(); \" }")
        val unfinished = "datatype T = A(x: int | B\nfunction F(t: T): int { match t case A(x) => x. case /* 'a"
        for (length in 0..unfinished.length) {
            val source = Source("file", unfinished.take(length))
            for (offset in 0..length) Names(listOf(source)).find(source, offset)
        }
    }

    @Test fun cyclesEnd() {
        val source = Source("file", """
            module A { import opened B  type T = B.T  const c := B.c }
            module B { import opened A  type T = A.T  const c := A.c  function F(): int { c.x + T.y } }
            module C refines C { trait R extends R { } function G(r: R): int { r.z } }
        """)
        for (token in source.tokens) Names(listOf(source)).find(source, token.start)
    }

    @Test fun aDeclarationLeadsToItsUses() {
        val library = Source("library", "module Facts { datatype Fact = Known(id: int) | Lost }")
        val client = Source("client", "module Core { import opened Facts\n predicate P(f: Fact) { f.Known? && f.id == 0 || f == Known(1) } }")
        val names = Names(listOf(library, client))
        fun uses(name: String) = names.usages(names.find(library, library.tokens.first { it.text == name }.start).single())
            .map { (source, token) -> source.id to token.text }
        assertEquals(listOf("client" to "Known?", "client" to "Known"), uses("Known"))
        assertEquals(listOf("client" to "id"), uses("id"))
        assertEquals(emptyList<Any>(), uses("Lost"))
    }

    @Test fun aLongSearchStopsWhenTheIdeNeedsTheLock() {
        class Canceled : RuntimeException()
        val source = Source("file", "function F(x: int): int { " + "F(x) + ".repeat(1_000) + "0 }")
        var checks = 0
        val names = Names(listOf(source)) { if (++checks > 10) throw Canceled() }
        val function = names.find(source, "function ".length).single()
        assertThrows(Canceled::class.java) { names.usages(function) }
        assertEquals(11, checks)
    }

    @Test fun reportsOnlyModulesThatDafnyCannotSee() {
        val facts = Source("facts", "module Facts { }")
        val core = Source("core", "include \"Rules.dfy\"\nmodule Core refines Rules { import opened Facts import Std.Wrappers import Inner module Inner { } }")
        val rules = Source("rules", "module Rules { }")
        val names = Names(listOf(facts, core, rules))
        assertEquals(listOf("Rules.dfy"), core.includes)
        assertEquals(listOf("Facts"), names.missingModules(core, setOf("core", "rules")))
        assertEquals(emptyList<String>(), names.missingModules(core, setOf("core", "rules", "facts")))
    }
}
