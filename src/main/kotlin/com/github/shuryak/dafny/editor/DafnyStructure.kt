package com.github.shuryak.dafny.editor

import com.github.shuryak.dafny.isDafnySource
import com.github.shuryak.dafny.names.foldings
import com.github.shuryak.dafny.names.parse
import com.github.shuryak.dafny.names.selections
import com.intellij.codeInsight.editorActions.ExtendWordSelectionHandler
import com.intellij.lang.ASTNode
import com.intellij.lang.folding.FoldingBuilderEx
import com.intellij.lang.folding.FoldingDescriptor
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement

/** Folds blocks and comments. TextMate has no brackets to go by, and Dafny's server doesn't offer folding. */
internal class DafnyFolding : FoldingBuilderEx(), DumbAware {
    override fun buildFoldRegions(root: PsiElement, document: Document, quick: Boolean): Array<FoldingDescriptor> {
        val source = root.containingFile?.virtualFile?.takeIf { it.isDafnySource }
        val node = root.node
        if (source == null || node == null) return FoldingDescriptor.EMPTY_ARRAY
        return parse(source).foldings().filter { (range) -> range.endOffset <= document.textLength }
            .map { (range, placeholder) -> FoldingDescriptor(node, range, null, placeholder) }.toTypedArray()
    }

    override fun getPlaceholderText(node: ASTNode): String? = null
    override fun isCollapsedByDefault(node: ASTNode) = false
}

/** Extend Selection by arguments, brackets, statements and declarations instead of the whole file at once. */
internal class DafnySelection : ExtendWordSelectionHandler, DumbAware {
    override fun canSelect(element: PsiElement) = element.containingFile?.virtualFile?.isDafnySource == true

    override fun select(element: PsiElement, text: CharSequence, offset: Int, editor: Editor): List<TextRange> {
        val file = element.containingFile?.virtualFile ?: return emptyList()
        return parse(file).selections(offset).filter { it.endOffset <= text.length }
    }
}
