package com.github.shuryak.dafny

import com.github.shuryak.dafny.names.Source
import com.github.shuryak.dafny.names.enclosing
import org.junit.Assert.assertEquals
import org.junit.Test

class EnclosingTest {
    private fun at(text: String): List<String> {
        val offset = text.indexOf('|')
        return Source("a.dfy", text.removeRange(offset, offset + 1)).enclosing(offset).map { it.name }
    }

    @Test fun findsTheDeclarationAroundTheCaret() {
        assertEquals(listOf("A"), at("|method A() { } method B() { }"))
        assertEquals(listOf("A"), at("method A() requires |true { } method B() { }"))
        assertEquals(listOf("A"), at("method A() {\n  var x := 1;\n  |\n}\nmethod B() { }"))
        assertEquals(listOf("A"), at("method A() { }| method B() { }"))
        assertEquals(listOf("B"), at("method A() { }|method B() { }"))
        assertEquals(listOf("Get", "C"), at("module M { class C { function Get(): int { |1 } } }"))
    }

    @Test fun aCommentOrIndentBelongsToTheNextDeclaration() {
        assertEquals(listOf("B"), at("method A() { }\n\n// About |B.\nmethod B() { }"))
        assertEquals(listOf("B"), at("module M {\n  method A() { }\n | method B() { }\n}"))
        assertEquals(listOf("A"), at("module M {\n | method A() { }\n}"))
    }

    @Test fun attributesAndModifiersBelongToTheirDeclaration() {
        for (start in listOf("|@Test ghost", "@Te|st ghost", "@Fuel(A, |1) @Test ghost", "@Test gh|ost", "@Test ghost| ")) {
            assertEquals(start, listOf("B"), at("method A() { }\n$start method B() { }"))
        }
        // Without a space, `@` refers to a label.
        assertEquals(listOf("A"), at("method A() ensures old@La|bel(x) method B() { }"))
    }

    @Test fun nothingAroundTheCaretIsNotAnError() {
        assertEquals(emptyList<String>(), at("|"))
        assertEquals(emptyList<String>(), at("method A() { }\n|"))
        assertEquals(emptyList<String>(), at("module M {\n  method A() { }\n|}"))
    }
}
