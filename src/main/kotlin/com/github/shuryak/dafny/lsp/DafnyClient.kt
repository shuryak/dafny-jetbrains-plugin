package com.github.shuryak.dafny.lsp

import com.intellij.platform.lsp.api.Lsp4jClient
import com.intellij.platform.lsp.api.LspServerNotificationsHandler
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextDocumentPositionParams
import org.eclipse.lsp4j.jsonrpc.services.JsonNotification
import org.eclipse.lsp4j.jsonrpc.services.JsonRequest
import org.eclipse.lsp4j.services.LanguageServer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

internal sealed interface DafnyUpdate {
    val uri: String
    val version: Int?
}

internal fun DafnyUpdate.at(version: Int): DafnyUpdate = when (this) {
    is CompilationStatus -> copy(version = version)
    is SymbolStatus -> copy(version = version)
    is VerificationLines -> copy(version = version)
    is GhostDiagnostics -> copy(version = version)
}

/** One line for the debug log. */
internal fun DafnyUpdate.summary(): String = "v$version " + when (this) {
    is CompilationStatus -> status
    is SymbolStatus -> "symbols ${namedVerifiables.map { it.status }}"
    is VerificationLines -> "lines ${stripes.map { "${it.first}-${it.last} ${it.stripe}" }}"
    is GhostDiagnostics -> "ghosts ${diagnostics.size}"
}

internal data class CompilationStatus(
    override val uri: String,
    override val version: Int?,
    val status: String,
) : DafnyUpdate {
    val resolved get() = status == "ResolutionSucceeded"
    val failed get() = status == "ParsingFailed" || status == "ResolutionFailed"
}

internal data class SymbolStatus(
    override val uri: String,
    override val version: Int?,
    val namedVerifiables: List<Verifiable>,
) : DafnyUpdate

internal data class Verifiable(val nameRange: Range, val status: Int)

internal data class GhostDiagnostics(
    override val uri: String,
    override val version: Int?,
    val diagnostics: List<GhostStatement>,
) : DafnyUpdate

internal data class GhostStatement(val range: Range)

// Dafny numbers ghost diagnostics with an internal counter that starts at one and
// ignores the document version. They always follow the successful resolution of the
// same file, so take the version from there. The LSP reader updates this sequentially.
internal class ResolvedVersions {
    private val versions = ConcurrentHashMap<String, Int>()

    fun update(status: CompilationStatus) {
        val version = status.version
        if (status.resolved && version != null) versions[status.uri] = version
        else versions.remove(status.uri)
    }

    // A null version marks a snapshot that belongs to no current document text.
    fun bind(ghosts: GhostDiagnostics) = ghosts.copy(version = versions[ghosts.uri])
}

// Dafny 4.11 PublishedVerificationStatus. Unknown or stale states must never imply success.
internal enum class Verification(val message: String) {
    FAILED("Verification failed"),
    PENDING("Verification pending"),
    STALE("Not verified"),
    VERIFIED("Verified"),
}

internal fun Verifiable.verification(): Verification? = when (status) {
    0 -> Verification.STALE
    1, 2 -> Verification.PENDING
    4 -> Verification.FAILED
    5 -> Verification.VERIFIED
    else -> null
}

internal data class LineStatus(val state: Verification, val column: Int)

internal fun SymbolStatus.lines(): Map<Int, LineStatus> {
    val result = mutableMapOf<Int, LineStatus>()
    for (symbol in namedVerifiables) {
        val line = symbol.nameRange.start.line
        val status = symbol.verification() ?: continue
        // Keep one icon per line, with failures ahead of pending, stale and verified symbols.
        val previous = result[line]
        if (previous == null || status < previous.state) {
            result[line] = LineStatus(status, symbol.nameRange.start.character)
        }
    }
    return result
}

internal interface DafnyServer : LanguageServer {
    @JsonRequest("dafny/textDocument/verifySymbol")
    fun verifySymbol(params: TextDocumentPositionParams): CompletableFuture<Boolean>

    @JsonRequest("dafny/textDocument/cancelVerifySymbol")
    fun cancelVerifySymbol(params: TextDocumentPositionParams): CompletableFuture<Boolean>

    // Verifies the whole file first, even with automatic verification turned off.
    @JsonRequest("dafny/counterExample")
    fun counterexample(params: CounterexampleParams): CompletableFuture<List<CounterexampleState>>
}

internal interface DafnyNotifications {
    // Dafny also sends startup and progress events outside the standard LSP lifecycle.
    @JsonNotification("serverStarted")
    fun started(version: String)

    @JsonNotification("dafnyLanguageServerVersionReceived")
    fun versionReceived(version: String)

    @JsonNotification("dafny/compilation/status")
    fun compilation(params: CompilationStatus)

    @JsonNotification("dafny/textDocument/symbolStatus")
    fun symbols(params: SymbolStatus)

    @JsonNotification("dafny/verification/status/gutter")
    fun lineStatus(params: LineVerificationStatus)

    @JsonNotification("dafny/ghost/diagnostics")
    fun ghosts(params: GhostDiagnostics)
}

internal class DafnyClient(
    handler: LspServerNotificationsHandler,
    private val resolved: ResolvedVersions,
    private val receive: (DafnyUpdate) -> Unit,
) : Lsp4jClient(handler), DafnyNotifications {
    override fun started(version: String) = Unit
    override fun versionReceived(version: String) = Unit
    override fun compilation(params: CompilationStatus) {
        resolved.update(params)
        receive(params)
    }

    override fun symbols(params: SymbolStatus) = receive(params)
    override fun lineStatus(params: LineVerificationStatus) = receive(VerificationLines(params))
    override fun ghosts(params: GhostDiagnostics) = receive(resolved.bind(params))
}
