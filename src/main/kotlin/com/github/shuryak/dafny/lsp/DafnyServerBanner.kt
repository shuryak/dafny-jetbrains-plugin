package com.github.shuryak.dafny.lsp

import com.github.shuryak.dafny.isDafnyFile
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.EditorNotificationProvider
import java.util.function.Function
import javax.swing.JComponent

/** The IDE doesn't restart a failed server, and without one the editor silently loses proofs and errors. */
internal class DafnyServerBanner : EditorNotificationProvider {
    override fun collectNotificationData(
        project: Project, file: VirtualFile,
    ): Function<in FileEditor, out JComponent?>? {
        if (!file.isInLocalFileSystem || !isDafnyFile(file.name)) return null
        val failed = dafnyClients(project).mapNotNull { it.descriptor as? DafnyDescriptor }
            .firstOrNull { it.failed } ?: return null
        return Function { editor ->
            EditorNotificationPanel(editor, EditorNotificationPanel.Status.Error).apply {
                text = if (failed.started) "The Dafny language server stopped unexpectedly"
                    else "The Dafny language server could not start"
                createActionLabel("Restart", "Dafny.RestartServer")
                createActionLabel("Dafny settings…", "Dafny.ManageSdk")
            }
        }
    }
}
