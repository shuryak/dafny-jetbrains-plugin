package com.github.shuryak.dafny.ide

import com.github.shuryak.dafny.editor.DafnyColors
import com.github.shuryak.dafny.execution.DafnyToolProfile
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.util.TextRange

private fun Editor.covered(key: TextAttributesKey) = (this as EditorEx).filteredDocumentMarkupModel.allHighlighters
    .filter { it.isValid && it.textAttributesKey == key }.sortedBy { it.startOffset }
    .map { document.getText(TextRange(it.startOffset, it.endOffset)) }

internal suspend fun Scenario.checkCoverage() {
    val name = "coverage/Discount.dfy"
    val editor = open(name)
    val original = editor.document.text
    suspend fun measure(editor: Editor) {
        val title = "Dafny proof coverage — Discount.dfy"
        val code = execute("proof coverage", { it is DafnyToolProfile && it.name == title }) {
            perform("Dafny.ProofCoverage", editor)
        }
        check(code == 0) { "Coverage exited with $code" }
        await("colors of the coverage") { editor.covered(DafnyColors.NOT_COVERED).isNotEmpty() }
    }
    check(!isEnabled("Dafny.HideCoverage", editor))
    measure(editor)
    check(proofTree().allTests.any { it.isLeaf && it.isPassed }) { "No proofs beside the coverage" }
    val missed = editor.covered(DafnyColors.NOT_COVERED)
    check(missed == listOf("percent < 1000", "note := 1;")) { "Not covered: $missed" }
    check(editor.covered(DafnyColors.COVERED).any { "result :=" in it })
    for (key in listOf(DafnyColors.COVERED, DafnyColors.PARTIALLY_COVERED, DafnyColors.NOT_COVERED)) {
        check(editor.colorsScheme.getAttributes(key)?.backgroundColor != null) { "No color for $key" }
    }
    snapshot("coverage")

    manager.closeFile(file(name))
    val reopened = open(name)
    await("colors in a reopened file") { reopened.covered(DafnyColors.NOT_COVERED) == missed }
    perform("Dafny.HideCoverage", reopened)
    check(reopened.covered(DafnyColors.NOT_COVERED).isEmpty()) { "Coverage is still there" }

    measure(reopened)
    try {
        edit { reopened.document.insertString(0, "// A comment.\n") }
        check(reopened.covered(DafnyColors.NOT_COVERED).isEmpty()) { "An edited file keeps its old coverage" }
        check(!isEnabled("Dafny.HideCoverage", reopened))
    } finally {
        edit { reopened.document.setText(original) }
    }
}
