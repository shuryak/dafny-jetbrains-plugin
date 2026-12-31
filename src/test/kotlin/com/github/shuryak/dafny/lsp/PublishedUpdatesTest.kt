package com.github.shuryak.dafny.lsp

import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PublishedUpdatesTest {
    private val updates = PublishedUpdates<String>()
    private val resolved = CompilationStatus(URI, 5, "ResolutionSucceeded")
    private val symbols = SymbolStatus(URI, 5, emptyList())

    private fun replay(version: Int) = updates.get("first", PATH)?.replay(version)

    @Test fun anEditorOpenedAfterTheAnswerReceivesItInOrder() {
        // Dafny may report the symbols first, but a view ignores them until the text resolves.
        updates.put("first", PATH, symbols)
        assertEquals(emptyList<DafnyUpdate>(), replay(5))
        updates.put("first", PATH, resolved)
        assertEquals(listOf(resolved, symbols), replay(5))
    }

    @Test fun anotherVersionOrAnEditDiscardsTheAnswer() {
        updates.put("first", PATH, resolved)
        updates.put("first", PATH, symbols)
        assertEquals(emptyList<DafnyUpdate>(), replay(6))
        updates.put("first", PATH, resolved.copy(version = 6))
        assertEquals("Symbols of an older text", listOf(resolved.copy(version = 6)), replay(6))
        updates.invalidate(PATH)
        assertEquals(emptyList<DafnyUpdate>(), replay(6))
    }

    @Test fun aClosedFileWaitsForTheNextCompilation() {
        updates.put("first", PATH, resolved)
        updates.put("first", PATH, symbols)
        updates.put("first", PATH, SymbolStatus(URI, null, emptyList()))
        assertEquals("Reopening keeps the version", emptyList<DafnyUpdate>(), replay(5))
        updates.put("first", PATH, resolved)
        assertEquals(listOf(resolved, symbols), replay(5))
    }

    @Test fun aLateSnapshotDoesNotReplaceNewerResults() {
        val current = SymbolStatus(URI, 5, listOf(Verifiable(Range(Position(0, 7), Position(0, 8)), 5)))
        updates.put("first", PATH, current)
        updates.put("first", PATH, resolved.copy(version = 6))
        updates.put("first", PATH, symbols)
        assertEquals(current, updates.get("first", PATH)?.symbols)
        assertEquals(listOf(resolved.copy(version = 6)), replay(6))
    }

    @Test fun lineStatusesSurviveEdits() {
        val lines = VerificationLines(LineVerificationStatus(URI, 5, intArrayOf(200, 200)))
        assertTrue(lines.stripes.isNotEmpty())
        updates.put("first", PATH, lines)
        updates.invalidate(PATH)
        assertEquals(lines.stripes, updates.get("first", PATH)?.stripes)
    }

    @Test fun resultsBelongToOneServer() {
        updates.put("first", PATH, resolved)
        updates.put("second", PATH, resolved)
        assertNull(updates.get("first", "b.dfy"))
        updates.forget("first")
        assertNull("A restarted server must not inherit old results", updates.get("first", PATH))
        assertTrue(updates.get("second", PATH)!!.replay(5).isNotEmpty())
    }

    private companion object {
        const val URI = "file:///a.dfy"
        const val PATH = "/a.dfy"
    }
}
