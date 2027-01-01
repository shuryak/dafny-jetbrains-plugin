package com.github.shuryak.dafny.lsp

import com.github.shuryak.dafny.DAFNY_CONFIG
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.customization.LspCodeActionsSupport
import com.intellij.platform.lsp.api.customization.LspCustomization
import com.intellij.platform.lsp.api.customization.LspFindReferencesDisabled
import com.intellij.platform.lsp.api.customization.LspIntentionAction
import com.intellij.platform.lsp.api.customization.LspRenameSupport
import com.intellij.psi.PsiFile
import org.eclipse.lsp4j.CodeAction

/** Works around the places where Dafny's answers break the IDE's standard LSP features. */
internal class DafnyCustomization : LspCustomization() {
    override val codeActionsCustomizer = object : LspCodeActionsSupport() {
        override fun createQuickFix(lspClient: LspClient, codeAction: CodeAction) = DafnyFix(lspClient, codeAction)
        override fun createIntentionAction(lspClient: LspClient, codeAction: CodeAction) =
            DafnyFix(lspClient, codeAction)
    }

    // DafnyUsages asks the server too, and also finds uses in files that the server doesn't see.
    override val findReferencesCustomizer = LspFindReferencesDisabled

    // Dafny renames only inside a project and answers anything else with a stack trace.
    override val renameCustomizer = object : LspRenameSupport() {
        override fun shouldRunRename(psiFile: PsiFile): Boolean {
            val directories = generateSequence(psiFile.virtualFile?.parent) { it.parent }
            return directories.any { it.findChild(DAFNY_CONFIG) != null }
        }
    }
}

// Dafny drops the title when the IDE asks for the edit, so keep the one from the first answer.
internal class DafnyFix(client: LspClient, action: CodeAction) : LspIntentionAction(client, action) {
    private val title: String = action.title
    override fun getText() = title
}
