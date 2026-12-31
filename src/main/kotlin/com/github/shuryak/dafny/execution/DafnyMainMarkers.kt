package com.github.shuryak.dafny.execution

import com.github.shuryak.dafny.gutterAction
import com.github.shuryak.dafny.names.parse
import com.intellij.execution.ProgramRunnerUtil
import com.intellij.execution.RunManager
import com.intellij.execution.configurations.ConfigurationTypeUtil
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import kotlinx.coroutines.*

internal class DafnyMainMarkers : EditorFactoryListener {
    override fun editorCreated(event: EditorFactoryEvent) {
        val editor = event.editor
        if (editor.editorKind != EditorKind.MAIN_EDITOR) return
        val file = FileDocumentManager.getInstance().getFile(editor.document) ?: return
        if (file.extension != "dfy" || !file.isInLocalFileSystem) return
        editor.project?.service<MainMarkerService>()?.open(editor)
    }

    override fun editorReleased(event: EditorFactoryEvent) {
        val editor = event.editor
        editor.project?.getServiceIfCreated(MainMarkerService::class.java)?.close(editor)
    }
}

@Service(Service.Level.PROJECT)
internal class MainMarkerService(private val scope: CoroutineScope) : Disposable {
    private val sessions = mutableMapOf<Editor, Session>()

    fun open(editor: Editor) {
        if (editor in sessions || editor.isDisposed) return
        val session = Session(editor)
        sessions[editor] = session
        Disposer.register(this, session)
        editor.document.addDocumentListener(session, session)
        session.update()
    }

    fun close(editor: Editor) {
        sessions.remove(editor)?.let(Disposer::dispose)
    }

    override fun dispose() = sessions.clear()

    private inner class Session(val editor: Editor) : DocumentListener, Disposable {
        private var refresh: Job? = null
        private val markers = mutableMapOf<RunIcon, RangeHighlighter>()

        override fun documentChanged(event: DocumentEvent) = update()

        fun update() {
            refresh?.cancel()
            refresh = scope.launch {
                delay(100)
                val document = editor.document
                val file = FileDocumentManager.getInstance().getFile(document) ?: return@launch
                val (methods, stamp) = readAction { parse(file).runnableMethods to document.modificationStamp }
                withContext(Dispatchers.EDT) {
                    if (editor.isDisposed || stamp != document.modificationStamp) return@withContext
                    if (FileDocumentManager.getInstance().getFile(document)?.extension == "dfy") show(methods)
                }
            }
        }

        private fun show(methods: List<EntryMethod>) {
            val byIcon = methods.associateBy { RunIcon(it.name, it.test) }
            markers.entries.removeIf { (icon, marker) ->
                val remove = !marker.isValid || byIcon[icon]?.offset != marker.startOffset
                if (remove) marker.dispose()
                remove
            }
            for ((icon, entry) in byIcon) {
                if (icon in markers) continue
                markers[icon] = editor.markupModel.addRangeHighlighter(
                    entry.offset, entry.offset + entry.name.substringAfterLast('.').length, HighlighterLayer.ADDITIONAL_SYNTAX,
                    null, HighlighterTargetArea.EXACT_RANGE
                ).apply { gutterIconRenderer = icon }
            }
        }

        override fun dispose() {
            refresh?.cancel()
            markers.values.forEach { it.dispose() }
            markers.clear()
        }
    }
}

internal data class RunIcon(val method: String, val test: Boolean = false) : GutterIconRenderer(), DumbAware {
    override fun getAlignment() = Alignment.LEFT
    override fun getIcon() = if (test) AllIcons.RunConfigurations.TestState.Run else AllIcons.Actions.Execute
    override fun isNavigateAction() = true
    override fun getTooltipText() = if (test) "Run Dafny test '$method'" else "Run Dafny '$method'"
    override fun getAccessibleName() = tooltipText

    override fun getClickAction() = gutterAction { event ->
        val project = event.project ?: return@gutterAction
        // The VirtualFile can be moved or renamed without another document edit.
        val editor = event.getData(CommonDataKeys.EDITOR) ?: return@gutterAction
        val file = FileDocumentManager.getInstance().getFile(editor.document) ?: return@gutterAction
        if (!file.isValid || !file.isInLocalFileSystem || file.extension != "dfy") return@gutterAction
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

internal fun DafnyRunOptions.start(path: String, method: String?, test: Boolean) {
    filePath = path
    testing = test
    if (test) testMethod = method else mainMethod = method
}

internal fun DafnyRunOptions.starts(path: String, method: String?, test: Boolean) =
    filePath == path && testing == test && (if (test) testMethod else mainMethod).orEmpty() == method.orEmpty()
