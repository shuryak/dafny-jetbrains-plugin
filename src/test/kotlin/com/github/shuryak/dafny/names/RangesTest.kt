package com.github.shuryak.dafny.names

import org.junit.Assert.assertEquals
import org.junit.Test

class RangesTest {
    @Test fun blocksAndCommentsOfSeveralLinesFold() {
        val text = """
            // One line.

            // First
            // second
            method M(s: set<int>) requires s == {1, 2} { // beside
              /* long
                 comment */
              if true {
                print {1};
              }
            }
        """.trimIndent()
        val folded = Source("main", text).foldings().map { (range, shown) -> shown to range.substring(text).lines().first() }
        assertEquals(listOf("{...}" to "{ // beside", "{...}" to "{", "/*...*/" to "/* long", "//..." to "// First"), folded)
        assertEquals(emptyList<Any>(), Source("main", "method M() {\n  print 1;").foldings())
    }

    /** What the selection grows to, step by step. `|` is the caret. */
    private fun steps(marked: String): List<String> {
        val offset = marked.indexOf('|')
        val text = marked.removeRange(offset, offset + 1)
        return Source("main", text).selections(offset).filter { it.containsOffset(offset) }.distinct()
            .sortedBy { it.length }.map { it.substring(text) }
    }

    @Test fun theSelectionGrowsBySyntax() {
        assertEquals(listOf("b + 1", "a, b + 1", "(a, b + 1)", "x := F(a, b + 1);", "y := 2; x := F(a, b + 1);",
            "{ y := 2; x := F(a, b + 1); }", "method M() { y := 2; x := F(a, b + 1); }"),
            steps("method M() { y := 2; x := F(a, b| + 1); }"))
        assertEquals(listOf("a b", "\"a b\"", "print \"a b\";", "{ print \"a b\"; }", "method M() { print \"a b\"; }"),
            steps("method M() { print \"a| b\"; }"))
        assertEquals("// two words", steps("// two| words\nmethod M() { }").first())
        assertEquals(listOf("x;", "{ x; }", "if a { x; } else { y; }"),
            steps("method M() { z; if a { x|; } else { y; } w; }").take(3))
        assertEquals(emptyList<String>(), steps("|"))
    }
}
