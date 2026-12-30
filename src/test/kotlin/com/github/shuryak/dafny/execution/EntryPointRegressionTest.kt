package com.github.shuryak.dafny.execution

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CancellationException

class EntryPointRegressionTest {
    @Test fun movingAnEntryBetweenScopesRecomputesItsQualifiedNameAndUtf16Offset() {
        val prefix = "// 🚀 запуск\r\nmodule Client { class Console { "
        val declaration = "static method {:extern \"call\"} Main() {}"
        val text = prefix + declaration + " } }"
        assertEquals(listOf(EntryMethod("Client.Console.Main", text.indexOf("Main"))), mainMethods(text))

        val moved = text.replace("class Console { ", "").replace(" } }", " }")
        assertEquals(listOf(EntryMethod("Client.Main", moved.indexOf("Main"))), mainMethods(moved))
        assertTrue(mainMethods(moved.replace("Main()", "MainHelper()")).isEmpty())
    }

    @Test fun ghostMethodsInEitherModifierOrderAreExcludedFromBothPickers() {
        val source = """
            module A {
              class Worker {
                ghost static method Main() {}
                static ghost method Other() {}
                static method Start() {}
              }
            }
        """.trimIndent()
        assertEquals(listOf(EntryMethod("A.Worker.Start", source.indexOf("Start"))), entryMethods(source))
        assertTrue(mainMethods(source).isEmpty())
    }

    @Test fun multilineAttributesAndIncompleteEditsDoNotExposeSpuriousMainMethods() {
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
        val expected = EntryMethod("Second.Main", source.lastIndexOf("Main"))
        assertEquals(listOf("First.Run'", "First.IsReady?", "Second.Main"), entryMethods(source).map { it.name })
        for (suffix in listOf("/* method Main() {", "method Main", "method Main /*(", "method {:attr \"Main()")) {
            assertEquals(suffix, listOf(expected), mainMethods("$source\n$suffix"))
        }
    }

    @Test fun cancellationInterruptsLongNestedCommentsBeforeAnyMarkersArePublished() {
        val source = "/* outer /* nested */ " + "x".repeat(32_768) + " */ method Main() {}"
        val cancellation = CancellationException("Editor closed")
        var checks = 0
        val thrown = assertThrows(CancellationException::class.java) {
            mainMethods(source) { if (++checks == 5) throw cancellation }
        }
        assertSame(cancellation, thrown)
    }
}
