package com.github.shuryak.dafny.ide

import com.github.shuryak.dafny.editor.DafnyColors
import com.github.shuryak.dafny.lsp.Verification
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ex.EditorEx
import org.jetbrains.plugins.textmate.language.syntax.lexer.TextMateElementType
import javax.swing.JMenuItem
import javax.swing.MenuSelectionManager

internal suspend fun Scenario.checkMenusAndGrammar() {
    val menu = actions.getAction("Dafny.Menu") as ActionGroup
    fun entries(editor: Editor): List<String> {
        val popup = actions.createActionPopupMenu(ActionPlaces.EDITOR_POPUP, menu)
        popup.setTargetComponent(editor.contentComponent)
        val component = popup.component
        return try {
            component.show(editor.contentComponent, 10, 10)
            component.components.filterIsInstance<JMenuItem>().filter { it.isVisible && it.isEnabled }.map { it.text }
        } finally {
            MenuSelectionManager.defaultManager().clearSelectedPath()
            component.isVisible = false
        }
    }
    val expected = listOf("VerifyDeclaration", "Verify", "VerifyProject", "Analyze", "Measure", "MeasureAssertions",
        "ProofCoverage", "Build", "BuildCustom", "Run", "Test", "TestCoverage", "Audit",
        "Counterexample", "CopyCounterexample", "ProjectFile", "ManageSdk", "RestartServer").map {
        checkNotNull(actions.getAction("Dafny.$it")) { "Missing Dafny.$it" }.templatePresentation.text
    }
    checkNotNull(actions.getAction("Dafny.NewFile"))
    val plain = open("plain.txt")
    check(entries(plain).none { it in expected }) { "Dafny actions available on plain text" }
    check(plain.proofs().isEmpty())
    val editor = open("Contracts.dfy")
    editor.awaitProof(11, Verification.VERIFIED)
    check(entries(editor) == expected) { "Unexpected Dafny menu for Contracts.dfy" }
    val text = editor.document.text
    fun token(value: String, scope: String) {
        val offset = text.indexOf(value, text.indexOf("ensures feed"))
        val iterator = editor.highlighter.createIterator(offset)
        check(!iterator.atEnd() && iterator.start == offset && iterator.end == offset + value.length) {
            "Invalid range for $value"
        }
        val type = iterator.tokenType as? TextMateElementType
        check(type?.scope?.scopeName?.toString() == "$scope.dafny") { "Unexpected scope for $value: $type" }
    }
    token("<==>", "keyword.control.implication")
    token("30", "constant.numeric")
    token("Fresh", "constant.other.constructor")
    token("prefs", "variable.other.property")
    token("Discoverable", "entity.name.function")
    val fields = (editor as EditorEx).filteredDocumentMarkupModel
    val chain = text.indexOf("p.peer.prefs.hidden", text.indexOf("ensures feed"))
    await("IDE field colors for the nested contract") {
        val spans = fields.allHighlighters.filter {
            it.isValid && it.textAttributesKey == DafnyColors.FIELD
        }.map { it.startOffset until it.endOffset }
        listOf(chain + 2 until chain + 6, chain + 7 until chain + 12, chain + 13 until chain + 19).all { it in spans }
    }
    check(file("Interface.dfyi").fileType.name == "textmate")
    check(file("Contracts.dfy").fileType.name == "textmate")
    // A project file has no proofs of its own to explain.
    val proofs = listOf("VerifyDeclaration", "MeasureAssertions", "Counterexample", "CopyCounterexample")
        .map { actions.getAction("Dafny.$it").templatePresentation.text }
    check(entries(open("run/dfyconfig.toml")) == expected - proofs.toSet())
}
