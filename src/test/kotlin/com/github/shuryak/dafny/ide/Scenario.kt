package com.github.shuryak.dafny.ide

import com.github.shuryak.dafny.execution.RunIcon
import com.github.shuryak.dafny.lsp.DafnyLspProvider
import com.github.shuryak.dafny.lsp.RESULTS_WINDOW
import com.github.shuryak.dafny.lsp.StatusIcon
import com.github.shuryak.dafny.lsp.StripeRenderer
import com.github.shuryak.dafny.lsp.Verification
import com.intellij.ide.DataManager
import com.intellij.ide.GeneralSettings
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.Utils
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.WindowManager
import com.intellij.platform.lsp.api.LspClientManager
import com.intellij.platform.lsp.api.LspServerState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.awt.Component
import java.awt.Desktop
import java.awt.KeyboardFocusManager
import java.awt.Rectangle
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.io.path.isRegularFile

internal val focus get() = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner

internal suspend fun await(description: String, seconds: Int = 30, ready: () -> Boolean) {
    val start = System.nanoTime()
    while (!ready()) {
        check(System.nanoTime() - start < seconds * 1_000_000_000L) {
            "Timed out waiting for $description. Focus owner: $focus"
        }
        delay(50)
    }
}

internal class Scenario(val project: Project, val root: String) {
    val manager = FileEditorManager.getInstance(project)
    val actions = ActionManager.getInstance()
    val windows = ToolWindowManager.getInstance(project)
    val client get() = LspClientManager.getInstance(project).getClients(DafnyLspProvider::class.java)
        .singleOrNull { it.state == LspServerState.Running }

    fun file(name: String) = checkNotNull(LocalFileSystem.getInstance().findFileByPath("$root/$name")) {
        "Missing fixture file $name"
    }

    suspend fun open(name: String): Editor {
        val editor = checkNotNull(manager.openTextEditor(OpenFileDescriptor(project, file(name), 0), true))
        await("selected editor for $name") {
            manager.selectedTextEditor === editor && editor.contentComponent.isShowing
        }
        val window = checkNotNull(SwingUtilities.getWindowAncestor(editor.contentComponent))
        if (!window.isActive && Desktop.isDesktopSupported() &&
            Desktop.getDesktop().isSupported(Desktop.Action.APP_REQUEST_FOREGROUND)) {
            Desktop.getDesktop().requestForeground(true)
        }
        window.toFront()
        editor.contentComponent.requestFocusInWindow()
        await("focus on $name") { focus === editor.contentComponent }
        return editor
    }

    fun edit(block: () -> Unit) {
        WriteCommandAction.writeCommandAction(project).withName("Edit test source").run<RuntimeException> { block() }
    }

    // Set -PideShots to a directory to look at the states that a scenario passes through too fast.
    suspend fun snapshot(name: String, popup: Component? = null) {
        val directory = System.getProperty("dafny.test.shots") ?: return
        delay(700)
        val frame = checkNotNull(WindowManager.getInstance().getFrame(project))
        val image = BufferedImage(frame.width * 2, frame.height * 2, BufferedImage.TYPE_INT_RGB)
        image.createGraphics().apply { scale(2.0, 2.0) }.also { graphics ->
            frame.paint(graphics)
            // A popup lives in its own window.
            popup?.takeIf { it.isShowing }?.let {
                graphics.translate(it.locationOnScreen.x - frame.x, it.locationOnScreen.y - frame.y)
                it.paint(graphics)
            }
        }.dispose()
        ImageIO.write(image, "png", Files.createDirectories(Path.of(directory)).resolve("$name.png").toFile())
    }

    suspend fun perform(id: String, editor: Editor) {
        perform(checkNotNull(actions.getAction(id)) { "Missing action $id" }, editor)
    }

    suspend fun perform(action: AnAction, editor: Editor) {
        await("indexing before $action", 90) { !DumbService.isDumb(project) }
        val result = actions.tryToExecute(action, null, editor.contentComponent, null, true)
        await("action $action") { result.isProcessed }
        check(result.isDone) { "Rejected $action: ${result.error}" }
    }

    suspend fun isEnabled(id: String, editor: Editor): Boolean {
        val action = checkNotNull(actions.getAction(id)) { "Missing action $id" }
        val component = DataManager.getInstance().getDataContext(editor.contentComponent)
        val context = Utils.createAsyncDataContext(component)
        val event = AnActionEvent.createEvent(action, context, null, ActionPlaces.UNKNOWN, ActionUiKind.NONE, null)
        withContext(Dispatchers.Default) { readAction { ActionUtil.updateAction(action, event) } }
        return event.presentation.isEnabled
    }

