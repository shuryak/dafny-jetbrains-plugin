package com.github.shuryak.dafny.lsp

import com.github.shuryak.dafny.isDafnySource
import com.github.shuryak.dafny.names.Description
import com.github.shuryak.dafny.names.describe
import com.intellij.lang.documentation.DocumentationMarkup
import com.intellij.model.Pointer
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.documentation.DocumentationResult
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.documentation.DocumentationTargetProvider
import com.intellij.platform.backend.presentation.TargetPresentation
import com.intellij.psi.PsiFile
import org.eclipse.lsp4j.HoverParams

/** What Dafny says about every name in a file with an error. Sometimes it still describes the name. */
private const val NO_ANSWER = "No hover information available"

/** Describes names that Dafny can't. The IDE offers the answers of all providers, so this one asks the server first. */
internal class DafnyDocumentationProvider : DocumentationTargetProvider {
    override fun documentationTargets(file: PsiFile, offset: Int): List<DocumentationTarget> {
        val source = file.virtualFile?.takeIf { it.isDafnySource } ?: return emptyList()
        if (isKnownToServer(file, source, offset)) return emptyList()
        return listOfNotNull(describe(file.project, source, offset)).map { DafnyDocumentation(file.project, it) }
    }

    private fun isKnownToServer(file: PsiFile, source: VirtualFile, offset: Int): Boolean {
        val client = runningClient(file.project) ?: return false
        val position = file.viewProvider.document?.position(offset) ?: return false
        val params = HoverParams(client.getDocumentIdentifier(source), position)
        val hover = client.sendRequestSync(ANSWER_TIMEOUT_MS) { it.textDocumentService.hover(params) } ?: return false
        return !hover.contents.toString().contains(NO_ANSWER)
    }
}

private class DafnyDocumentation(
    private val project: Project, private val description: Description,
) : DocumentationTarget {
    override fun createPointer() = Pointer.hardPointer(this)

    override fun computePresentation() = TargetPresentation.builder(description.place.name)
        .locationText(description.place.file.name).presentation()

    override val navigatable
        get() = OpenFileDescriptor(project, description.place.file, description.place.range.startOffset)

    override fun computeDocumentationHint() = html()
    override fun computeDocumentation() = DocumentationResult.documentation(html())

    private fun html() = buildString {
        append(DocumentationMarkup.DEFINITION_START).append(StringUtil.escapeXmlEntities(description.header))
            .append(DocumentationMarkup.DEFINITION_END)
        if (description.documentation.isEmpty()) return@buildString
        val text = StringUtil.escapeXmlEntities(description.documentation).replace("\n\n", "<p>")
        append(DocumentationMarkup.CONTENT_START).append(text).append(DocumentationMarkup.CONTENT_END)
    }
}
