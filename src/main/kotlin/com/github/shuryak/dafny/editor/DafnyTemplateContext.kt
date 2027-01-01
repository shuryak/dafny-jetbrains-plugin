package com.github.shuryak.dafny.editor

import com.github.shuryak.dafny.isDafnySource
import com.github.shuryak.dafny.names.Source
import com.github.shuryak.dafny.names.TokenKind
import com.intellij.codeInsight.template.TemplateActionContext
import com.intellij.codeInsight.template.TemplateContextType

/** Live templates work in Dafny code but not inside comments and strings. */
internal class DafnyTemplateContext : TemplateContextType("Dafny") {
    override fun isInContext(context: TemplateActionContext): Boolean {
        val file = context.file
        if (file.originalFile.virtualFile?.isDafnySource != true) return false
        return isCode(file.viewProvider.contents, context.startOffset)
    }
}

internal fun isCode(text: CharSequence, offset: Int): Boolean {
    val source = Source("", text)
    if (source.commentAt(offset) != null) return false
    val token = source.tokens.getOrNull(source.indexAt(offset - 1)) ?: return true
    return token.kind != TokenKind.LITERAL || offset >= token.end
}