    suspend fun run() {
        // Someone may be using this computer. Saving and reloading files whenever the window loses
        // or gains focus would race with the edits below and open a File Cache Conflict dialog.
        GeneralSettings.getInstance().apply {
            isSaveOnFrameDeactivation = false
            isSyncOnFrameActivation = false
            isAutoSaveIfInactive = false
        }
        await("project indexing", 90) { !DumbService.isDumb(project) }
        manager.openFiles.forEach(manager::closeFile)
        // Gradle rewrites the fixture on every run, but the sandbox keeps its file cache. Noticing
        // the new timestamps after an edit would open a modal File Cache Conflict dialog.
        VfsUtil.markDirtyAndRefresh(false, true, true, file("."))
        // A recursive refresh can skip files this IDE process has not loaded yet, so name each one.
        val sources = Files.walk(Path.of(root)).use { paths -> paths.filter { it.isRegularFile() }.toList() }
        LocalFileSystem.getInstance().refreshNioFiles(sources, false, false, null)
        scenario("menu, file types and highlighting") { checkMenusAndGrammar() }
        scenario("Go to Declaration, Back and modifier release") { checkNavigation() }
        scenario("names without a project file") { checkNames() }
        scenario("help on the name at the caret") { checkNameHelp() }
        scenario("traits and their implementations") { checkInheritance() }
        scenario("Go to Class and Go to Symbol") { checkGoToSymbol() }
        scenario("completion of names and members") { checkCompletion() }
        scenario("completion in dfyconfig.toml") { checkProjectOptions() }
        scenario("typing with indents and comments") { checkTyping() }
        scenario("folding and Extend Selection") { checkStructure() }
        scenario("outline of a file") { checkOutline() }
        scenario("live templates") { checkTemplates() }
        scenario("Show Usages, Enter and double click") { checkUsagePopup() }
        scenario("proof markers, parse errors, editor splits and recovery") { checkEditing() }
        scenario("second file of a project and its closed tab") { checkProjectFiles() }
        scenario("related places of an error") { checkRelatedPlaces() }
        scenario("stripe click, result selection, history and source navigation") { checkResults() }
        scenario("counterexamples beside code, refresh, split and copy") { checkCounterexamples() }
        scenario("rename, reformat, quick fix and completion") { checkLanguageEdits() }
        scenario("proof analysis of one file") { checkProofAnalysis() }
        scenario("cost of single assertions") { checkAssertions() }
        scenario("rename without a project file") { checkRenameWithoutProject() }
        scenario("coverage of proofs") { checkCoverage() }
        scenario("audit of assumptions") { checkAudit() }
        scenario("settings, manual verification and restart") { checkSettings() }
        scenario("team settings and their file") { checkTeamSettings() }
        scenario("colors from the editor scheme") { checkColors() }
        scenario("failed server, its banner and restart") { checkServerFailure() }
        scenario("server start in a project that becomes trusted") { checkTrust() }
        scenario("SDK, templates and run configuration") { checkProjectTools() }
        scenario("single tests from the gutter and the caret") { checkTests() }
        scenario("menu execution, disk saves and project discovery") { checkToolCommands() }
    }

    // Set -PideScenario to a part of the name to run one scenario, and -PideRepeat to hunt for races.
    private suspend fun scenario(name: String, body: suspend () -> Unit) {
        if (System.getProperty("dafny.test.scenario").orEmpty() !in name) return
        repeat(Integer.getInteger("dafny.test.repeat", 1)) { runScenario(name, body) }
    }

    private suspend fun runScenario(name: String, body: suspend () -> Unit) {
        println("IDE START $name")
        try {
            body()
            println("IDE PASS $name")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            val editor = manager.selectedTextEditor
            throw AssertionError(
                "$name failed. File=${manager.selectedEditor?.file?.name}, caret=${editor?.caretModel?.offset}, " +
                    "icons=${editor?.proofs()}, server=${client?.state}, focus=$focus", failure
            )
        } finally {
            windows.getToolWindow(RESULTS_WINDOW)?.hide(null)
            manager.openFiles.forEach(manager::closeFile)
        }
    }
}

internal fun Editor.proofs() = markupModel.allHighlighters.filter { it.isValid }
    .mapNotNull { it.gutterIconRenderer as? StatusIcon }

internal fun Editor.runIcons() = (this as EditorEx).filteredDocumentMarkupModel.allHighlighters.filter { it.isValid }
    .mapNotNull { it.gutterIconRenderer as? RunIcon }

internal fun Editor.proof(line: Int): StatusIcon? {
    val icons = proofs().filter { it.line == line }
    check(icons.size <= 1) { "Duplicate proof icons on line ${line + 1}: $icons" }
    return icons.singleOrNull()
}

internal fun Editor.stripe(line: Int): StripeRenderer? =
    markupModel.allHighlighters.firstNotNullOfOrNull { marker ->
        val stripe = marker.lineMarkerRenderer as? StripeRenderer
        stripe?.takeIf { marker.isValid && line in it.range.first..it.range.last }
    }

internal suspend fun Editor.awaitProof(line: Int, expected: Verification) {
    await("$expected proof on line ${line + 1}", 60) {
        proof(line)?.let { !it.outdated && it.state == expected } == true
    }
}

internal fun Component.enter() {
    dispatchEvent(KeyEvent(this, KeyEvent.KEY_PRESSED, System.currentTimeMillis(), 0, KeyEvent.VK_ENTER, '\n'))
}

internal fun Component.doubleClick(bounds: Rectangle) {
    for (click in 1..2) {
        for (id in listOf(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) {
            dispatchEvent(MouseEvent(this, id, System.currentTimeMillis(), 0,
                bounds.centerX.toInt(), bounds.centerY.toInt(), click, false, MouseEvent.BUTTON1))
        }
    }
}

internal fun Component.descendants(): Sequence<Component> = sequence {
    yield(this@descendants)
    if (this@descendants is java.awt.Container) {
        for (child in components) yieldAll(child.descendants())
    }
}
