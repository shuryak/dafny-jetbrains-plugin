package com.github.shuryak.dafny.ide

import com.github.shuryak.dafny.lsp.Verification
import com.github.shuryak.dafny.names.Signature
import com.intellij.codeInsight.hint.ParameterInfoControllerBase
import com.intellij.ide.util.gotoByName.ContributorsBasedGotoByModel
import com.intellij.ide.util.gotoByName.GotoClassModel2
import com.intellij.ide.util.gotoByName.GotoSymbolModel2
import com.intellij.lang.documentation.DocumentationMarkup
import com.intellij.lang.documentation.ide.IdeDocumentationTargetProvider
import com.intellij.navigation.NavigationItem
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.util.Disposer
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

    suspend fun documentation(editor: Editor, offset: Int): List<String> {
        // Actions of the IDE do this first.
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        return withContext(Dispatchers.Default) { readAction {
            val file = checkNotNull(PsiDocumentManager.getInstance(project).getPsiFile(editor.document))
            IdeDocumentationTargetProvider.getInstance(project).documentationTargets(editor, file, offset)
                .map { it.computeDocumentationHint().orEmpty() }
        } }
    }
    // Dafny may add that it has no information.
    edit { editor.document.insertString(text.length, "const broken := Facts.Weight(\n") }
    try {
        await("syntax error from Dafny") { statusBar() == "Dafny: syntax errors" }
        val use = editor.document.text.lastIndexOf("Weight") + 1
        val weight = documentation(editor, use)
        check("function Weight(fact: Fact): nat" in weight.first()) { "Documentation of Weight: $weight" }
        editor.caretModel.moveToOffset(use)
        perform(IdeActions.ACTION_QUICK_JAVADOC, editor)
        snapshot("documentation")
    } finally {
        edit { editor.document.setText(text) }
    }

    // In a file that Dafny resolves, its own answer is the only one. The file has no project: Dafny sends
    // no results for a file of a project that opens after another one.
    val valid = open("Absolute.dfy")
    valid.awaitProof(0, Verification.VERIFIED)
    val answers = documentation(valid, valid.document.text.indexOf("Absolute") + 1)
    check(answers.size == 1 && DocumentationMarkup.DEFINITION_START !in answers.single()) { "From Dafny: $answers" }
}

/** Every declaration of the project is found once, whether the server knows its file or not. */
internal suspend fun Scenario.checkGoToSymbol() {
    open("Absolute.dfy").awaitProof(0, Verification.VERIFIED)
    suspend fun found(model: ContributorsBasedGotoByModel, name: String) = withContext(Dispatchers.Default) {
        readAction {
            check(name in model.getNames(false)) { "$name isn't offered" }
            model.getElementsByName(name, false, name).map {
                (it as NavigationItem).run { "${presentation?.presentableText} in ${presentation?.locationString}" }
            }
        }
    }
    val disposable = Disposer.newDisposable("Go to Symbol")
    try {
        val symbols = GotoSymbolModel2(project, disposable)
        val classes = GotoClassModel2(project)
        val results = listOf(found(symbols, "Weight"), found(symbols, "Fact"), found(symbols, "Discoverable"),
            found(classes, "Fact"), found(classes, "Rules")).map { it.single() }
        check(results == listOf("Weight in Facts · Facts.dfy", "Fact in Facts · Facts.dfy",
            "Discoverable in Contracts.dfy", "Fact in Facts · Facts.dfy", "Rules in Rules.dfy")) { "Found $results" }
        val offered = withContext(Dispatchers.Default) { readAction { classes.getNames(false) } }
        check("Weight" !in offered) { "Go to Class offers a function" }
    } finally {
        Disposer.dispose(disposable)
    }
}
