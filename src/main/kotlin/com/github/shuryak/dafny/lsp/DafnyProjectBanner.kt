package com.github.shuryak.dafny.lsp

import com.github.shuryak.dafny.DAFNY_CONFIG
import com.github.shuryak.dafny.dafnyInput
import com.github.shuryak.dafny.isDafnySource
import com.github.shuryak.dafny.names.missingModules
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.EditorNotificationProvider
import com.intellij.ui.EditorNotifications
import java.util.function.Function
import javax.swing.JComponent

private const val HIDDEN = "dafny.project.file.banner.hidden"

/** Explains why Dafny can't resolve modules from other files, and offers the project file that fixes it. */
internal class DafnyProjectBanner : EditorNotificationProvider {
    override fun collectNotificationData(
        project: Project, file: VirtualFile,
    ): Function<in FileEditor, out JComponent?>? {
        if (!file.isDafnySource || !file.isInLocalFileSystem) return null
        if (PropertiesComponent.getInstance(project).getBoolean(HIDDEN)) return null
        // The IDE can be late to notice a new or deleted project file, while the server reads the disk.
        val path = file.toNioPath()
        if (dafnyInput(path) != path) return null
        val modules = missingModules(project, file)
        if (modules.isEmpty()) return null
        return Function { editor ->
            EditorNotificationPanel(editor, EditorNotificationPanel.Status.Warning).apply {
                text = message(modules)
                createActionLabel("Create $DAFNY_CONFIG…", "Dafny.ProjectFile")
                createActionLabel("Don't show again") {
                    PropertiesComponent.getInstance(project).setValue(HIDDEN, true)
                    EditorNotifications.getInstance(project).updateAllNotifications()
                }
            }
        }
    }

    private fun message(modules: List<String>): String {
        val names = modules.take(3).joinToString() + if (modules.size > 3) "…" else ""
        return "Dafny can't see $names in other files without a $DAFNY_CONFIG"
    }
}
