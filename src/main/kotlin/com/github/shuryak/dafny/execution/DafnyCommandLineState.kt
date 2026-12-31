package com.github.shuryak.dafny.execution

import com.github.shuryak.dafny.*
import com.github.shuryak.dafny.sdk.DafnyInstallation
import com.github.shuryak.dafny.sdk.DafnySdks
import com.intellij.execution.ExecutionException
import com.intellij.execution.Executor
import com.intellij.execution.configurations.CommandLineState
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.configurations.RunProfile
import com.intellij.execution.process.KillableProcessHandler
import com.intellij.execution.process.ProcessTerminatedListener
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.ui.ConsoleView
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.nio.file.Path

// Use the default Run executor for both temporary menu commands and saved configurations.
// It coordinates saves, pending VFS writes, console attachment and reruns.
internal open class DafnyCommandLineState(
    environment: ExecutionEnvironment,
    private val command: (DafnyOptions) -> GeneralCommandLine,
) : CommandLineState(environment) {
    @Volatile protected var started: GeneralCommandLine? = null
        private set

    override fun createConsole(executor: Executor): ConsoleView? {
        addConsoleFilters(DafnyLinkFilter(environment.project, started?.workingDirectory))
        return super.createConsole(executor)
    }

    override fun startProcess(): KillableProcessHandler {
        val project = environment.project
        if (!TrustedProjects.isProjectTrusted(project)) {
            throw ExecutionException("Trust the project before running Dafny.")
        }

        fun start(): KillableProcessHandler {
            val line = command(DafnySdks.options(project))
            started = line
            return KillableProcessHandler(line).also { ProcessTerminatedListener.attach(it) }
        }
        if (!ApplicationManager.getApplication().isDispatchThread) return start()

        // Only the launch runs under progress. The process belongs to the Run window.
        var process: KillableProcessHandler? = null
        try {
            return runWithModalProgressBlocking(ModalTaskOwner.project(project), "Starting Dafny") {
                withContext(Dispatchers.IO) {
                    ensureActive()
                    start().also { process = it }
                }
            }.also { process = null }
        } finally {
            process?.destroyProcess()
        }
    }
}

internal class DafnyToolProfile(
    private val file: VirtualFile,
    private val command: DafnyCommand,
    private val fileOnly: Boolean,
    private val arguments: String?,
) : RunProfile {
    override fun getName() = "Dafny ${command.verb} — ${file.name}"
    override fun getIcon() = dafnyFileIcon

    override fun getState(executor: Executor, environment: ExecutionEnvironment): DafnyCommandLineState {
        val root = environment.project.basePath?.let(Path::of)
        val prepare = { toolchain: DafnyOptions -> commandLine(toolchain, root) }
        return when (command) {
            DafnyCommand.VERIFY, DafnyCommand.TEST, DafnyCommand.MEASURE ->
                ResultsRunState(environment, command, { file }, prepare)
            else -> DafnyCommandLineState(environment, prepare)
        }
    }

    fun commandLine(toolchain: DafnyOptions, root: Path?): GeneralCommandLine {
        val source = runReadActionBlocking {
            if (!file.isValid || FileDocumentManager.getInstance().isFileModified(file)) {
                throw ExecutionException("Could not save the selected file.")
            }
            file.toNioPath()
        }
        val input = if (fileOnly) source else dafnyInput(source, root)
        val verifying = command == DafnyCommand.VERIFY
        if (verifying && !fileOnly && input.fileName.toString() != DAFNY_CONFIG) {
            throw ExecutionException("No Dafny project file. Use Tools → Dafny → Open or Create dfyconfig.toml.")
        }
        val options = arguments?.let { toolchain.copy(dafnyRunArguments = it) } ?: toolchain
        val line = GeneralCommandLine(options.command(command, input.toString()))
            .withWorkingDirectory(root ?: source.parent)
            .withCharset(Charsets.UTF_8)
        if (verifying && DafnyInstallation.reportsProofs(options)) {
            line.addParameter(PROOF_PROGRESS)
            // The findings are advice and must not fail a verified program.
            if (options.analyzeProofs) line.addParameters(options.analysisFlags + "--allow-warnings")
        }
        if (command == DafnyCommand.MEASURE) {
            if (!DafnyInstallation.reportsProofs(options)) {
                throw ExecutionException("Measuring proof stability needs Dafny 4.10 or later.")
            }
            line.addParameters("--mutations:$STABILITY_RUNS", PROOF_PROGRESS)
            positionFilter(source, input)?.let(line::addParameter)
        }
        return if (verifying || command == DafnyCommand.MEASURE || command == DafnyCommand.BUILD) line.useVerifierLocale() else line
    }
}

/** Keeps the options and includes of the project but measures only [source]. Dafny matches the end of a path. */
internal fun positionFilter(source: Path, input: Path): String? =
    if (source == input) null
    else "--filter-position:/" + input.parent.relativize(source).joinToString("/")
