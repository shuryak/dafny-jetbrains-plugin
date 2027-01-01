package com.github.shuryak.dafny.lsp

import com.github.shuryak.dafny.DAFNY_CONFIG
import com.github.shuryak.dafny.DafnyServerControl
import com.github.shuryak.dafny.isDafnyFile
import com.github.shuryak.dafny.sdk.DafnySdks
import com.github.shuryak.dafny.useVerifierLocale
import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.BaseProcessHandler
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessListener
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.ide.trustedProjects.TrustedProjectsListener
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.*
import com.intellij.ui.EditorNotifications
import org.eclipse.lsp4j.InitializeResult
import java.nio.file.Path

internal class DafnyServerController(private val project: Project) : DafnyServerControl {
    override fun restart() {
        LspClientManager.getInstance(project).stopAndRestartClientsIfNeeded(DafnyLspProvider::class.java)
        // The project file may have appeared or disappeared.
        EditorNotifications.getInstance(project).updateAllNotifications()
    }
}

/** The IDE asks for a server only when a file opens, which an untrusted project has already done. */
internal class DafnyTrustListener : TrustedProjectsListener {
    override fun onProjectTrusted(project: Project) =
        LspClientManager.getInstance(project).startClientsIfNeeded(DafnyLspProvider::class.java)
}

internal fun dafnyClients(project: Project) =
    LspClientManager.getInstance(project).getClients(DafnyLspProvider::class.java)

/** Our own answer is better than a long wait for a server that is busy with a proof. */
internal const val ANSWER_TIMEOUT_MS = 2_000

internal fun runningClient(project: Project) = dafnyClients(project).firstOrNull { it.state == LspServerState.Running }

private fun supports(file: VirtualFile) = file.isInLocalFileSystem && !file.isDirectory && isDafnyFile(file.name)

internal class DafnyLspProvider : LspIntegrationProvider {
    override fun fileOpened(
        project: Project,
        file: VirtualFile,
        clientStarter: LspIntegrationProvider.LspClientStarter,
    ) {
        if (supports(file) && TrustedProjects.isProjectTrusted(project)) {
            clientStarter.ensureClientStarted(DafnyDescriptor(project))
        }
    }
}

internal class DafnyDescriptor(project: Project) : ProjectWideLspClientDescriptor(project, "Dafny") {
    /** Whether the server has ever answered. */
    @Volatile var started = false
        private set
    /** Whether the server stopped by itself or never came up. */
    @Volatile var failed = false
        private set

    /** Files whose names the server knows. */
    private val resolved = ResolvedVersions()

    /** The client that runs this very server, not one started after a restart. */
    fun client() = dafnyClients(project).firstOrNull { it.descriptor === this }
    fun runningClient() = client()?.takeIf { it.state == LspServerState.Running }

    override fun isSupportedFile(file: VirtualFile) = supports(file)

    override fun getLanguageId(file: VirtualFile) = if (file.name == DAFNY_CONFIG) "toml" else "dafny"

    override fun createCommandLine() =
        GeneralCommandLine(DafnySdks.options(project).serverCommand())
            .useVerifierLocale()
            .withCharset(Charsets.UTF_8)
            .withWorkingDirectory(project.basePath?.let(Path::of))

    // The server listener below hears nothing about a server that never answered.
    override fun startServerProcess(): BaseProcessHandler<*> {
        val process = try {
            super.startServerProcess()
        } catch (error: ExecutionException) {
            failed()
            throw error
        }
        process.addProcessListener(object : ProcessListener {
            override fun processTerminated(event: ProcessEvent) {
                if (!started) failed()
            }
        })
        return process
    }

    private fun failed() {
        failed = true
        announce()
    }

    private fun announce() {
        EditorNotifications.getInstance(project).updateAllNotifications()
        project.messageBus.syncPublisher(DafnyStatusListener.TOPIC).statusChanged()
    }

    override val lspCustomization = DafnyCustomization()

    override val lsp4jServerClass = DafnyServer::class.java

    override fun createLsp4jClient(handler: LspServerNotificationsHandler): Lsp4jClient {
        val decorations = project.service<DafnyDecorations>()
        return DafnyClient(handler, resolved) { update -> decorations.receive(this, update) }
    }

    override val lspServerListener = object : LspServerListener {
        override fun serverInitialized(params: InitializeResult) {
            started = true
            announce()
        }

        override fun serverStopped(shutdownNormally: Boolean) {
            if (!shutdownNormally) failed()
            project.getServiceIfCreated(DafnyDecorations::class.java)?.clear(this@DafnyDescriptor)
        }
    }
}
