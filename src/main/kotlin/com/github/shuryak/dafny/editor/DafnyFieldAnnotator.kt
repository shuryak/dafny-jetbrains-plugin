package com.github.shuryak.dafny.editor

import com.github.shuryak.dafny.isDafnySource
import com.github.shuryak.dafny.names.parse
import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile

/** Gives fields their color from the scheme. TextMate shows every variable as a local one. */
internal class DafnyFieldAnnotator : Annotator, DumbAware {
    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        val file = (element as? PsiFile)?.virtualFile?.takeIf { it.isDafnySource } ?: return
        val source = parse(file)
        for (index in source.tokens.indices.filter(source::isField)) {
            val name = source.tokens[index]
            holder.newSilentAnnotation(HighlightSeverity.INFORMATION).range(TextRange(name.start, name.end))
                .textAttributes(DafnyColors.FIELD).create()
        }
    }
}
