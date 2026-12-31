package com.github.shuryak.dafny.execution

import com.github.shuryak.dafny.names.parse
import com.intellij.execution.ProgramRunnerUtil
import com.intellij.execution.RunManager
import com.intellij.execution.configurations.ConfigurationTypeUtil
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.icons.AllIcons
import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile

private val VirtualFile.isProgram get() = isValid && isInLocalFileSystem && extension == "dfy"

/** Puts a run icon next to `Main` and to every test. */
internal class RunAnnotator : Annotator, DumbAware {
    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        val file = (element as? PsiFile)?.virtualFile?.takeIf { it.isProgram } ?: return
        for (method in parse(file).runnableMethods) {
            holder.newSilentAnnotation(HighlightSeverity.INFORMATION)
                .range(TextRange.from(method.offset, method.name.substringAfterLast('.').length))
                .gutterIconRenderer(RunIcon(method.name, method.test)).create()
        }
    }
}

internal data class RunIcon(val method: String, val test: Boolean = false) : GutterIconRenderer(), DumbAware {
    override fun getAlignment() = Alignment.LEFT
    override fun getIcon() = if (test) AllIcons.RunConfigurations.TestState.Run else AllIcons.Actions.Execute
    override fun isNavigateAction() = true
    override fun getTooltipText() = if (test) "Run Dafny test '$method'" else "Run Dafny '$method'"
    override fun getAccessibleName() = tooltipText

    override fun getClickAction() = DumbAwareAction.create { event ->
        val project = event.project ?: return@create
        // The VirtualFile can be moved or renamed without another document edit.
        val editor = event.getData(CommonDataKeys.EDITOR) ?: return@create
        val file = FileDocumentManager.getInstance().getFile(editor.document)?.takeIf { it.isProgram } ?: return@create
        runMethod(project, file.path, method, test)
    }
}

private fun runMethod(project: Project, path: String, method: String, test: Boolean) {
    val manager = RunManager.getInstance(project)
    val type = ConfigurationTypeUtil.findConfigurationType(DafnyConfigurationType::class.java)
    val previous = manager.getConfigurationSettingsList(type).firstOrNull {
        (it.configuration as DafnyRunConfiguration).options.starts(path, method, test)
    }
    val settings = previous ?: manager.createConfiguration(method, type.configurationFactories.single()).also {
        val configuration = it.configuration as DafnyRunConfiguration
        configuration.options.start(path, method, test)
        configuration.setGeneratedName()
        manager.setUniqueNameIfNeeded(it)
        manager.setTemporaryConfiguration(it)
    }
    manager.selectedConfiguration = settings
    ProgramRunnerUtil.executeConfiguration(settings, DefaultRunExecutor.getRunExecutorInstance())
}
