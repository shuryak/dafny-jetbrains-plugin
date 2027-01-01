package com.github.shuryak.dafny.ide

import com.github.shuryak.dafny.DafnyServerControl
import com.github.shuryak.dafny.DafnySettings
import com.github.shuryak.dafny.lsp.Verification
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.components.service
import kotlinx.coroutines.delay

internal suspend fun Scenario.checkServerFailure() {
    val editor = open("Absolute.dfy")
    editor.awaitProof(6, Verification.VERIFIED)
    check(editor.banner() == null) { "Unexpected banner: ${editor.banner()}" }
    val text = editor.document.text
    val use = text.indexOf("Absolute(-3)")
    val settings = project.service<DafnySettings>()
    val original = settings.state
    try {
        // Only this disposable IDE's own server, never another Dafny on this computer.
        val servers = ProcessHandle.current().descendants().filter { process ->
            // An emulated process has the name of the emulator, but keeps its arguments.
            " server --verify-on:" in process.info().commandLine().orElse("")
        }.toList()
        check(servers.isNotEmpty()) { "No Dafny server among the IDE's processes" }
        servers.forEach { it.destroyForcibly() }
        await("banner about the crash") { editor.banner() == "The Dafny language server stopped unexpectedly" }
        await("stopped server in the status bar") { statusBar() == "Dafny: stopped" }
        snapshot("server-banner")
        perform("Dafny.RestartServer", editor)
        editor.awaitProof(6, Verification.VERIFIED)
        await("no banner after restart") { editor.banner() == null }

        // One has no process at all, the other exits before it answers.
        for (broken in listOf(original.copy(cliPath = "$root/no-such-dafny"),
            original.copy(cliPath = "/usr/bin/false"))) {
            settings.replace(broken)
            perform("Dafny.RestartServer", editor)
            await("banner about a failed start") { editor.banner() == "The Dafny language server could not start" }
            // The plugin finds names itself.
            editor.hover("Absolute", use)
            editor.follow(use + 1)
            await("declaration without a server") { editor.caretModel.offset == text.indexOf("Absolute") }
            settings.replace(original)
            perform("Dafny.RestartServer", editor)
            editor.awaitProof(6, Verification.VERIFIED)
            await("no banner with the right settings") { editor.banner() == null }
        }
    } finally {
        if (settings.state != original) {
            settings.replace(original)
            project.messageBus.syncPublisher(DafnyServerControl.TOPIC).restart()
        }
    }
}

/** Opens a file in safe mode and trusts the project without touching the editor. */
internal suspend fun Scenario.checkTrust() {
    val everything = "idea.trust.all.projects"
    val original = System.clearProperty(everything)
    try {
        TrustedProjects.setProjectTrusted(project, false)
        project.messageBus.syncPublisher(DafnyServerControl.TOPIC).restart()
        val editor = open("Absolute.dfy")
        delay(1_000)
        check(client == null) { "A server runs in safe mode" }
        TrustedProjects.setProjectTrusted(project, true)
        editor.awaitProof(6, Verification.VERIFIED)
    } finally {
        TrustedProjects.setProjectTrusted(project, true)
        original?.let { System.setProperty(everything, it) }
    }
}
