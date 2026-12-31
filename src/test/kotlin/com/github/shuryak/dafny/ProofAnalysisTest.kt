package com.github.shuryak.dafny

import com.intellij.openapi.util.TextRange
import org.junit.Assert.*
import org.junit.Test

class ProofAnalysisTest {
    /** Applies [fix] to the text between `«` and `»`. */
    private fun apply(fix: ProofFix, marked: String): String? {
        val start = marked.indexOf('«')
        val text = marked.replace("«", "").replace("»", "")
        val change = fix.replacement(text, TextRange(start, marked.indexOf('»') - 1)) ?: return null
        return text.replaceRange(change.range.startOffset, change.range.endOffset, change.text)
    }

    @Test fun removesOnlyTheUnusedClause() {
        val fix = ProofFix.REMOVE_REQUIRES
        assertEquals("method M(x: int)\n  ensures true\n{ }",
            apply(fix, "method M(x: int)\n  requires «x > 0»\n  ensures true\n{ }"))
        assertEquals("method M(x: int) requires x > 1 { }", apply(fix, "method M(x: int) requires x > 1 requires «x > 0» { }"))
        assertEquals("method M(x: int) requires x > 1 { }", apply(fix, "method M(x: int) requires {:axiom} L: «x > 0» requires x > 1 { }"))
        assertEquals("lemma L(s: set<int>) // why\n{ }", apply(fix, "lemma L(s: set<int>) requires «s == {1}» // why\n{ }"))
        assertEquals("lemma L(x: int)\n", apply(fix, "lemma L(x: int)\n  requires «x > 0»"))
    }

    @Test fun ignoresAnOutdatedWarning() {
        val fix = ProofFix.REMOVE_REQUIRES
        assertNull(apply(fix, "method M(x: int) { print «x > 0»; }"))
        // Only a part of the condition is marked, so the rest would stay behind.
        assertNull(apply(fix, "method M(x: int) requires «x > 0» && x > 1 { }"))
        assertNull(apply(fix, "«»"))
        assertNull(apply(ProofFix.EXPECT_CONTRADICTION, "method M() { «assume» false; }"))
        assertEquals("assert {:contradiction} false;", apply(ProofFix.EXPECT_CONTRADICTION, "«assert» false;"))
    }
}
