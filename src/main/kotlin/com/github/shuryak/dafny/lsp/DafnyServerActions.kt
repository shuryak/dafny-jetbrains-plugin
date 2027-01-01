package com.github.shuryak.dafny.lsp

import com.github.shuryak.dafny.DafnyAction
import com.github.shuryak.dafny.DafnyServerControl
import com.github.shuryak.dafny.isDafnySource
import com.intellij.codeInsight.hint.HintManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile

/** Works on the caret in a Dafny source. */
internal abstract class DafnyEditorAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.sourceEditor() != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        perform(e.sourceEditor() ?: return, e.project?.service<DafnyDecorations>() ?: return)
    }

    protected abstract fun perform(editor: Editor, decorations: DafnyDecorations)
}

/** The keyboard counterpart of the icon next to a declaration. */
internal class VerifyDeclarationAction : DafnyEditorAction() {
    override fun perform(editor: Editor, decorations: DafnyDecorations) {
        val view = decorations.view(editor)?.takeIf { it.resolved }
        if (view != null) view.verify() else editor.information("Dafny has no results for the current text yet")
    }
}

internal class ShowCounterexampleAction : DumbAwareToggleAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        super.update(e)
        e.presentation.isEnabledAndVisible = e.sourceEditor() != null
    }

    override fun isSelected(e: AnActionEvent): Boolean {
        val editor = e.sourceEditor() ?: return false
        val decorations = e.project?.getServiceIfCreated(DafnyDecorations::class.java) ?: return false
        return decorations.counterexamples.isShown(editor.document)
    }

    override fun setSelected(e: AnActionEvent, state: Boolean) {
        val editor = e.sourceEditor() ?: return
        e.project?.service<DafnyDecorations>()?.counterexamples?.toggle(editor, state)
    }
}

internal class CopyCounterexampleAction : DafnyEditorAction() {
    override fun perform(editor: Editor, decorations: DafnyDecorations) = decorations.counterexamples.copy(editor)
}

internal class RestartDafnyServerAction : DafnyAction() {
    override fun perform(event: AnActionEvent, project: Project, file: VirtualFile) {
        project.messageBus.syncPublisher(DafnyServerControl.TOPIC).restart()
    }
}

internal fun AnActionEvent.sourceEditor(): Editor? {
    if (project == null) return null
    val editor = getData(CommonDataKeys.EDITOR) ?: return null
    val file = FileDocumentManager.getInstance().getFile(editor.document) ?: return null
    return editor.takeIf { file.isInLocalFileSystem && file.isDafnySource }
}

internal fun Editor.information(text: String) {
    if (!isDisposed && contentComponent.isShowing) HintManager.getInstance().showInformationHint(this, text)
}
