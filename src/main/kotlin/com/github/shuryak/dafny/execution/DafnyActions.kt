package com.github.shuryak.dafny.execution

import com.github.shuryak.dafny.DafnyAction
import com.github.shuryak.dafny.DafnyCommand
import com.github.shuryak.dafny.DafnySettings
import com.github.shuryak.dafny.argumentLines
import com.intellij.execution.ExecutionException
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.VirtualFile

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
        DafnyToolProfile(file, command, fileOnly, args?.let(::argumentLines)).launch(project)
    }
}

internal fun DafnyToolProfile.launch(project: Project) {
    try {
        ExecutionEnvironmentBuilder.create(project, DefaultRunExecutor.getRunExecutorInstance(), this).buildAndExecute()
    } catch (error: ExecutionException) {
        Messages.showErrorDialog(project, error.message.orEmpty(), name)
    }
}
