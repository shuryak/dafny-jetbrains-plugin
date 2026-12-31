package com.github.shuryak.dafny

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAwareAction

/** The keyboard counterpart of the icon next to a declaration. */
internal class VerifyDeclarationAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.sourceEditor() != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val editor = e.sourceEditor() ?: return
        e.project?.service<DafnyDecorations>()?.verify(editor)
    }
}
