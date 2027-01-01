package com.github.shuryak.dafny.lsp

import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticRelatedInformation
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.junit.Assert.assertEquals
import org.junit.Test

class TooltipTest {
    private val range = Range(Position(4, 2), Position(4, 3))

    @Test fun relatedPlacesAreLinks() {
        val error = Diagnostic(range, "a < b\ncould not be proved")
        assertEquals("<html>a &lt; b<br>could not be proved</html>", tooltip(error) { error("No places") })
        error.relatedInformation = listOf(
            DiagnosticRelatedInformation(Location("file:///p/My%20File+1.dfy", range), "this is <it>"),
            DiagnosticRelatedInformation(Location("file:///p/Gone.dfy", range), "and this"),
        )
        assertEquals(
            "<html>a &lt; b<br>could not be proved" +
                "<br><a href=\"#navigation/p/a&amp;b:7\">My File+1.dfy:5</a> this is &lt;it&gt;" +
                "<br>Gone.dfy:5 and this</html>",
            tooltip(error) { if ("Gone" in it.uri) null else "#navigation/p/a&b:7" },
        )
    }
}
