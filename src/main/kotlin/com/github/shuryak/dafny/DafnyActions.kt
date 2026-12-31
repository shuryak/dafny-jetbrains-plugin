package com.github.shuryak.dafny

import com.github.shuryak.dafny.execution.DafnyToolProfile
import com.intellij.execution.ExecutionException
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.components.service
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.VirtualFile

internal fun gutterAction(perform: (AnActionEvent) -> Unit): DumbAwareAction =
    object : DumbAwareAction() {
        override fun actionPerformed(e: AnActionEvent) = perform(e)
    }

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

internal class DafnyManageSdkAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project != null &&
            e.getData(CommonDataKeys.VIRTUAL_FILE)?.name?.let(::isDafnyFile) == true
    }

    override fun actionPerformed(e: AnActionEvent) {
        ShowSettingsUtil.getInstance().showSettingsDialog(e.project ?: return, DafnyConfigurable::class.java)
    }
}

internal class RestartDafnyServerAction : DafnyAction() {
    override fun perform(event: AnActionEvent, project: Project, file: VirtualFile) {
        project.messageBus.syncPublisher(DafnyServerControl.TOPIC).restart()
    }
}

internal class VerifyDafnyAction : DafnyCliAction(DafnyCommand.VERIFY, fileOnly = true)
internal class VerifyDafnyProjectAction : DafnyCliAction(DafnyCommand.VERIFY)
internal class AnalyzeDafnyAction : DafnyCliAction(DafnyCommand.ANALYZE)
internal class MeasureDafnyAction : DafnyCliAction(DafnyCommand.MEASURE)
internal class BuildDafnyAction : DafnyCliAction(DafnyCommand.BUILD)
internal class CustomBuildDafnyAction : DafnyCliAction(DafnyCommand.BUILD, custom = true)
internal class RunDafnyAction : DafnyCliAction(DafnyCommand.RUN)
internal class TestDafnyAction : DafnyCliAction(DafnyCommand.TEST)

internal abstract class DafnyCliAction(
    private val command: DafnyCommand,
    private val custom: Boolean = false,
    private val fileOnly: Boolean = false,
) : DafnyAction() {
    override fun perform(event: AnActionEvent, project: Project, file: VirtualFile) {
        val args = if (custom) {
            Messages.showMultilineInputDialog(
                project, "Build options, one argument per line", "Build Dafny with Custom Arguments",
                project.service<DafnySettings>().state.dafnyRunArguments, null, null
            ) ?: return
        } else null

        DafnyToolProfile(file, command, fileOnly, args).launch(project)
    }
}

internal fun DafnyToolProfile.launch(project: Project) {
    try {
        ExecutionEnvironmentBuilder.create(project, DefaultRunExecutor.getRunExecutorInstance(), this).buildAndExecute()
    } catch (error: ExecutionException) {
        Messages.showErrorDialog(project, error.message.orEmpty(), name)
    }
}
