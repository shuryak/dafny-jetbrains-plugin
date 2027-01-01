package com.github.shuryak.dafny.lsp

/**
 * The last state every server published for its files. An editor can open after the server has
 * already answered, and Dafny does not repeat what it has sent: unchanged symbols and line statuses
 * stay silent for a new document version, even if the file was closed in between.
 *
 * It also checks the closed files of a project and sends their results without a version. When such a file
 * opens with the same text, Dafny goes on like that until an edit, so the results get the version of the document.
 */
internal class PublishedUpdates<S : Any> {
    private val servers = mutableMapOf<S, MutableMap<String, PublishedFile>>()

    /** Returns the update with the version of the open document, if it belongs to one. */
    fun put(server: S, path: String, update: DafnyUpdate): DafnyUpdate =
        servers.getOrPut(server, ::mutableMapOf).getOrPut(path, ::PublishedFile).put(update)

    fun get(server: S, path: String): PublishedFile? = servers[server]?.get(path)

    fun find(path: String): PublishedFile? = servers.values.firstNotNullOfOrNull { it[path] }

    /** The text changed, so only the next compilation can tell whether older results still apply. */
    fun invalidate(path: String) {
        servers.values.forEach { it[path]?.invalidate() }
    }

    fun forget(server: S) {
        servers.remove(server)
    }
}

internal class PublishedFile {
    var stripes: Set<StripeRange> = emptySet()
        private set
    var symbols: SymbolStatus? = null
        private set
    var ghosts: GhostDiagnostics? = null
        private set
    private var compilation: CompilationStatus? = null
    private var latest = Int.MIN_VALUE

    /** What Dafny knows about the text on disk. */
    private var savedCompilation: CompilationStatus? = null
    private var savedSymbols: SymbolStatus? = null
    /** The version of the open document with the text on disk. */
    private var savedVersion: Int? = null

    fun put(received: DafnyUpdate): DafnyUpdate {
        // Dafny clears the symbols without a version when it closes a file, and compiles it again.
        // The IDE does not close the document on the server if an editor reopens quickly.
        if (received.version == null && received is SymbolStatus && received.namedVerifiables.isEmpty()) {
            invalidate()
            // The versions of a document can start again.
            latest = Int.MIN_VALUE
        }
        val update = savedVersion?.takeIf { received.version == null }?.let(received::at) ?: received
        // A delayed answer for an older text must not replace newer results.
        val version = update.version
        if (version != null && version < latest) return update
        if (update is VerificationLines) stripes = update.stripes
        if (version == null) {
            if (update is CompilationStatus) savedCompilation = update
            if (update is SymbolStatus) savedSymbols = update
            return update
        }
        latest = version
        when (update) {
            is CompilationStatus -> compilation = update
            is SymbolStatus -> symbols = update
            is GhostDiagnostics -> ghosts = update
            is VerificationLines -> Unit
        }
        return update
    }

    /** Takes the results for the text on disk if the document [version] has none. It must have the same text. */
    fun open(version: Int): Boolean {
        val compiled = savedCompilation?.takeIf { it.resolved || it.failed } ?: return false
        if (version < latest || compilation?.version == version) return false
        savedVersion = version
        put(compiled)
        savedSymbols?.let(::put)
        return true
    }

    fun invalidate() {
        compilation = null
        savedCompilation = null
        savedSymbols = null
        savedVersion = null
    }

    /** What Dafny is doing with the file, in a few words. */
    val status: String get() {
        val compiled = compilation ?: return "parsing…"
        if (!compiled.resolved) return STEPS[compiled.status] ?: "checking…"
        val proofs = symbols?.namedVerifiables.orEmpty().mapNotNull { it.verification() }
        fun count(state: Verification) = proofs.count { it == state }
        val failed = count(Verification.FAILED)
        val verified = count(Verification.VERIFIED)
        return when {
            proofs.isEmpty() -> "nothing to verify"
            count(Verification.PENDING) > 0 -> "verifying ${failed + verified + 1} of ${proofs.size}…"
            failed > 0 -> "$failed of ${proofs.size} failed"
            verified == proofs.size -> "$verified verified"
            else -> "$verified of ${proofs.size} verified"
        }
    }

    /** Updates to replay in an editor that shows [version]. Empty if the server has not compiled it. */
    fun replay(version: Int): List<DafnyUpdate> {
        val compiled = compilation?.takeIf { it.version == version && (it.resolved || it.failed) } ?: return emptyList()
        return listOfNotNull(compiled, symbols, ghosts).filter { it.version == version }
    }

    private companion object {
        val STEPS = mapOf(
            "Parsing" to "parsing…", "ResolutionStarted" to "resolving…",
            "ParsingFailed" to "syntax errors", "ResolutionFailed" to "errors", "InternalException" to "internal error",
        )
    }
}
