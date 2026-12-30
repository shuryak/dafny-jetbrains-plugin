package com.github.shuryak.dafny

import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.fileTypes.SyntaxHighlighterFactory
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import org.jetbrains.plugins.textmate.language.syntax.lexer.TextMateElementType

// IDEA's TextMate mapping treats every variable.* as a local variable. Apply the
// scheme's field color only to the member names identified by our grammar.
internal class DafnyFieldAnnotator : Annotator, DumbAware {
    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        val file = element as? PsiFile ?: return
        val source = file.virtualFile ?: return
        if (!source.isDafnySource) return
        val text = file.viewProvider.contents
        if ('.' !in text) return
        val lexer = SyntaxHighlighterFactory.getSyntaxHighlighter(file.fileType, file.project, source)
            ?.highlightingLexer ?: return
        lexer.start(text)
        while (true) {
            ProgressManager.checkCanceled()
            val token = lexer.tokenType ?: break
            if (token is TextMateElementType && "variable.other.property.dafny".contentEquals(token.scope.scopeName)) {
                holder.newSilentAnnotation(HighlightSeverity.INFORMATION)
                    .range(TextRange(lexer.tokenStart, lexer.tokenEnd))
                    .textAttributes(DefaultLanguageHighlighterColors.INSTANCE_FIELD)
                    .create()
            }
            lexer.advance()
        }
    }
}
