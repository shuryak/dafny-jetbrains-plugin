package com.github.shuryak.dafny.lsp

import com.github.shuryak.dafny.VerifyOn
import com.github.shuryak.dafny.information
import com.github.shuryak.dafny.names.Source
import com.github.shuryak.dafny.names.SymbolKind
import com.github.shuryak.dafny.names.enclosing
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import kotlinx.coroutines.launch
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.TextDocumentPositionParams
import java.util.concurrent.CompletableFuture

/** Shows the results and checks the declaration again or cancels its running check. */
internal fun DafnyEditorView.click(icon: StatusIcon) {
    if (source.runningClient()?.getDocumentVersion(document) != icon.version) return
    val start = Position(icon.line, icon.column)
    showResults(start)
    val pending = icon.state == Verification.PENDING
    request(start, if (pending) DafnyServer::cancelVerifySymbol else DafnyServer::verifySymbol)
}

/** Does the same for the declaration at the caret, but lets a running check go on. */
internal fun DafnyEditorView.verify() {
    val proof = proofAt(editor.caretModel.offset) ?: return editor.information("Nothing to verify at the caret")
    val start = proof.nameRange.start
    showResults(start)
    if (proof.verification() != Verification.PENDING) request(start, DafnyServer::verifySymbol)
}

/** Checks what Dafny leaves alone: by itself it verifies only the file whose change made it compile the project. */
internal fun DafnyEditorView.verifyStale() {
    if (!resolved || options.automaticVerification != VerifyOn.CHANGE) return
    lastSymbols?.namedVerifiables.orEmpty().filter { it.verification() == Verification.STALE }
        .forEach { request(it.nameRange.start, DafnyServer::verifySymbol) }
}

private fun DafnyEditorView.showResults(start: Position) {
    val file = FileDocumentManager.getInstance().getFile(document) ?: return
    val symbols = lastSymbols ?: return
    source.project.service<DafnyResults>().show(file.path, document, symbols, start.line, start.character)
}

private fun DafnyEditorView.request(
    start: Position, command: DafnyServer.(TextDocumentPositionParams) -> CompletableFuture<Boolean>,
) {
    val client = source.runningClient() ?: return
    val file = FileDocumentManager.getInstance().getFile(document) ?: return
    val params = TextDocumentPositionParams(client.getDocumentIdentifier(file), start)
    scope.launch { client.sendRequest { (it as DafnyServer).command(params) } }
}

/** The proof of the innermost declaration around [offset] that has one. */
private fun DafnyEditorView.proofAt(offset: Int): Verifiable? {
    val proofs = lastSymbols?.namedVerifiables.orEmpty()
        .mapNotNull { proof -> document.offset(proof.nameRange.start)?.let { it to proof } }
    val text = Source("", document.immutableCharSequence)
    for (owner in text.enclosing(offset)) {
        proofs.firstOrNull { it.first == owner.start }?.let { return it.second }
        if (owner.kind != SymbolKind.CALLABLE) continue
        // A constructor may have no name of its own.
        val range = text.tokens[owner.extent.first].start until text.tokens[owner.extent.last].end
        proofs.firstOrNull { it.first in range }?.let { return it.second }
    }
    return null
}

/** Shows the results of the declaration around a [line] in the gutter stripe. */
internal fun DafnyEditorView.inspect(line: Int) {
    if (!resolved) return
    val starts = lastSymbols?.namedVerifiables.orEmpty().map { it.nameRange.start }
    showResults(starts.filter { it.line <= line }.maxByOrNull { it.line } ?: return)
}
