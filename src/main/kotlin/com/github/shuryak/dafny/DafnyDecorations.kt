package com.github.shuryak.dafny

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.event.*
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.eclipse.lsp4j.TextDocumentPositionParams

@Service(Service.Level.PROJECT)
internal class DafnyDecorations(
    private val project: Project,
    private val scope: CoroutineScope,
) : Disposable {
    private val log = logger<DafnyDecorations>()

    // Confine editor references and markup changes to the EDT.
    private val views = mutableMapOf<Editor, DafnyEditorView>()
    private val published = PublishedUpdates<DafnyDescriptor>()
    private val stalled = mutableMapOf<DafnyDescriptor, StalledProofs<VirtualFile>>()
    private val watches = mutableMapOf<DafnyDescriptor, Job>()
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
                    for ((source, proofs) in stalled) {
                        proofs.edited(file)
                        watch(source, proofs)
                    }
                    views.values.forEach { if (it.document == event.document) it.edited() }
                    counterexamples.edited(event.document)
                }
            }
        }, this)
    }

    fun receive(source: DafnyDescriptor, update: DafnyUpdate) {
        val file = source.findFileByUri(update.uri) ?: return
        scope.launch(Dispatchers.EDT) {
            val client = source.client() ?: return@launch
            log.debug { "${file.name}: ${update.summary()}" }
            published.put(source, file.path, update)
            if (source.options.analyzeProofs) {
                val proofs = stalled.getOrPut(source, ::StalledProofs)
                if (update is SymbolStatus) proofs.put(file, update)
                watch(source, proofs)
            }
            val version = update.version ?: return@launch
            val document = FileDocumentManager.getInstance().getCachedDocument(file) ?: return@launch
            if (!file.isValid || !file.isDafnySource) return@launch
            if (client.getDocumentVersion(document) != version) return@launch
            var report = update as? SymbolStatus
            factory.editors(document, project).forEach { editor ->
                if (editor.isDisposed || editor.editorKind != EditorKind.MAIN_EDITOR) return@forEach
                val view = views[editor]?.takeIf { it.source === source }
                    ?: createView(source, editor, file.path, version)
                view.accept(update, version)
                if (update is CompilationStatus && update.resolved) report = view.lastSymbols
            }
            counterexamples.refresh(document)
            report?.let { results()?.refresh(file.path, document, it) }
        }
    }

    /** Waits for the server to fall silent. Every update and edit starts the wait again. */
    private fun watch(source: DafnyDescriptor, proofs: StalledProofs<VirtualFile>) {
        watches.remove(source)?.cancel()
        val timeout = source.options.stallTimeout ?: return
        if (proofs.isEmpty) return
        watches[source] = scope.launch(Dispatchers.EDT) {
            while (true) {
                delay(timeout)
                val (file, symbols) = proofs.next() ?: break
                verifyAgain(source, file, symbols)
            }
        }
    }

    private fun verifyAgain(source: DafnyDescriptor, file: VirtualFile, symbols: SymbolStatus) {
        val client = source.runningClient() ?: return
        if (!file.isValid) return
        val document = FileDocumentManager.getInstance().getCachedDocument(file) ?: return
        val version = client.getDocumentVersion(document)
        if (version != symbols.version) return
        log.info("Dafny went silent with pending proofs in ${file.name}. Verifying it again.")
        val id = client.getDocumentIdentifier(file)
        val text = document.text
        val requested = if (source.options.automaticVerification == VerifyOn.CHANGE) emptyList() else symbols.pending()
        client.sendNotification { (it as DafnyServer).reopen(id, version, text, requested) }
    }

    // The server may have answered between opening the document and creating its editor.
    private fun restore(editor: Editor) {
        if (editor.isDisposed || editor in views) return
        val file = FileDocumentManager.getInstance().getFile(editor.document) ?: return
        if (!file.isValid || !file.isDafnySource) return
        for (client in dafnyClients(project)) {
            val source = client.descriptor as? DafnyDescriptor ?: continue
            val version = client.getDocumentVersion(editor.document)
            if (published.get(source, file.path)?.replay(version).isNullOrEmpty()) continue
            createView(source, editor, file.path, version)
            return
        }
    }

    private fun createView(source: DafnyDescriptor, editor: Editor, path: String, version: Int): DafnyEditorView {
        views.remove(editor)?.dispose()
        val known = published.get(source, path)
        val view = DafnyEditorView(source, editor, project.service<DafnySettings>().state, scope, known)
        views[editor] = view
        known?.replay(version)?.forEach { view.accept(it, version) }
        return view
    }

    fun showResults(editor: Editor, path: String, line: Int, column: Int) {
        val view = views[editor] ?: return
        val symbols = view.lastSymbols ?: return
        project.service<DafnyResults>().show(path, editor.document, symbols, line, column)
    }

    /** Checks the declaration at the caret, like a click on its icon. A running check goes on. */
    fun verify(editor: Editor) {
        val view = views[editor]?.takeIf { it.resolved }
            ?: return editor.information("Dafny has no results for the current text yet")
        val proof = view.proofAt(editor.caretModel.offset)
            ?: return editor.information("Nothing to verify at the caret")
        val file = FileDocumentManager.getInstance().getFile(editor.document) ?: return
        val client = view.source.runningClient() ?: return
        val start = proof.nameRange.start
        showResults(editor, file.path, start.line, start.character)
        if (proof.verification() == Verification.PENDING) return
        val params = TextDocumentPositionParams(client.getDocumentIdentifier(file), start)
        scope.launch { client.sendRequest { (it as DafnyServer).verifySymbol(params) } }
    }

    fun clear(source: DafnyDescriptor) {
        scope.launch(Dispatchers.EDT) {
            published.forget(source)
            stalled.remove(source)
            watches.remove(source)?.cancel()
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
