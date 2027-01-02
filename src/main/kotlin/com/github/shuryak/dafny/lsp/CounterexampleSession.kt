package com.github.shuryak.dafny.lsp

import com.github.shuryak.dafny.information
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.ide.CopyPasteManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.awt.datatransfer.StringSelection
import java.util.concurrent.ConcurrentHashMap

/** Requests counterexamples and keeps them next to the code. [views] belongs to [DafnyDecorations] and the EDT. */
internal class CounterexampleSession(
    private val scope: CoroutineScope,
    private val views: Map<Editor, DafnyEditorView>,
) {
    // Files with visible counterexamples. Changed on the EDT, read by action updates.
    private val explained = ConcurrentHashMap<Document, Explanation>()

    private class Explanation {
        var request: Job? = null
        var answered: Pair<DafnyDescriptor, Int>? = null
        var states = emptyList<CounterexampleState>()
    }

    fun isShown(document: Document) = explained.containsKey(document)

    fun toggle(editor: Editor, enabled: Boolean) {
        val document = editor.document
        close(document)
        show(document, emptyList())
        if (!enabled) return
        explained[document] = Explanation()
        val view = views[editor]
        when {
            view == null ->
                editor.information("Counterexamples will appear once the Dafny server has checked this file")
            !view.resolved ->
                editor.information("Counterexamples will appear after the errors in this file are fixed")
            else -> request(view) { states ->
                if (states.isEmpty()) editor.information("No failing proofs to explain")
            }
        }
    }

    // After an edit, wait for every proof. The request would otherwise verify declarations
    // that the user left unchecked in manual mode.
    fun refresh(document: Document) {
        val explanation = explained[document] ?: return
        val view = views.values.firstOrNull { it.document == document && it.resolved } ?: return
        val symbols = view.lastSymbols ?: return
        if (explanation.request?.isActive == true || explanation.answered == view.source to symbols.version) return
        val states = symbols.namedVerifiables.map { it.verification() }
        val complete = states.all { it == Verification.VERIFIED || it == Verification.FAILED }
        if (complete && Verification.FAILED in states) request(view) {}
    }

    fun edited(document: Document) {
        explained[document]?.run {
            request?.cancel()
            answered = null
            states = emptyList()
        }
    }

    fun close(document: Document) {
        explained.remove(document)?.request?.cancel()
    }

    fun serverStopped(source: DafnyDescriptor) {
        views.values.forEach { if (it.source === source) explained[it.document]?.request?.cancel() }
    }

    fun copy(editor: Editor) {
        val view = views[editor]?.takeIf { it.resolved }
            ?: return editor.information("Dafny has no results for the current text yet")
        val document = editor.document
        val line = editor.caretModel.logicalPosition.line
        val stamp = document.modificationStamp
        scope.launch(Dispatchers.EDT) {
            val known = explained[document]?.takeIf { it.answered != null }?.states
            val states = known ?: load(view)?.second ?: return@launch
            if (editor.isDisposed || stamp != document.modificationStamp) return@launch
            val lines = assumptionsAt(states, view.declarationLines, line)
            if (lines.isEmpty()) return@launch editor.information("No counterexample to copy")
            CopyPasteManager.getInstance().setContents(StringSelection(lines.joinToString("\n")))
            editor.information(if (lines.size == 1) "Copied 1 assumption" else "Copied ${lines.size} assumptions")
        }
    }

    private fun request(view: DafnyEditorView, done: (List<CounterexampleState>) -> Unit) {
        val document = view.document
        val explanation = explained[document] ?: return
        explanation.request?.cancel()
        explanation.request = scope.launch(Dispatchers.EDT) {
            val stamp = document.modificationStamp
            val (version, states) = load(view) ?: return@launch
            if (explained[document] !== explanation || stamp != document.modificationStamp) return@launch
            explanation.answered = view.source to version
            explanation.states = states
            show(document, states)
            done(states)
        }
    }

    private suspend fun load(view: DafnyEditorView): Pair<Int, List<CounterexampleState>>? {
        val client = view.source.runningClient() ?: return null
        val file = FileDocumentManager.getInstance().getFile(view.document) ?: return null
        val version = client.getDocumentVersion(view.document)
        val params = CounterexampleParams(client.getDocumentIdentifier(file))
        // Proofs can legitimately run for a long time or without a limit. Edits cancel the job.
        val states = client.sendRequest { (it as DafnyServer).counterexample(params) } ?: return null
        return version to states
    }

    private fun show(document: Document, states: List<CounterexampleState>) {
        views.values.forEach { if (it.document == document) it.explain(states) }
    }
}
