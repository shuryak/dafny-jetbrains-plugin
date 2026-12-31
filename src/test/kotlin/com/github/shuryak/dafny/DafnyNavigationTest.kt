package com.github.shuryak.dafny

import com.github.shuryak.dafny.names.identifierAt
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.LocationLink
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.junit.Assert.*
import org.junit.Test

class DafnyNavigationTest {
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

    @Test fun navigationDistinguishesDeclarationsFromOtherFilesAndAmbiguity() {
        val uri = "file:///demo.dfy"
        val range = Range(Position(1, 7), Position(1, 16))
        val self = Location(uri, range)
        val other = Location("file:///other.dfy", range)
        fun kind(vararg results: Location) = definitionKind(Either.forLeft(results.toList()), uri, range.start)
        assertNull(kind())
        assertEquals(DefinitionKind.DECLARATION, kind(self, self))
        assertEquals(DefinitionKind.REFERENCE, kind(other))
        assertEquals(DefinitionKind.REFERENCE, kind(self, other))
        val link = LocationLink(uri, Range(Position(0, 0), Position(3, 0)), range)
        assertEquals(DefinitionKind.DECLARATION, definitionKind(Either.forRight(listOf(link)), uri, range.start))
    }
}
