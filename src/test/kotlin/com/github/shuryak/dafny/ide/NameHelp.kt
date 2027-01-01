package com.github.shuryak.dafny.ide

import com.github.shuryak.dafny.lsp.Verification
import com.github.shuryak.dafny.names.Signature
import com.intellij.codeInsight.hint.ParameterInfoControllerBase
import com.intellij.lang.documentation.DocumentationMarkup
import com.intellij.lang.documentation.ide.IdeDocumentationTargetProvider
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.psi.PsiDocumentManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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

    suspend fun documentation(editor: Editor, offset: Int) = withContext(Dispatchers.Default) {
        readAction {
            val file = checkNotNull(PsiDocumentManager.getInstance(project).getPsiFile(editor.document))
            IdeDocumentationTargetProvider.getInstance(project).documentationTargets(editor, file, offset)
                .map { it.computeDocumentationHint().orEmpty() }
        }
    }
    val weight = documentation(editor, text.indexOf("Weight(") + 1)
    check("function Weight(fact: Fact): nat" in weight.single()) { "Documentation of Weight: $weight" }
    editor.caretModel.moveToOffset(text.indexOf("Weight(") + 1)
    perform(IdeActions.ACTION_QUICK_JAVADOC, editor)
    snapshot("documentation")

    // In a file that Dafny resolves, its own answer is the only one.
    val facts = open("names/Facts.dfy")
    facts.awaitProof(3, Verification.VERIFIED)
    val answers = documentation(facts, facts.document.text.indexOf("Weight") + 1)
    check(answers.size == 1 && DocumentationMarkup.DEFINITION_START !in answers.single()) { "From Dafny: $answers" }
}
