package com.github.shuryak.dafny.ide

import com.intellij.openapi.actionSystem.IdeActions

internal suspend fun Scenario.checkStructure() {
    val editor = open("Absolute.dfy")
    val text = editor.document.text
    val bodies = Regex("\\{[^}]*}").findAll(text).map { it.value }.toList()
    fun folded() = editor.foldingModel.allFoldRegions.map { text.substring(it.startOffset, it.endOffset) }
    await("foldable bodies") { folded() == bodies }
    perform("CollapseAllRegions", editor)
    await("folded bodies") { editor.foldingModel.allFoldRegions.none { it.isExpanded } }
    snapshot("folding")
    perform("ExpandAllRegions", editor)
    await("expanded bodies") { editor.foldingModel.allFoldRegions.all { it.isExpanded } }

    editor.caretModel.moveToOffset(text.indexOf("-3") + 1)
    val steps = mutableListOf<String>()
    while (steps.lastOrNull() != text && steps.size < 20) {
        perform(IdeActions.ACTION_EDITOR_SELECT_WORD_AT_CARET, editor)
        steps += editor.selectionModel.selectedText.orEmpty()
    }
    val method = text.substring(text.indexOf("method Check")).trimEnd()
    val expected = listOf("-3", "(-3)", "assert Absolute(-3) == 3;", bodies.last(), method, text)
    check(steps.filter { it in expected } == expected) { "Extend Selection went through $steps" }
    editor.selectionModel.removeSelection()
}
