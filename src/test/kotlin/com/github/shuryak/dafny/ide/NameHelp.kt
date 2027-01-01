package com.github.shuryak.dafny.ide

import com.github.shuryak.dafny.names.Signature
import com.intellij.codeInsight.hint.ParameterInfoControllerBase
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.colors.EditorColors

private fun Editor.occurrences() = markupModel.allHighlighters
    .filter { it.textAttributesKey == EditorColors.IDENTIFIER_UNDER_CARET_ATTRIBUTES }
    .map { it.startOffset }.distinct().sorted()

/** What the IDE shows about the name at the caret in a file that Dafny can't resolve. */
internal suspend fun Scenario.checkNameHelp() {
    val editor = open("names/Rules.dfy")
    val text = editor.document.text
    fun all(word: String) = Regex("\\b$word\\b").findAll(text).map { it.range.first }.toList()

    editor.caretModel.moveToOffset(text.indexOf("fact:") + 1)
    await("uses of a parameter") { editor.occurrences() == all("fact") }
    editor.caretModel.moveToOffset(text.indexOf("Fact>") + 1)
    await("uses of a type from another file") { editor.occurrences() == all("Fact") }
    snapshot("occurrences")

    editor.caretModel.moveToOffset(text.indexOf("seen + "))
    perform("ParameterInfo", editor)
    await("parameters of a function") {
        val hint = ParameterInfoControllerBase.findControllerAtOffset(editor, text.indexOf("(steps["))
        hint?.isHintShown(true) == true &&
            (hint.objects.single() as Signature).parameters == listOf("steps: seq<Fact>", "seen: set<Fact>")
    }
    snapshot("parameter-info")
}
