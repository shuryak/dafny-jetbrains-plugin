package com.github.shuryak.dafny

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.VirtualFile

/** Works on the selected Dafny file of a trusted project. */
internal abstract class DafnyAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    private fun target(event: AnActionEvent) = event.getData(CommonDataKeys.VIRTUAL_FILE)?.takeIf {
        it.isValid && it.isInLocalFileSystem && !it.isDirectory && isDafnyFile(it.name)
    }

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project != null && target(e) != null
    }

    final override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val file = target(e) ?: return
        if (!TrustedProjects.isProjectTrusted(project)) {
            Messages.showWarningDialog(project, "Trust this project before starting Dafny.", "Dafny")
            return
        }
        perform(e, project, file)
    }

    protected abstract fun perform(event: AnActionEvent, project: Project, file: VirtualFile)
}
