package com.github.shuryak.dafny.ide

import com.github.shuryak.dafny.lsp.CounterexampleRenderer
import com.github.shuryak.dafny.lsp.Verification
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.ide.CopyPasteManager
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection

private fun Editor.counterexamples(): Map<Int, List<String>> =
    inlayModel.getAfterLineEndElementsInRange(0, document.textLength, CounterexampleRenderer::class.java)
        .groupBy({ document.getLineNumber(it.offset) }, { it.renderer.text })

internal suspend fun Scenario.checkCounterexamples() {
    val editor = open("Usages.dfy")
    editor.awaitProof(14, Verification.FAILED)
    val document = editor.document
    val original = document.text
    check(actions.getAction("Dafny.Counterexample") is ToggleAction)
    check(editor.counterexamples().isEmpty())
    val clipboard = CopyPasteManager.getInstance()
    val expected = mapOf(16 to listOf("value == 3"))
    try {
        // Copying works without showing anything and never edits the source.
        clipboard.setContents(StringSelection("untouched"))
        editor.caretModel.moveToOffset(document.getLineStartOffset(16))
        perform("Dafny.CopyCounterexample", editor)
        await("copied assumption") { clipboard.getContents<String>(DataFlavor.stringFlavor) == "assume 3 == value;" }
        check(editor.counterexamples().isEmpty() && document.text == original)

        perform("Dafny.Counterexample", editor)
        await("counterexample next to the call") { editor.counterexamples() == expected }
        snapshot("counterexample")
        val inlay = editor.inlayModel.getAfterLineEndElementsInRange(
            0, document.textLength, CounterexampleRenderer::class.java
        ).single()
        check(inlay.widthInPixels > 20 && checkNotNull(inlay.bounds).height == editor.lineHeight)
        editor.contentComponent.paintImmediately(editor.contentComponent.visibleRect)

        val split = EditorFactory.getInstance().createEditor(document, project, file("Usages.dfy"), false,
            EditorKind.MAIN_EDITOR)
        try {
            check(split.counterexamples() == expected) { "Split editor misses the counterexample" }
        } finally {
            EditorFactory.getInstance().releaseEditor(split)
        }
        check(editor.counterexamples() == expected) { "Closing a split removed the counterexample" }

        // Values for an older text must disappear at once and return after the next failure.
        edit { document.insertString(0, "// moved\n") }
        await("obsolete values removed") { editor.counterexamples()[16] == null }
        await("values follow the edited code", 60) { editor.counterexamples() == mapOf(17 to listOf("value == 3")) }
        edit { document.setText(original.replace("== 4;", "== 3;")) }
        editor.awaitProof(14, Verification.VERIFIED)
        check(editor.counterexamples().isEmpty()) { "A verified file still shows ${editor.counterexamples()}" }
        edit { document.setText(original) }
        await("values return with the failure", 60) { editor.counterexamples() == expected }

        perform("Dafny.Counterexample", editor)
        check(editor.counterexamples().isEmpty())
        edit { document.insertString(document.textLength, "\n// hidden\n") }
        editor.awaitProof(14, Verification.FAILED)
        check(editor.counterexamples().isEmpty()) { "Counterexamples returned after being hidden" }
    } finally {
        if (document.text != original) edit { document.setText(original) }
    }
}
