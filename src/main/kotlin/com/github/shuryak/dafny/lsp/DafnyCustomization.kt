package com.github.shuryak.dafny.lsp

import com.github.shuryak.dafny.dafnyProjectDirectory
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.customization.LspCodeActionsSupport
import com.intellij.platform.lsp.api.customization.LspCustomization
import com.intellij.platform.lsp.api.customization.LspDiagnosticsSupport
import com.intellij.platform.lsp.api.customization.LspFindReferencesDisabled
import com.intellij.platform.lsp.api.customization.LspIntentionAction
import com.intellij.platform.lsp.api.customization.LspRenameSupport
import com.intellij.platform.lsp.api.customization.LspWorkspaceSymbolDisabled
import com.intellij.psi.PsiFile
import com.intellij.xml.util.XmlStringUtil
import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticRelatedInformation
import org.eclipse.lsp4j.Location
import java.net.URLDecoder

/** Works around the places where Dafny's answers break the IDE's standard LSP features. */
internal class DafnyCustomization : LspCustomization() {
    override val codeActionsCustomizer = object : LspCodeActionsSupport() {
        override fun createQuickFix(lspClient: LspClient, codeAction: CodeAction) = DafnyFix(lspClient, codeAction)
        override fun createIntentionAction(lspClient: LspClient, codeAction: CodeAction) =
            DafnyFix(lspClient, codeAction)
    }

    override val diagnosticsCustomizer = object : LspDiagnosticsSupport() {
        // Diagnostic.getMessage() has another return type since 2026.3, so only the IDE may call it.
        override fun getTooltip(diagnostic: Diagnostic) =
            tooltip(getMessage(diagnostic), diagnostic.relatedInformation.orEmpty()) { location ->
                // The IDE handles such links itself.
                placeAt(location)?.let { "#navigation/${it.file.path}:${it.range.startOffset}" }
            }
    }

    // DafnyUsages asks the server too, and also finds uses in files that the server doesn't see.
    override val findReferencesCustomizer = LspFindReferencesDisabled

    // DafnySymbols finds declarations in every file of the project.
    override val workspaceSymbolCustomizer = LspWorkspaceSymbolDisabled

    // Dafny renames only inside a project and answers anything else with a stack trace. DafnyRename does the rest.
    override val renameCustomizer = object : LspRenameSupport() {
        override fun shouldRunRename(psiFile: PsiFile) = psiFile.virtualFile?.dafnyProjectDirectory != null
    }
}

/** An error with links to the places it refers to, such as the postcondition that wasn't proved. */
internal fun tooltip(
    message: String,
    related: List<DiagnosticRelatedInformation>,
    link: (Location) -> String?,
): String {
    fun escape(text: String) = text.lines().joinToString("<br>") { XmlStringUtil.escapeString(it, true) }
    val places = related.map {
        val file = URLDecoder.decode(it.location.uri.substringAfterLast('/').replace("+", "%2B"), Charsets.UTF_8)
        val place = escape("$file:${it.location.range.start.line + 1}")
        val target = link(it.location)
        (if (target == null) place else "<a href=\"${escape(target)}\">$place</a>") + " " + escape(it.message)
    }
    return XmlStringUtil.wrapInHtml((listOf(escape(message)) + places).joinToString("<br>"))
}

// Dafny drops the title when the IDE asks for the edit, so keep the one from the first answer.
internal class DafnyFix(client: LspClient, action: CodeAction) : LspIntentionAction(client, action) {
    private val title: String = action.title
    override fun getText() = title
}
