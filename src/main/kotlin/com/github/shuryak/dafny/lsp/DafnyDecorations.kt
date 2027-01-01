package com.github.shuryak.dafny.lsp

import com.github.shuryak.dafny.DafnySettings
import com.github.shuryak.dafny.isDafnyFile
import com.github.shuryak.dafny.isDafnySource
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.event.*
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

@Service(Service.Level.PROJECT)
internal class DafnyDecorations(
    private val project: Project,
    private val scope: CoroutineScope,
) : Disposable {
    private val log = logger<DafnyDecorations>()

    // Confine editor references and markup changes to the EDT.
    private val views = mutableMapOf<Editor, DafnyEditorView>()
    private val published = PublishedUpdates<DafnyDescriptor>()
    // Read by the status bar outside the EDT.
    private val statuses = ConcurrentHashMap<String, String>()
    val counterexamples = CounterexampleSession(scope, views)
    private val factory get() = EditorFactory.getInstance()

    init {
        factory.addEditorFactoryListener(object : EditorFactoryListener {
            override fun editorCreated(event: EditorFactoryEvent) {
                // A new split shares the existing LSP document and may get no fresh notifications.
                val editor = event.editor
                if (editor.project != project || editor.editorKind != EditorKind.MAIN_EDITOR) return
                val current = views.values.firstOrNull {
                    it.document == editor.document && it.stamp == editor.document.modificationStamp
                }
                if (current != null) views[editor] = current.copyTo(editor)
                else scope.launch(Dispatchers.EDT) { restore(editor) }
            }

            override fun editorReleased(event: EditorFactoryEvent) {
                val view = views.remove(event.editor) ?: return
                view.dispose()
                if (views.values.none { it.document == view.document }) counterexamples.close(view.document)
            }
        }, this)
        factory.eventMulticaster.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                val file = FileDocumentManager.getInstance().getFile(event.document) ?: return
                if (!isDafnyFile(file.name)) return
                scope.launch(Dispatchers.EDT) {
                    results()?.invalidate(file.path, event.document.modificationStamp)
                    log.debug { "${file.name}: edited" }
                    published.invalidate(file.path)
                    published.find(file.path)?.let { report(file, it) }
                    views.values.forEach { if (it.document == event.document) it.edited() }
                    counterexamples.edited(event.document)
                }
            }
        }, this)
        project.messageBus.connect(this).subscribe(
            FileEditorManagerListener.FILE_EDITOR_MANAGER,
            object : FileEditorManagerListener {
                override fun selectionChanged(event: FileEditorManagerEvent) {
                    (event.newEditor as? TextEditor)?.let { verifyVisible(it.editor.document) }
                }
            },
        )
    }

    fun receive(source: DafnyDescriptor, received: DafnyUpdate) {
        val file = source.findFileByUri(received.uri) ?: return
        scope.launch(Dispatchers.EDT) {
            val client = source.client() ?: return@launch
            log.debug { "${file.name}: ${received.summary()}" }
            val update = published.put(source, file.path, received)
            published.get(source, file.path)?.let { report(file, it) }
            val document = FileDocumentManager.getInstance().getCachedDocument(file) ?: return@launch
            if (!file.isValid || !file.isDafnySource) return@launch
            val version = update.version ?: return@launch factory.editors(document, project).forEach(::restore)
            if (client.getDocumentVersion(document) != version) return@launch
            var symbols = update as? SymbolStatus
            factory.editors(document, project).forEach { editor ->
                if (editor.isDisposed || editor.editorKind != EditorKind.MAIN_EDITOR) return@forEach
                val view = views[editor]?.takeIf { it.source === source }
                    ?: createView(source, editor, file.path, version)
                view.accept(update, version)
                if (update is CompilationStatus && update.resolved) symbols = view.lastSymbols
            }
            if (update is CompilationStatus) verifyVisible(document)
            counterexamples.refresh(document)
            symbols?.let { results()?.refresh(file.path, document, it) }
        }
    }

    // The server may have answered between opening the document and creating its editor.
    private fun restore(editor: Editor) {
        if (editor.isDisposed || editor.editorKind != EditorKind.MAIN_EDITOR || editor in views) return
        val file = FileDocumentManager.getInstance().getFile(editor.document) ?: return
        if (!file.isValid || !file.isDafnySource) return
        for (client in dafnyClients(project)) {
            val source = client.descriptor as? DafnyDescriptor ?: continue
            val version = client.getDocumentVersion(editor.document)
            val known = published.get(source, file.path) ?: continue
            val opened = !FileDocumentManager.getInstance().isFileModified(file) && known.open(version)
            if (known.replay(version).isEmpty()) continue
            createView(source, editor, file.path, version)
            if (opened) report(file, known)
            verifyVisible(editor.document)
            return
        }
    }

    /** Files in hidden tabs wait until someone looks at them. */
    private fun verifyVisible(document: Document) {
        FileEditorManager.getInstance(project).selectedEditors.filterIsInstance<TextEditor>()
            .firstNotNullOfOrNull { tab -> views[tab.editor]?.takeIf { it.document == document } }
            ?.verifyStale()
    }

    private fun createView(source: DafnyDescriptor, editor: Editor, path: String, version: Int): DafnyEditorView {
        views.remove(editor)?.dispose()
        val known = published.get(source, path)
        val view = DafnyEditorView(source, editor, project.service<DafnySettings>().state, scope, known)
        views[editor] = view
        known?.replay(version)?.forEach { view.accept(it, version) }
        return view
    }

    private fun report(file: VirtualFile, known: PublishedFile) {
        if (statuses.put(file.path, known.status) != known.status) statusChanged()
    }

    private fun statusChanged() = project.messageBus.syncPublisher(DafnyStatusListener.TOPIC).statusChanged()

    /** What Dafny is doing with [file], or null if it hasn't said anything yet. */
    fun status(file: VirtualFile): String? = statuses[file.path]

    fun view(editor: Editor): DafnyEditorView? = views[editor]

    fun clear(source: DafnyDescriptor) {
        scope.launch(Dispatchers.EDT) {
            published.forget(source)
            statuses.clear()
            statusChanged()
            counterexamples.serverStopped(source)
            removeViews { it.source === source }
        }
    }

    private fun results() = project.getServiceIfCreated(DafnyResults::class.java)

    private fun removeViews(matches: (DafnyEditorView) -> Boolean) {
        views.values.removeIf { view ->
            val remove = matches(view)
            if (remove) view.dispose()
            remove
        }
    }

    override fun dispose() = removeViews { true }
}
