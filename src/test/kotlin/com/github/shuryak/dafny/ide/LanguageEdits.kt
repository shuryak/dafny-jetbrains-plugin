package com.github.shuryak.dafny.ide

import com.github.shuryak.dafny.lsp.Verification
import com.intellij.codeInsight.daemon.impl.ShowIntentionsPass
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInsight.intention.impl.ShowIntentionActionsHandler
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.actionSystem.TypedAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.psi.PsiDocumentManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal fun Editor.type(text: String) {
    val context = DataManager.getInstance().getDataContext(contentComponent)
    for (letter in text) {
        CommandProcessor.getInstance().executeCommand(project, {
            TypedAction.getInstance().actionPerformed(this, letter, context)
        }, "Type", null)
    }
}

internal suspend fun Scenario.intention(editor: Editor, title: String): IntentionAction {
    val file = checkNotNull(PsiDocumentManager.getInstance(project).getPsiFile(editor.document))
    var titles = emptyList<String>()
    repeat(150) {
        val actions = withContext(Dispatchers.Default) {
            readAction {
                val info = ShowIntentionsPass.getActionsToShow(editor, file)
                (info.errorFixesToShow + info.inspectionFixesToShow + info.intentionsToShow).map { it.action }
            }
        }
        actions.firstOrNull { it.text == title }?.let { return it }
        titles = actions.map { it.text }
        delay(100)
    }
    error("Missing quick fix $title in $titles")
}

internal suspend fun Scenario.checkLanguageEdits() {
    val editor = open("editing/Library.dfy")
    val document = editor.document
    val original = document.text
    val client = checkNotNull(FileDocumentManager.getInstance().getDocument(file("editing/Client.dfy")))
    val caller = client.text
    try {
        editor.awaitProof(0, Verification.VERIFIED)
        editor.awaitProof(6, Verification.FAILED)

        perform(IdeActions.ACTION_EDITOR_REFORMAT, editor)
        await("server formatting") { document.text == original.replace("      var total", "  var total") }

        // The IDE keeps an answer for the caret position, even an empty one given before the check ends.
        editor.awaitProof(6, Verification.FAILED)
        editor.caretModel.moveToOffset(document.text.indexOf("[5]") + 1)
        val fix = intention(editor, "Insert explicit failing assertion")
        val source = checkNotNull(PsiDocumentManager.getInstance(project).getPsiFile(document))
        ShowIntentionActionsHandler.chooseActionAndInvoke(source, editor, fix, fix.text)
        await("assertion from the quick fix") {
            document.text.contains("  assert 0 <= 5 < numbers.Length;\n  numbers[5] := total;")
        }

        // The other file is closed, so the rename has to reach it through the project.
        editor.caretModel.moveToOffset(document.text.indexOf("Increment(1)") + 2)
        perform(IdeActions.ACTION_RENAME, editor)
        await("inline rename") { TemplateManagerImpl.getTemplateState(editor) != null }
        editor.type("Successor")
        perform("NextTemplateVariable", editor)
        await("renamed declaration and calls") {
            document.text.contains("method Successor(") && document.text.contains("Successor(1)") &&
                client.text == caller.replace("Increment", "Successor")
        }

        edit { document.insertString(0, "\n") }
        editor.caretModel.moveToOffset(0)
        editor.type("@")
        await("attribute completion") {
            LookupManager.getActiveLookup(editor)?.items.orEmpty().any { it.lookupString == "AutoContracts" }
        }
        LookupManager.hideActiveLookup(project)
    } catch (failure: IllegalStateException) {
        throw IllegalStateException("Library.dfy was:\n${document.text}\nClient.dfy was:\n${client.text}", failure)
    } finally {
        LookupManager.hideActiveLookup(project)
        edit {
            // Dafny checks the file that changed last and leaves the others stale.
            client.setText(caller)
            document.setText(original)
        }
    }
    editor.awaitProof(6, Verification.FAILED)

    // Dafny renames only inside a project and answers anything else with a stack trace.
    val single = open("Usages.dfy")
    single.caretModel.moveToOffset(single.document.text.indexOf("Increment") + 2)
    check(!isEnabled(IdeActions.ACTION_RENAME, single)) { "Rename is offered without dfyconfig.toml" }
}
