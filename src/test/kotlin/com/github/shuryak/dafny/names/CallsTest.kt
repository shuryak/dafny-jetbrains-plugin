package com.github.shuryak.dafny.names

import org.junit.Assert.assertEquals
import org.junit.Test

class CallsTest {
    private val declarations = """
        datatype Shape = Box(int, int) | Dot(x: int)
        class Cell { constructor(value: int) { } constructor Make() { } }
        function Sum<T>(items: map<int, T>, ghost limit: nat := 10): int
        method Run() { }
    """.trimIndent()

    /** The parameters with the current one in brackets. `|` is the caret. */
    private fun shown(code: String): String? {
        val text = "$declarations\nmethod Main() { $code }"
        val offset = text.lastIndexOf('|')
        val source = Source("main", text.removeRange(offset, offset + 1))
        val call = Names(listOf(source)).callAround(source, offset) ?: return null
        val signature = call.signatures.single()
        val current = call.parameter(signature, offset).takeIf { it in signature.names.indices }
        return signature.parameters.mapIndexed { index, it -> if (index == current) "[$it]" else it }.joinToString("; ")
    }

    @Test fun highlightsTheParameterAtTheCaret() {
        assertEquals("[items: map<int, T>]; ghost limit: nat := 10", shown("x := Sum(|"))
        assertEquals("items: map<int, T>; [ghost limit: nat := 10]", shown("x := Sum(m, |);"))
        assertEquals("items: map<int, T>; [ghost limit: nat := 10]", shown("x := Sum<int>(f(1, 2), 3|);"))
        assertEquals("items: map<int, T>; [ghost limit: nat := 10]", shown("x := Sum(limit := 3|, items := m);"))
        assertEquals("items: map<int, T>; [ghost limit: nat := 10]", shown("x := Sum(m, (1 + |2));"))
    }

    @Test fun knowsConstructors() {
        assertEquals("int, int", shown("x := Box(1, |"))
        assertEquals("[x: int]", shown("x := Dot(|)"))
        assertEquals("[value: int]", shown("x := new Cell(|)"))
        assertEquals("", shown("x := new Cell.Make(|)"))
    }

    @Test fun staysAwayFromOtherBrackets() {
        for (code in listOf("x := (1 + |2);", "x := Unknown(|);", "x := Sum(m)|;", "if (|true) { }", "|Run();"))
            assertEquals(code, null, shown(code))
        val text = "method Run(x: int) { }"
        val source = Source("main", text)
        assertEquals(null, Names(listOf(source)).callAround(source, text.indexOf("x")))
    }
}
