package com.github.shuryak.dafny.wizard

import com.github.shuryak.dafny.DAFNY_CONFIG
import com.github.shuryak.dafny.DafnyAction
import com.github.shuryak.dafny.DafnyBackend
import com.github.shuryak.dafny.DafnyServerControl
import com.github.shuryak.dafny.createDafnyConfig
import com.github.shuryak.dafny.dafnyInput
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.Path

internal class DafnyProjectFileAction : DafnyAction() {
    override fun perform(event: AnActionEvent, project: Project, file: VirtualFile) {
        val source = file.toNioPath()
        val root = project.basePath?.let(Path::of)?.takeIf { source.startsWith(it) } ?: source.parent
        event.coroutineScope.launch(Dispatchers.IO) {
            try {
                val input = dafnyInput(source, root)
                val path = if (input.fileName.toString() == DAFNY_CONFIG) input else root.resolve(DAFNY_CONFIG)
                val fs = LocalFileSystem.getInstance()
                val existing = fs.refreshAndFindFileByNioFile(path)
                if (existing == null) {
                    val target = withContext(Dispatchers.EDT) {
                        if (project.isDisposed) return@withContext null
                        val dialog = CreateConfigDialog(project, path)
                        if (dialog.showAndGet()) dialog.target else null
                    } ?: return@launch
                    createDafnyConfig(path, target)
                }
                val config = existing ?: fs.refreshAndFindFileByNioFile(path)
                    ?: throw IOException("Cannot open $path")
                withContext(Dispatchers.EDT) {
                    if (project.isDisposed || !config.isValid) return@withContext
                    OpenFileDescriptor(project, config).navigate(true)
                    if (existing == null) project.messageBus.syncPublisher(DafnyServerControl.TOPIC).restart()
                }
            } catch (error: IOException) {
                withContext(Dispatchers.EDT) {
                    if (project.isDisposed) return@withContext
                    Messages.showErrorDialog(project, error.message.orEmpty(), "Dafny Project File")
                }
            }
        }
    }
}

private class CreateConfigDialog(project: Project, private val path: Path) : DialogWrapper(project) {
    private val backend = ComboBox(DafnyBackend.entries.toTypedArray())
    val target get() = backend.selectedItem as DafnyBackend

    init {
        backend.selectedItem = DafnyBackend.PYTHON
        title = "Create $DAFNY_CONFIG"
        setOKButtonText("Create")
        init()
    }

    override fun createCenterPanel() = panel {
        row { label(path.toString()) }
        row("Compilation target") { cell(backend).align(AlignX.FILL) }
        row { comment("Includes .dfy files in this directory and its subdirectories, excluding bin, build and out.") }
    }
}
