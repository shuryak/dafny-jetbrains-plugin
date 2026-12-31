package com.github.shuryak.dafny.lsp

import org.eclipse.lsp4j.Position
import org.junit.Assert.*
import org.junit.Test

class CounterexampleTest {
    private fun state(text: String, line: Int = 0) = CounterexampleState(Position(line, 0), text)

    @Test fun labelsPutTheVariableFirstAndKeepOtherTerms() {
        assertEquals("value == 3", state("assume 3 == value;").label)
        assertEquals(
            "n != null, |s| > 0, n.val == 11, |s| == 2, s[0] == 11, c == Color.Green(19)",
            state("assume n != null && |s| > 0 && 11 == n.val && 2 == |s| && 11 == s[0] && Color.Green(19) == c;").label
        )
        assertEquals("flag == true, x == -1", state("assume true == flag && -1 == x;").label)
        assertEquals("x == 1, node == null", state("assume x == 1 && node == null;").label)
        assertEquals("'a' == 'b' == c", state("assume 'a' == 'b' == c;").label)
    }

    @Test fun loopGuardsBecomeAssumptionsAndEmptyStatesDisappear() {
        val loop = state("counterexampleLoopGuard12 := 3 == i && 0 == x;")
        assertEquals("i == 3, x == 0", loop.label)
        assertEquals("assume 3 == i && 0 == x;", loop.statement)
        for (empty in listOf("assume true;", "", ";", "counterexampleLoopGuard0 := true;")) {
            assertNull(state(empty).label)
            assertNull(state(empty).statement)
        }
    }

    @Test fun copyPrefersTheDeclarationAtTheCaret() {
        val states = listOf(state("assume 1 == a;", 2), state("assume true;", 3), state("assume 2 == b;", 7))
        val starts = listOf(1, 6, 10)
        assertEquals(listOf("assume 1 == a;"), assumptionsAt(states, starts, 1))
        assertEquals(listOf("assume 1 == a;"), assumptionsAt(states, starts, 5))
        assertEquals(listOf("assume 2 == b;"), assumptionsAt(states, starts, 9))
        val all = listOf("assume 1 == a;", "assume 2 == b;")
        assertEquals("A verified declaration falls back to the file", all, assumptionsAt(states, starts, 12))
        assertEquals("Above the first declaration", all, assumptionsAt(states, starts, 0))
        assertTrue(assumptionsAt(emptyList(), starts, 2).isEmpty())
    }

    @Test fun longStatesAreShortenedOnlyOnScreen() {
        val text = (1..80).joinToString(" && ", "assume ", ";") { "$it == value$it" }
        assertTrue(CounterexampleRenderer(state(text).label!!).text.length <= 160)
        assertEquals(text, state(text).statement)
    }
}
