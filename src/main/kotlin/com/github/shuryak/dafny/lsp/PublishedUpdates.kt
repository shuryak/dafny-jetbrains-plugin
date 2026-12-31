package com.github.shuryak.dafny.lsp

/**
 * The last state every server published for its files. An editor can open after the server has
 * already answered, and Dafny does not repeat what it has sent: unchanged symbols and line statuses
 * stay silent for a new document version, even if the file was closed in between.
 */
internal class PublishedUpdates<S : Any> {
    private val servers = mutableMapOf<S, MutableMap<String, PublishedFile>>()

    fun put(server: S, path: String, update: DafnyUpdate) {
        servers.getOrPut(server, ::mutableMapOf).getOrPut(path, ::PublishedFile).put(update)
    }

    fun get(server: S, path: String): PublishedFile? = servers[server]?.get(path)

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

    fun put(update: DafnyUpdate) {
        // A delayed answer for an older text must not replace newer results.
        val version = update.version
        if (version != null && version < latest) return
        if (update is VerificationLines) stripes = update.stripes
        // Dafny clears the symbols without a version when it closes a file, and compiles it again on opening.
        // The IDE does not close the document on the server if an editor reopens quickly.
        if (version == null && update is SymbolStatus) invalidate()
        latest = version ?: return
        when (update) {
            is CompilationStatus -> compilation = update
            is SymbolStatus -> symbols = update
            is GhostDiagnostics -> ghosts = update
            is VerificationLines -> Unit
        }
    }

    fun invalidate() {
        compilation = null
    }

    /** Updates to replay in an editor that shows [version]. Empty if the server has not compiled it. */
    fun replay(version: Int): List<DafnyUpdate> {
        val compiled = compilation?.takeIf { it.version == version && (it.resolved || it.failed) } ?: return emptyList()
        return listOfNotNull(compiled, symbols, ghosts).filter { it.version == version }
    }
}
