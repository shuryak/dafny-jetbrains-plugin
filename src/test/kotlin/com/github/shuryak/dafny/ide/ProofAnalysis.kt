package com.github.shuryak.dafny.ide

import com.github.shuryak.dafny.DafnySettings
import com.github.shuryak.dafny.ProofFix
import com.github.shuryak.dafny.Verification
import com.intellij.codeInsight.intention.impl.ShowIntentionActionsHandler
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.impl.DocumentMarkupModel
import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.psi.PsiDocumentManager

private fun Scenario.warnings(editor: Editor) = DocumentMarkupModel.forDocument(editor.document, project, true)
    .allHighlighters.mapNotNull { HighlightInfo.fromRangeHighlighter(it)?.description }

internal suspend fun Scenario.checkProofAnalysis() {
    // Dafny 4.11 often loses the proofs of one file when several verify at once with the analysis on.
    // A short time limit makes the plugin notice it sooner.
    val settings = project.service<DafnySettings>()
    val options = settings.state
    settings.replace(options.copy(verificationTimeLimit = 5))
    val neighbour = open("Usages.dfy")
    val editor = open("analysis/Review.dfy")
    val document = editor.document
    val original = document.text
    suspend fun fix(kind: ProofFix, at: String) {
        editor.caretModel.moveToOffset(document.text.indexOf(at) + 1)
        val action = intention(editor, kind.title)
        val source = checkNotNull(PsiDocumentManager.getInstance(project).getPsiFile(document))
        ShowIntentionActionsHandler.chooseActionAndInvoke(source, editor, action, action.text)
    }
    suspend fun toggle() {
        val before = checkNotNull(client)
        perform("Dafny.AnalyzeProofs", editor)
        await("server after switching the analysis", 60) { client?.let { it !== before } == true }
        editor.awaitProof(5, Verification.VERIFIED)
        neighbour.awaitProof(8, Verification.VERIFIED)
    }
    editor.awaitProof(5, Verification.VERIFIED)
    check(warnings(editor).none { "unnecessary" in it || "contradictory" in it }) { "Analysis is on by default" }
    toggle()
    try {
        await("findings in the editor") {
            warnings(editor).let { all -> all.any { "unnecessary requires" in it } && all.any { "contradictory" in it } }
        }
        snapshot("proof-analysis")
        fix(ProofFix.REMOVE_REQUIRES, "limit > 10")
        await("contract without the unused clause") { document.text == original.replace("  requires limit > 10\n", "") }
        await("only the contradiction left") { warnings(editor).none { "unnecessary requires" in it } }
        editor.awaitProof(12, Verification.VERIFIED)
        fix(ProofFix.EXPECT_CONTRADICTION, "assert x == 5")
        await("marked contradiction") { "assert {:contradiction} x == 5;" in document.text }
        await("no findings") { warnings(editor).none { "contradictory" in it } }
    } finally {
        edit { document.setText(original) }
        settings.replace(settings.state.copy(verificationTimeLimit = options.verificationTimeLimit))
        toggle()
    }
    check(settings.state == options)
}
