package com.github.shuryak.dafny.ide

import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.codeInsight.hint.TooltipLinkHandlerEP
import com.intellij.openapi.editor.impl.DocumentMarkupModel

/** An unproved postcondition leads from the error to the `ensures` clause. */
internal suspend fun Scenario.checkRelatedPlaces() {
    val editor = open("Absolute.dfy")
    val document = editor.document
    val original = document.text
    val link = Regex("""<a href="(#navigation/[^"]+)">Absolute\.dfy:2</a>""")
    fun target() = DocumentMarkupModel.forDocument(document, project, true).allHighlighters
        .firstNotNullOfOrNull { HighlightInfo.fromRangeHighlighter(it)?.toolTip?.let(link::find) }
        ?.groupValues?.get(1)
    try {
        edit { document.setText("method Next(x: int) returns (y: int)\n  ensures y > x\n{\n  y := x;\n}\n") }
        await("link to the postcondition") { target() != null }
        editor.caretModel.moveToOffset(0)
        check(TooltipLinkHandlerEP.handleLink(checkNotNull(target()), editor)) { "Nobody handled ${target()}" }
        await("caret on the postcondition") { editor.caretModel.logicalPosition.line == 1 }
    } finally {
        edit { document.setText(original) }
    }
}
