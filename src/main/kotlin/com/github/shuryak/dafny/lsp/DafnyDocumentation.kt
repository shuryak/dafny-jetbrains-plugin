package com.github.shuryak.dafny.lsp

import com.github.shuryak.dafny.isDafnySource
import com.github.shuryak.dafny.names.Description
import com.github.shuryak.dafny.names.describe
import com.intellij.lang.documentation.DocumentationMarkup
import com.intellij.model.Pointer
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.backend.documentation.DocumentationResult
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.documentation.DocumentationTargetProvider
import com.intellij.platform.backend.presentation.TargetPresentation
import com.intellij.psi.PsiFile

/** Describes names in files that Dafny can't resolve. For the rest the server answers, and the IDE would show both. */
internal class DafnyDocumentationProvider : DocumentationTargetProvider {
    override fun documentationTargets(file: PsiFile, offset: Int): List<DocumentationTarget> {
        val source = file.virtualFile?.takeIf { it.isDafnySource } ?: return emptyList()
        val server = runningClient(file.project)?.descriptor as? DafnyDescriptor
        if (server != null && server.getFileUri(source) in server.resolved) return emptyList()
        return listOfNotNull(describe(file.project, source, offset)).map { DafnyDocumentation(file.project, it) }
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
