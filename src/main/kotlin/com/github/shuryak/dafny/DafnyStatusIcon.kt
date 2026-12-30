package com.github.shuryak.dafny

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.DumbAware
import com.intellij.platform.lsp.api.LspServerState
import kotlinx.coroutines.launch
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.TextDocumentPositionParams

internal data class StatusIcon(
    val state: Verification,
    val line: Int,
    val column: Int,
    val version: Int,
    val outdated: Boolean = false,
) : GutterIconRenderer(), DumbAware {
    private val pending get() = state == Verification.PENDING

    override fun isNavigateAction() = !outdated

    override fun getTooltipText() = if (outdated) {
        "Dafny — Awaiting current results. Previous status: ${state.message}"
    } else {
        "Dafny — ${state.message}. " +
            if (pending) "Click to cancel and show results" else "Click to verify and show results"
    }

    override fun getClickAction() = if (outdated) null else gutterAction { event ->
        val project = event.project ?: return@gutterAction
        val editor = event.getData(CommonDataKeys.EDITOR) ?: return@gutterAction
        val file = FileDocumentManager.getInstance().getFile(editor.document) ?: return@gutterAction
        val client = dafnyClients(project).firstOrNull { it.state == LspServerState.Running } ?: return@gutterAction
        if (client.getDocumentVersion(editor.document) != version) return@gutterAction
        project.service<DafnyDecorations>().showResults(editor, file.path, line, column)
        val params = TextDocumentPositionParams(client.getDocumentIdentifier(file), Position(line, column))
        event.coroutineScope.launch {
            client.sendRequest { server ->
                server as DafnyServer
                if (pending) server.cancelVerifySymbol(params) else server.verifySymbol(params)
            }
        }
    }

    override fun getAccessibleName() = tooltipText
    override fun getIcon() = if (outdated) Verification.STALE.icon() else state.icon()
}

internal fun Verification.icon() = when (this) {
    Verification.STALE -> AllIcons.RunConfigurations.TestNotRan
    Verification.PENDING -> AllIcons.Process.Step_passive
    Verification.VERIFIED -> AllIcons.General.InspectionsOK
    Verification.FAILED -> AllIcons.General.InspectionsError
}
