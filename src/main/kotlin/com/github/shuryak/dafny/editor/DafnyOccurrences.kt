package com.github.shuryak.dafny.editor

import com.github.shuryak.dafny.isDafnySource
import com.github.shuryak.dafny.names.findOccurrences
import com.github.shuryak.dafny.names.identifierAt
import com.intellij.codeInsight.highlighting.HighlightUsagesHandlerBase
import com.intellij.codeInsight.highlighting.HighlightUsagesHandlerFactory
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.util.Consumer

/** Highlights the uses of the name at the caret. The server of Dafny doesn't offer it. */
internal class DafnyOccurrencesFactory : HighlightUsagesHandlerFactory, DumbAware {
    override fun createHighlightUsagesHandler(editor: Editor, file: PsiFile): HighlightUsagesHandlerBase<*>? {
        val source = file.virtualFile?.takeIf { it.isDafnySource } ?: return null
        val name = identifierAt(editor.document.immutableCharSequence, editor.caretModel.offset) ?: return null
        return DafnyOccurrences(editor, file, source, name.startOffset)
    }
}

private class DafnyOccurrences(
    editor: Editor, file: PsiFile, private val source: VirtualFile, private val offset: Int,
) : HighlightUsagesHandlerBase<PsiFile>(editor, file), DumbAware {
    override fun getTargets() = listOf(myFile)

    override fun selectTargets(targets: List<PsiFile>, selectionConsumer: Consumer<in List<PsiFile>>) =
        selectionConsumer.consume(targets)

    override fun computeUsages(targets: List<PsiFile>) {
        myReadUsages += findOccurrences(myFile.project, source, offset)
    }
}
