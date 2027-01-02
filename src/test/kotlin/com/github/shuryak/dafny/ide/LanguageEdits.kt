package com.github.shuryak.dafny.ide

import com.github.shuryak.dafny.lsp.Verification
import com.intellij.codeInsight.daemon.impl.ShowIntentionsPass
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInsight.intention.impl.ShowIntentionActionsHandler
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.command.impl.StartMarkAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.actionSystem.TypedAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.psi.PsiDocumentManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Window
import javax.swing.JDialog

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
}

private suspend fun Scenario.renameAt(editor: Editor, name: String, newName: String) {
    editor.caretModel.moveToOffset(editor.document.text.indexOf(name) + 2)
    perform(IdeActions.ACTION_RENAME, editor)
    await("inline rename") { TemplateManagerImpl.getTemplateState(editor) != null }
    editor.type(newName)
    perform("NextTemplateVariable", editor)
    await("end of the rename") {
        TemplateManagerImpl.getTemplateState(editor) == null && StartMarkAction.canStart(editor) == null
    }
}

/** Undoes the last step of the current editor and agrees to change several files. */
private suspend fun Scenario.undo() = coroutineScope {
    // The dialog keeps this coroutine busy until it closes.
    val answer = launch(ModalityState.any().asContextElement()) {
        while (true) {
            Window.getWindows().filterIsInstance<JDialog>().firstOrNull { it.isShowing && it.isModal }
                ?.rootPane?.defaultButton?.doClick(0)
            delay(100)
        }
    }
    try {
        UndoManager.getInstance(project).undo(checkNotNull(manager.selectedEditor))
    } finally {
        answer.cancel()
    }
}

/** Dafny renames only inside a project and answers anything else with a stack trace. */
internal suspend fun Scenario.checkRenameWithoutProject() {
    val caller = checkNotNull(FileDocumentManager.getInstance().getDocument(file("rename/Shelf.dfy")))
    val calls = caller.text
    val editor = open("rename/Scale.dfy")
    val document = editor.document
    val original = document.text
    val changed = original.replace("Burden", "Mass")
    try {
        renameAt(editor, "Burden", "Mass")
        await("new name in both files") {
            document.text == changed && caller.text == calls.replaceFirst("Burden", "Mass")
        }
        undo()
        check(document.text == original && caller.text == calls) { "Undo left:\n${document.text}\n${caller.text}" }
        renameAt(editor, "Burden", "Mass")

        renameAt(editor, "Mass", "Doubled")
        check(document.text == changed) { "A taken name was accepted:\n${document.text}" }

        editor.caretModel.moveToOffset(document.text.indexOf("Mass"))
        perform(IdeActions.ACTION_RENAME, editor)
        await("second rename") { TemplateManagerImpl.getTemplateState(editor) != null }
        editor.type("Half")
        perform(IdeActions.ACTION_EDITOR_ESCAPE, editor)
        await("cancelled rename") { document.text == changed }
    } finally {
        edit {
            caller.setText(calls)
            document.setText(original)
        }
    }
}
