package com.github.shuryak.dafny.execution

import com.github.shuryak.dafny.names.Source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EntryPointsTest {
    private fun entries(text: String) = Source("", text).entryMethods.map { it.name }
    private fun icons(text: String) = Source("", text).runnableMethods

    @Test fun commentsStringsAndGhostMethodsAreNotEntryPoints() {
        val code = """
            // method Main() {}
            /* outer /* nested */ method Main() {} */
            method Main2() {}
            method Other() {
                print "method Main() {";
                print @"method ""Main()"" }";
                var quote := '"';
            }
            ghost method Main() {}
            method /* trivia */ {:test} Main(args: seq<string>) {}
        """.trimIndent()
        assertEquals(listOf(EntryMethod("Main", code.lastIndexOf("Main"), test = true)), icons(code))
        assertEquals(listOf("Main2", "Other", "Main"), entries(code))
        assertEquals(listOf("W.Start"), entries(
            "class W { ghost static method Main() {} static ghost method Other() {} static method Start() {} }"))
        assertTrue(RunIcon("Main").isNavigateAction)
    }

    @Test fun namesIncludeModulesAndTypesAround() {
        val code = """
            module Outer.Inner {
                class App extends Lib.Base { static method Main() {} static method Tool() {} }
                module Deep.Down { method Main() {} }
                method Main() {}
            }
            method Main() {}
        """.trimIndent()
        assertEquals(listOf("Outer.Inner.App.Main", "Outer.Inner.App.Tool", "Outer.Inner.Deep.Down.Main", "Outer.Inner.Main", "Main"),
            entries(code))
    }

    @Test fun movingAMethodChangesItsNameAndOffset() {
        val text = "// 🚀 запуск\r\nmodule Client { class Console { static method {:extern \"call\"} Main() {} } }"
        assertEquals(listOf(EntryMethod("Client.Console.Main", text.indexOf("Main"))), icons(text))
        val moved = text.replace("class Console { ", "").replace(" } }", " }")
        assertEquals(listOf(EntryMethod("Client.Main", moved.indexOf("Main"))), icons(moved))
        assertTrue(icons(moved.replace("Main()", "MainHelper()")).isEmpty())
    }

    @Test fun incompleteEditsKeepTheOtherEntryPoints() {
        val source = """
            module First {
              method Run'() { print "escaped \" method Main() {}"; }
              method {:test} IsReady?() returns (ok: bool) { ok := true; }
            }
            module Second {
              method
                {:extern "method Main() {"}
                Main() {}
            }
        """.trimIndent()
        val expected = listOf("First.Run'", "First.IsReady?", "Second.Main")
        for (suffix in listOf("", "/* method Main() {", "method Main", "method Main /*(", "method {:attr \"Main()")) {
            assertEquals(suffix, expected, entries("$source\n$suffix"))
        }
    }

    @Test fun onlyMethodsMarkedAsTestsAreTests() {
        val text = """
            method {:testing} A() {}
            method {:doc "{:test}"} {:test} B() {}
            ghost method {:test} C() {}
            @Test @Other(1) method D() { E(); }
            method E() ensures old@Test(x) == 1 { }
            method F() {}
            // method {:test} G() {}
        """.trimIndent()
        assertEquals(listOf("B", "D"), icons(text).map { it.name })
        val source = Source("", text)
        assertEquals("D", source.testAt(text.indexOf("E();"))?.name)
        assertEquals("D", source.testAt(text.indexOf("@Test"))?.name)
        assertEquals("B", source.testAt(text.indexOf("method {:doc"))?.name)
        assertNull(source.testAt(text.indexOf("old@")))
    }
}
