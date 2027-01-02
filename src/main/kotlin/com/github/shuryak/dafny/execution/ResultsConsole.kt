package com.github.shuryak.dafny.execution

import com.github.shuryak.dafny.DafnyCommand
import com.github.shuryak.dafny.DafnyOptions
import com.github.shuryak.dafny.names.parse
import com.intellij.execution.Executor
import com.intellij.execution.Location
import com.intellij.execution.PsiLocation
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.configurations.RunProfile
import com.intellij.execution.process.KillableProcessHandler
import com.intellij.execution.process.ProcessOutputType
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.testframework.TestConsoleProperties
import com.intellij.execution.testframework.sm.SMCustomMessagesParsing
import com.intellij.execution.testframework.sm.SMTestRunnerConnectionUtil
import com.intellij.execution.testframework.sm.ServiceMessageBuilder
import com.intellij.execution.testframework.sm.runner.OutputToGeneralTestEventsConverter
import com.intellij.execution.testframework.sm.runner.SMTRunnerConsoleProperties
import com.intellij.execution.testframework.sm.runner.SMTestLocator
import com.intellij.execution.ui.ConsoleView
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope

private const val FRAMEWORK = "Dafny"
private const val PROTOCOL = "dafny"
/** The name of an assertion starts with its line and column. */
private const val PLACE = "dafny-place"
internal const val PROOF_PROGRESS = "--progress:Batch"

// Shows every proof or test in the standard test tree. An older Dafny cannot report single proofs,
// its command line has no progress option and it keeps the plain console.
internal class ResultsRunState(
    environment: ExecutionEnvironment,
    private val verb: DafnyCommand,
    private val source: () -> VirtualFile?,
    command: (DafnyOptions) -> GeneralCommandLine,
) : DafnyCommandLineState(environment, command) {
    override fun startProcess(): KillableProcessHandler {
        val process = super.startProcess()
        val line = started
        if (line != null && verb.reportsCoverage) {
            process.addProcessListener(CoverageListener(environment.project, verb, line))
        }
        return process
    }

    override fun createConsole(executor: Executor): ConsoleView? {
        val line = started?.takeIf { verb.isTest || PROOF_PROGRESS in it.parametersList.list }
            ?: return super.createConsole(executor)
        val file = source() ?: return super.createConsole(executor)
        val project = environment.project
        val links = DafnyLinkFilter(project, line.workingDirectory)
        val properties = ResultsConsoleProperties(project, environment.runProfile, executor, file, verb)
        properties.addStackTraceFilter(links)
        return SMTestRunnerConnectionUtil.createConsole(properties).apply { addMessageFilter(links) }
    }
}

internal class ResultsConsoleProperties(
    project: Project, profile: RunProfile, executor: Executor, source: VirtualFile, private val verb: DafnyCommand,
) : SMTRunnerConsoleProperties(project, profile, FRAMEWORK, executor), SMCustomMessagesParsing {
    private val locator = DeclarationLocator(source)

    override fun getTestLocator(): SMTestLocator = locator
    override fun createTestEventsConverter(
        name: String,
        properties: TestConsoleProperties,
    ): OutputToGeneralTestEventsConverter =
        ResultsConverter(name, properties, verb, when (verb) {
            DafnyCommand.TEST, DafnyCommand.TEST_COVERAGE -> TestOutput()
            DafnyCommand.MEASURE -> StabilityOutput()
            DafnyCommand.ISOLATE -> AssertionOutput()
            else -> ProofOutput()
        })
}

private class ResultsConverter(
    name: String, properties: TestConsoleProperties, private val verb: DafnyCommand, private val results: ResultReader,
) : OutputToGeneralTestEventsConverter(name, properties) {
    private val pending = StringBuilder()

    override fun process(text: String, outputType: Key<*>) {
        if (!ProcessOutputType.isStdout(outputType)) return super.process(text, outputType)
        // The process handler splits its output anywhere.
        pending.append(text)
        while (true) {
            val end = pending.indexOf("\n") + 1
            if (end == 0) return
            val line = pending.substring(0, end)
            pending.delete(0, end)
            results.accept(line).forEach(::report)
        }
    }

    override fun flushBufferOnProcessTermination(exitCode: Int) {
        if (pending.isNotEmpty()) results.accept(pending.toString()).forEach(::report)
        pending.clear()
        results.end(exitCode).forEach(::report)
        super.flushBufferOnProcessTermination(exitCode)
    }

    private fun report(event: ResultEvent): Unit = when (event) {
        is ResultEvent.Text -> super.process(event.text, ProcessOutputType.STDOUT)
        is ResultEvent.Total -> send(ServiceMessageBuilder("testCount").addAttribute("count", event.count.toString()))
        is ResultEvent.Started -> send(ServiceMessageBuilder.testStarted(event.name).apply {
            val protocol = if (verb == DafnyCommand.ISOLATE) PLACE else PROTOCOL
            if (event.name != SOURCE_CHECK) addAttribute("locationHint", "$protocol://${event.name}")
        })
        is ResultEvent.Finished -> {
            if (event.log.isNotEmpty()) {
                send(ServiceMessageBuilder.testStdOut(event.name).addAttribute("out", event.log))
            }
            event.failure?.let {
                send(ServiceMessageBuilder.testFailed(event.name)
                    .addAttribute("message", event.message ?: failureSummary(it)).addAttribute("details", it))
            }
            send(ServiceMessageBuilder.testFinished(event.name).apply {
                event.millis?.let { addAttribute("duration", it.toString()) }
            })
        }
    }

    private fun send(message: ServiceMessageBuilder) = super.process("$message\n", ProcessOutputType.STDOUT)
}

// The verified file comes first: the same declaration can exist in several unrelated programs.
// It needs no index, so links to its proofs work while the IDE is indexing.
private class DeclarationLocator(private val source: VirtualFile) : SMTestLocator, DumbAware {
    override fun getLocation(
        protocol: String, path: String, project: Project, scope: GlobalSearchScope,
    ): List<Location<*>> {
        if (!source.isValid) return emptyList()
        if (protocol == PLACE) return listOfNotNull(place(project, path))
        if (protocol != PROTOCOL) return emptyList()
        val files = sequence {
            yield(source)
            if (!DumbService.isDumb(project)) yieldAll(FilenameIndex.getAllFilesByExt(project, "dfy")
                .filter { it != source && VfsUtilCore.isAncestor(source.parent, it, true) })
        }
        return listOfNotNull(files.filter { it.extension == "dfy" }.firstNotNullOfOrNull { locate(project, it, path) })
    }

    private fun place(project: Project, name: String): Location<*>? {
        val (line, column) = name.substringBefore(' ').split(':').mapNotNull(String::toIntOrNull)
            .takeIf { it.size == 2 } ?: return null
        val psi = PsiManager.getInstance(project).findFile(source) ?: return null
        return DeclarationLocation(psi, OpenFileDescriptor(project, source, line - 1, column - 1))
    }

    private fun locate(project: Project, file: VirtualFile, name: String): Location<*>? {
        val psi = PsiManager.getInstance(project).findFile(file) ?: return null
        val declaration = parse(file).declarations.firstOrNull { it.qualifiedName == name } ?: return null
        return DeclarationLocation(psi, OpenFileDescriptor(project, file, declaration.start))
    }
}

// TextMate files have no declaration elements to point at.
private class DeclarationLocation(file: PsiFile, private val target: OpenFileDescriptor) :
    PsiLocation<PsiFile>(file.project, file) {
    override fun getOpenFileDescriptor() = target
    override fun getNavigatable() = target
}
