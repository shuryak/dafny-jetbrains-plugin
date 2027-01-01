package com.github.shuryak.dafny.ide

import com.github.shuryak.dafny.execution.DafnyToolProfile
import com.github.shuryak.dafny.lsp.Verification
import com.intellij.execution.ExecutionListener
import com.intellij.execution.ExecutionManager
import com.intellij.execution.configurations.RunProfile
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.testframework.TestConsoleProperties
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.execution.testframework.sm.runner.ui.SMTRunnerConsoleView
import com.intellij.execution.testframework.sm.runner.ui.SMTestRunnerResultsForm
import com.intellij.execution.ui.RunContentManager
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.project.DumbModeTask
import com.intellij.openapi.project.DumbService
import com.intellij.util.ui.tree.TreeUtil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

internal suspend fun Scenario.execute(
    description: String,
    matches: (RunProfile) -> Boolean,
    launch: suspend () -> Unit,
): Int = withTimeoutOrNull(90_000) {
    val finished = CompletableDeferred<Int>()
    project.messageBus.connect(this).subscribe(ExecutionManager.EXECUTION_TOPIC, object : ExecutionListener {
        override fun processTerminated(
            executorId: String, env: ExecutionEnvironment, handler: ProcessHandler, exitCode: Int,
        ) {
            if (matches(env.runProfile)) finished.complete(exitCode)
        }
    })
    launch()
    finished.await()
} ?: error("Timed out waiting for process termination of $description")

internal fun Scenario.proofConsole() = checkNotNull(
    RunContentManager.getInstance(project).selectedContent?.executionConsole as? SMTRunnerConsoleView
) { "Verification did not open a test tree" }

internal suspend fun Scenario.proofTree(): SMTestProxy {
    val root = proofConsole().resultsViewer.testsRootNode as SMTestProxy
    await("finished proof tree") { root.isFinal && root.allTests.any { it.isLeaf && it !== root } }
    return root
}

internal suspend fun Scenario.openResult(test: SMTestProxy) {
    val console = proofConsole()
    TestConsoleProperties.HIDE_PASSED_TESTS.set(console.properties, false)
    val tree = checkNotNull((console.resultsViewer as SMTestRunnerResultsForm).treeView)
    await("${test.name} in the test tree") {
        tree.selectionPath = TreeUtil.treePathTraverser(tree).firstOrNull { tree.getSelectedTest(it) === test }
        tree.isShowing && tree.selectionPath?.let(tree::getPathBounds) != null
    }
    tree.scrollPathToVisible(tree.selectionPath)
    tree.doubleClick(checkNotNull(tree.getPathBounds(tree.selectionPath)))
}

private suspend fun Scenario.whileIndexing(block: suspend () -> Unit) {
    val finished = CountDownLatch(1)
    DumbService.getInstance(project).queueTask(object : DumbModeTask() {
        override fun performInDumbMode(indicator: ProgressIndicator) {
            finished.await(30, TimeUnit.SECONDS)
        }
    })
    try {
        await("indexing") { DumbService.isDumb(project) }
        block()
    } finally {
        finished.countDown()
    }
}

internal suspend fun Scenario.checkToolCommands() {
    val editor = open("run/Hello.dfy")
    val source = file("run/Hello.dfy")
    val config = file("run/dfyconfig.toml")
    val before = withContext(Dispatchers.IO) { config.toNioPath().readText() }
    suspend fun command(action: String, verb: String, expected: Int = 0) {
        val code = execute(action, { it is DafnyToolProfile && it.name == "Dafny $verb — Hello.dfy" }) {
            perform("Dafny.$action", editor)
        }
        check(code == expected) { "Dafny.$action exited with $code, expected $expected" }
        check(!FileDocumentManager.getInstance().isFileModified(source))
        val text = editor.document.text
        check(withContext(Dispatchers.IO) { source.toNioPath().readText() } == text)
    }
    val original = editor.document.text
    try {
        edit { editor.document.insertString(original.indexOf("print"), "assert false; ") }
        check(FileDocumentManager.getInstance().isFileModified(source))
        command("VerifyProject", "verify", expected = 4)
        val failed = proofTree().allTests.single { it.isLeaf && it.isDefect }
        check(failed.name == "Main" && failed.errorMessage.orEmpty().contains("assertion might not hold")) {
            "Unexpected failure ${failed.name}: ${failed.errorMessage}"
        }
        // A failure opens the assertion rather than the declaration.
        val assertion = editor.document.text.indexOf("assert false")
        editor.caretModel.moveToOffset(0)
        openResult(failed)
        await("failing assertion") { editor.caretModel.offset == assertion }
        snapshot("proof-failed")
    } finally {
        edit { editor.document.setText(original) }
    }
    command("Verify", "verify")
    val proofs = proofTree().allTests.filter { it.isLeaf }
    check(proofs.map { it.name }.toSet() == setOf("Main", "CheckAnswer")) { "Proofs: ${proofs.map { it.name }}" }
    check(proofs.all { it.isPassed && it.duration != null })
    val proof = proofs.single { it.name == "CheckAnswer" }
    whileIndexing {
        openResult(proof)
        await("declaration of CheckAnswer") { editor.caretModel.offset == original.indexOf("CheckAnswer") }
    }
    snapshot("proof-verified")
    command("VerifyProject", "verify")
    command("Measure", "measure-complexity")
    val measured = proofTree().allTests.filter { it.isLeaf }
    check(measured.map { it.name }.toSet() == setOf("Main", "CheckAnswer") && measured.all { it.isPassed }) {
        "Measured: ${measured.map { it.name }}"
    }
    snapshot("proof-stability")
    command("Build", "build")
    check(withContext(Dispatchers.IO) { Path.of(root, "bin/run-py/__main__.py").isRegularFile() })
    command("Run", "run")
    command("Test", "test")
    check(proofTree().allTests.single { it.isLeaf }.let { it.name == "CheckAnswer" && it.isPassed })
    perform("Dafny.ProjectFile", editor)
    await("nearest dfyconfig.toml") {
        manager.selectedEditor?.file == config && focus === manager.selectedTextEditor?.contentComponent
    }
    check(withContext(Dispatchers.IO) { config.toNioPath().readText() } == before)
}
