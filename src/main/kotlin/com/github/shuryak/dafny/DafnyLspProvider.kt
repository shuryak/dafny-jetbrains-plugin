package com.github.shuryak.dafny

import com.github.shuryak.dafny.sdk.DafnyInstallation
import com.github.shuryak.dafny.sdk.DafnySdks
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.*
import com.intellij.ui.EditorNotifications
import java.nio.file.Path

internal class DafnyServerController(private val project: Project) : DafnyServerControl {
    override fun restart() {
        LspClientManager.getInstance(project).stopAndRestartClientsIfNeeded(DafnyLspProvider::class.java)
        // The project file may have appeared or disappeared.
        EditorNotifications.getInstance(project).updateAllNotifications()
    }
}

internal fun dafnyClients(project: Project) =
    LspClientManager.getInstance(project).getClients(DafnyLspProvider::class.java)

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
    /** The client that runs this very server, not one started after a restart. */
    fun client() = dafnyClients(project).firstOrNull { it.descriptor === this }
    fun runningClient() = client()?.takeIf { it.state == LspServerState.Running }

    override fun isSupportedFile(file: VirtualFile) = supports(file)

    override fun getLanguageId(file: VirtualFile) = if (file.name == DAFNY_CONFIG) "toml" else "dafny"

    override fun createCommandLine() =
        GeneralCommandLine(DafnyInstallation.supported(DafnySdks.options(project)).serverCommand())
            .useVerifierLocale()
            .withCharset(Charsets.UTF_8)
            .withWorkingDirectory(project.basePath?.let(Path::of))

    override val lspCustomization = DafnyCustomization()

    override val lsp4jServerClass = DafnyServer::class.java

    override fun createLsp4jClient(handler: LspServerNotificationsHandler): Lsp4jClient {
        val decorations = project.service<DafnyDecorations>()
        return DafnyClient(handler) { update -> decorations.receive(this, update) }
    }

    override val lspServerListener = object : LspServerListener {
        override fun serverStopped(shutdownNormally: Boolean) {
            project.getServiceIfCreated(DafnyDecorations::class.java)?.clear(this@DafnyDescriptor)
        }
    }
}
