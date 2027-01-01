package com.github.shuryak.dafny.lsp

import com.github.shuryak.dafny.DafnyOptions
import com.github.shuryak.dafny.realDafny
import com.github.shuryak.dafny.useVerifierLocale
import com.intellij.execution.configurations.GeneralCommandLine
import org.eclipse.lsp4j.*
import org.eclipse.lsp4j.jsonrpc.Launcher
import org.eclipse.lsp4j.services.LanguageClient
import org.eclipse.lsp4j.services.TextDocumentService
import org.junit.Assert.assertTrue
import java.net.URI
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.io.path.readText

/** Runs [test] against a real server for the directory of [file] and returns everything that the server sent. */
internal fun withServer(file: Path, options: DafnyOptions, test: (Path, DafnyServer, Probe) -> Unit): Probe {
    val cli = realDafny()
    // Start it like the plugin does. With a comma as the decimal separator, Dafny on macOS
    // cannot read the solver's model and reports no counterexample at all.
    val command = options.copy(cliPath = cli).serverCommand()
    val process = ProcessBuilder(command)
        .apply { environment().putAll(GeneralCommandLine(command).useVerifierLocale().environment) }
        .redirectError(ProcessBuilder.Redirect.INHERIT).start()
    val executor = Executors.newCachedThreadPool()
    try {
        val client = Probe()
        val launcher = Launcher.Builder<DafnyServer>()
            .setRemoteInterface(DafnyServer::class.java).setLocalService(client)
            .setExecutorService(executor)
            .setInput(process.inputStream).setOutput(process.outputStream).create()
        val listener = launcher.startListening()
        val server = launcher.remoteProxy
        server.initialize(InitializeParams().apply {
            capabilities = ClientCapabilities()
            workspaceFolders = listOf(
                WorkspaceFolder(file.parent.toUri().toString(), file.parent.fileName.toString())
            )
        }).get(30, SECONDS)
        server.initialized(InitializedParams())
        test(file, server, client)
        server.shutdown().get(10, SECONDS)
        server.exit()
        assertTrue("Dafny did not exit after shutdown", process.waitFor(10, SECONDS))
        listener.get(5, SECONDS)
        return client
    } finally {
        if (process.isAlive) process.destroyForcibly()
        executor.shutdownNow()
    }
}

/** On Windows the server writes the same URI in another way, such as `c%3A` for `C:`. */
internal val String.asPath: Path get() = Path.of(URI(this))

internal fun TextDocumentService.open(
    file: Path,
    version: Int,
    content: String = file.readText(),
): TextDocumentIdentifier {
    val id = TextDocumentIdentifier(file.toUri().toString())
    didOpen(DidOpenTextDocumentParams(TextDocumentItem(id.uri, "dafny", version, content)))
    return id
}

internal fun PublishDiagnosticsParams.hasErrors() = diagnostics.any { it.severity == DiagnosticSeverity.Error }

// A notification can arrive before its corresponding request returns, or after
// the next edit. Match by type, URI, version and payload, retaining other events.
internal class Probe : LanguageClient, DafnyNotifications {
    private data class Event(val uri: String, val version: Int?, val value: Any)
    private val inbox = LinkedBlockingQueue<Event>()
    private val received = mutableListOf<Event>()
    private val resolved = ResolvedVersions()

    inline fun <reified T> await(id: TextDocumentIdentifier, version: Int?, noinline match: (T) -> Boolean): T =
        await(id, version, T::class.java, match)

    fun <T> await(id: TextDocumentIdentifier, version: Int?, type: Class<T>, match: (T) -> Boolean): T {
        val until = System.nanoTime() + SECONDS.toNanos(30)
        var index = 0
        while (true) {
            if (index == received.size) {
                val event = inbox.poll(until - System.nanoTime(), TimeUnit.NANOSECONDS)
                    ?: error("Timed out waiting for ${type.simpleName} on ${id.uri} v$version. " +
                        "Most recent messages: ${received.takeLast(5)}")
                received.add(event)
            }
            val event = received[index++]
            if (event.version != version || !type.isInstance(event.value)) continue
            if (event.uri.asPath != id.uri.asPath) continue
            val value = type.cast(event.value)
            if (match(value)) return value
        }
    }

    fun awaitSymbol(id: TextDocumentIdentifier, version: Int, line: Int, state: Verification) =
        await<SymbolStatus>(id, version) { it.lines()[line]?.state == state }

    fun hasLineStatus(id: TextDocumentIdentifier, version: Int): Boolean {
        inbox.drainTo(received)
        return received.any { it.uri.asPath == id.uri.asPath && it.version == version && it.value is LineVerificationStatus }
    }

    fun hasDecorationNotifications(): Boolean {
        inbox.drainTo(received)
        return received.any { it.value is LineVerificationStatus || it.value is GhostDiagnostics }
    }

    override fun started(version: String) = Unit
    override fun versionReceived(version: String) = Unit
    override fun compilation(params: CompilationStatus) {
        resolved.update(params)
        record(params)
    }
    override fun symbols(params: SymbolStatus) = record(params)
    override fun lineStatus(params: LineVerificationStatus) {
        inbox.add(Event(params.uri, params.version, params))
    }
    override fun ghosts(params: GhostDiagnostics) = record(resolved.bind(params))
    override fun publishDiagnostics(params: PublishDiagnosticsParams) {
        inbox.add(Event(params.uri, params.version, params))
    }

    private fun record(update: DafnyUpdate) {
        inbox.add(Event(update.uri, update.version, update))
    }

    override fun telemetryEvent(data: Any?) = Unit
    override fun showMessage(params: MessageParams) = Unit
    override fun logMessage(params: MessageParams) = Unit
    override fun showMessageRequest(params: ShowMessageRequestParams) =
        CompletableFuture.completedFuture<MessageActionItem>(null)
}
