package com.github.shuryak.dafny

import org.eclipse.lsp4j.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * How long a server with pending proofs may stay silent, or null if it needs no watching.
 *
 * With the proof analysis on, Dafny 4.11 keeps the file it reports on in static fields. Files that verify
 * at the same time overwrite them, and the proofs of one file then stay pending forever. A proof that is
 * really running ends within its time limit. Without a limit, a minute of silence has to do.
 */
internal val DafnyOptions.stallTimeout: Duration?
    get() = if (!analyzeProofs) null else if (verificationTimeLimit > 0) (verificationTimeLimit + 5).seconds else 60.seconds

/** The files of one server whose proofs are still pending. */
internal class StalledProofs<F : Any> {
    private val pending = LinkedHashMap<F, SymbolStatus>()
    private val retried = mutableMapOf<F, Int>()

    val isEmpty get() = pending.isEmpty()

    fun put(file: F, update: SymbolStatus) {
        if (update.version != null && update.pending().isNotEmpty()) pending[file] = update else pending.remove(file)
    }

    fun edited(file: F) {
        pending.remove(file)
    }

    /**
     * The next file to verify again. Each version of a file gets one attempt: a project file or an attribute
     * can allow a proof more time than the settings do, and such a proof must be able to finish.
     */
    fun next(): Pair<F, SymbolStatus>? {
        val (file, symbols) = pending.entries.firstOrNull { retried[it.key] != it.value.version } ?: return null
        retried[file] = symbols.version ?: return null
        return file to symbols
    }
}

internal fun SymbolStatus.pending(): List<Position> =
    namedVerifiables.filter { it.verification() == Verification.PENDING }.map { it.nameRange.start }

/**
 * Makes the server verify a file from scratch. Cancelling the proofs doesn't help, only a new compilation does.
 * Opening a file starts none if its project has other open files, so an empty edit follows. It also brings
 * back the [version] that the IDE goes on counting from.
 */
internal fun DafnyServer.reopen(id: TextDocumentIdentifier, version: Int, text: String, proofs: List<Position>) {
    val service = textDocumentService
    val start = Position(0, 0)
    service.didClose(DidCloseTextDocumentParams(id))
    service.didOpen(DidOpenTextDocumentParams(TextDocumentItem(id.uri, "dafny", version - 1, text)))
    service.didChange(DidChangeTextDocumentParams(
        VersionedTextDocumentIdentifier(id.uri, version), listOf(TextDocumentContentChangeEvent(Range(start, start), ""))
    ))
    // Without verification on change, the user has asked for these proofs by saving the file or clicking an icon.
    proofs.forEach { verifySymbol(TextDocumentPositionParams(id, it)) }
}
