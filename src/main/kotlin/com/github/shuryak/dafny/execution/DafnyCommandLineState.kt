package com.github.shuryak.dafny.execution

import com.github.shuryak.dafny.DAFNY_CONFIG
import com.github.shuryak.dafny.DafnyCommand
import com.github.shuryak.dafny.DafnyOptions
import com.github.shuryak.dafny.argumentLines
import com.github.shuryak.dafny.command
import com.github.shuryak.dafny.dafnyFileIcon
import com.github.shuryak.dafny.dafnyInput
import com.github.shuryak.dafny.names.parse
import com.github.shuryak.dafny.sdk.DafnyInstallation
import com.github.shuryak.dafny.sdk.DafnySdks
import com.github.shuryak.dafny.useVerifierLocale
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
import com.intellij.openapi.fileEditor.impl.LoadTextUtil
import com.intellij.openapi.util.text.StringUtil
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
    /** Replaces the build and run arguments from the settings. */
    private val custom: List<String>? = null,
    /** Qualified name of the only declaration to prove. */
    private val declaration: String? = null,
) : RunProfile {
    override fun getName() = "Dafny ${command.label} — ${declaration ?: file.name}"
    override fun getIcon() = dafnyFileIcon

    override fun getState(executor: Executor, environment: ExecutionEnvironment): DafnyCommandLineState {
        val root = environment.project.basePath?.let(Path::of)
        val prepare = { toolchain: DafnyOptions -> commandLine(toolchain, root) }
        return when (command) {
            DafnyCommand.AUDIT, DafnyCommand.BUILD, DafnyCommand.RUN -> DafnyCommandLineState(environment, prepare)
            else -> ResultsRunState(environment, command, { file }, prepare)
        }
    }

    fun commandLine(toolchain: DafnyOptions, root: Path?): GeneralCommandLine {
        val source = runReadActionBlocking {
            if (!file.isValid || FileDocumentManager.getInstance().isFileModified(file)) {
                throw ExecutionException("Could not save the selected file.")
            }
            file.toNioPath()
        }
        val input = if (fileOnly) source else dafnyInput(source)
        if (command == DafnyCommand.VERIFY && !fileOnly && input.fileName.toString() != DAFNY_CONFIG) {
            throw ExecutionException("No Dafny project file. Use Tools → Dafny → Open or Create dfyconfig.toml.")
        }
        val arguments = custom ?: argumentLines(toolchain.dafnyRunArguments)
        val flags = if (command == DafnyCommand.TEST_COVERAGE) coverageArguments(arguments) else arguments
        val line = GeneralCommandLine(toolchain.command(command, input.toString(), flags))
            .withWorkingDirectory(root ?: source.parent)
            .withCharset(Charsets.UTF_8)
        // These look only at the selected file or at one declaration in it.
        val focused = command in setOf(DafnyCommand.ANALYZE, DafnyCommand.MEASURE, DafnyCommand.ISOLATE)
        val recent = focused || command == DafnyCommand.PROOF_COVERAGE
        val proving = recent || command == DafnyCommand.VERIFY
        if (proving && DafnyInstallation.reportsProofs(toolchain)) line.addParameter(PROOF_PROGRESS)
        else if (recent) throw ExecutionException("This command needs Dafny 4.10 or later.")
        if (command == DafnyCommand.MEASURE) line.addParameter("--mutations:$STABILITY_RUNS")
        if (focused) positionFilter(source, input, declaration?.let(::lineOf))?.let(line::addParameter)
        if (command.reportsCoverage) line.reportCoverage(command)
        return if (proving || command == DafnyCommand.BUILD) line.useVerifierLocale() else line
    }

    /** One-based, and up to date when the command runs again after an edit. */
    private fun lineOf(declaration: String): Int = runReadActionBlocking {
        val symbol = parse(file).declarations.firstOrNull { it.qualifiedName == declaration }
            ?: throw ExecutionException("$declaration is no longer in ${file.name}.")
        StringUtil.offsetToLineNumber(LoadTextUtil.loadText(file), symbol.start) + 1
    }
}

/** Keeps the options and includes of the project but proves only [source]. Dafny matches the end of a path. */
internal fun positionFilter(source: Path, input: Path, line: Int? = null): String? =
    if (source == input && line == null) null
    else "--filter-position:/" + input.parent.relativize(source).joinToString("/") + line?.let { ":$it" }.orEmpty()
