package com.github.shuryak.dafny.execution

import com.github.shuryak.dafny.DafnyCommand
import com.github.shuryak.dafny.editor.CoverageHighlights
import com.github.shuryak.dafny.editor.readCoverage
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessListener
import com.intellij.notification.Notification
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.extension
import kotlin.io.path.readText

/** Where Dafny writes the report of a command. */
private val REPORT = Key.create<Path>("dafny.coverage")
private const val TARGET = "--target"

/** Asks for a report in a temporary directory, which also takes the compiled tests. */
internal fun GeneralCommandLine.reportCoverage(command: DafnyCommand) {
    val directory = Files.createTempDirectory("dafny-coverage")
    putUserData(REPORT, directory)
    if (command == DafnyCommand.TEST_COVERAGE) {
        addParameters("--coverage-report:${directory.resolve("report")}", "--output:${directory.resolve("tests")}")
    } else addParameter("--verification-coverage-report:${directory.resolve("report")}")
}

/** Only the C# backend of Dafny measures coverage. The program also keeps its own output directory. */
internal fun coverageArguments(arguments: List<String>): List<String> {
    val replaced = setOf(TARGET, "-t", "--output", "-o")
    val result = mutableListOf<String>()
    var skipValue = false
    for (argument in arguments) {
        val isReplaced = argument.substringBefore(':').substringBefore('=') in replaced
        if (!isReplaced && !(skipValue && !argument.startsWith('-'))) result += argument
        skipValue = argument in replaced
    }
    return result + "$TARGET:cs"
}

/** Shows the report when the command ends. */
internal class CoverageListener(
    private val project: Project, private val command: DafnyCommand, line: GeneralCommandLine,
) : ProcessListener {
    private val directory = checkNotNull(line.getUserData(REPORT))
    private val started = System.currentTimeMillis()

    override fun processTerminated(event: ProcessEvent) {
        ApplicationManager.getApplication().executeOnPooledThread { finish(event.exitCode) }
    }

    @OptIn(ExperimentalPathApi::class)
    private fun finish(exitCode: Int) {
        val reports = try {
            Files.walk(directory).use { paths -> paths.filter { it.extension == "html" }.toList() }
                .mapNotNull { readCoverage(it.readText(), command == DafnyCommand.TEST_COVERAGE) }
        } finally {
            directory.deleteRecursively()
        }
        if (project.isDisposed) return
        if (reports.isNotEmpty()) project.service<CoverageHighlights>().show(reports, started)
        // Other errors are already in the Run window.
        else if (command == DafnyCommand.TEST_COVERAGE && exitCode == FAILED_TESTS) Notification(
            "Dafny", "No coverage", "Dafny reports coverage only when every test passes.", NotificationType.INFORMATION,
        ).notify(project)
    }

    private companion object {
        const val FAILED_TESTS = 3
    }
}
