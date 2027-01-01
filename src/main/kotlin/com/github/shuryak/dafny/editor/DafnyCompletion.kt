package com.github.shuryak.dafny.editor

import com.github.shuryak.dafny.isDafnySource
import com.github.shuryak.dafny.names.Suggestion
import com.github.shuryak.dafny.names.SymbolKind
import com.github.shuryak.dafny.names.isIdentifierPart
import com.github.shuryak.dafny.names.parameterText
import com.github.shuryak.dafny.names.suggest
import com.github.shuryak.dafny.names.typeText
import com.intellij.codeInsight.AutoPopupController
import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.completion.InsertHandler
import com.intellij.codeInsight.completion.InsertionContext
import com.intellij.codeInsight.completion.PrioritizedLookupElement
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.icons.AllIcons
import com.intellij.openapi.project.DumbAware
import javax.swing.Icon

/**
 * Suggests names in scope and members. Dafny completes only attributes and members of classes,
 * so the server is asked only where this contributor has nothing to offer.
 */
internal class DafnyCompletion : CompletionContributor(), DumbAware {
    override fun fillCompletionVariants(parameters: CompletionParameters, result: CompletionResultSet) {
        if (parameters.completionType != CompletionType.BASIC) return
        val file = parameters.originalFile.virtualFile?.takeIf { it.isDafnySource } ?: return
        val text = parameters.editor.document.immutableCharSequence
        val offset = parameters.offset
        val suggestions = suggest(parameters.editor.project ?: return, file, offset)
        if (suggestions.isEmpty()) return
        var start = offset
        while (start > 0 && isIdentifierPart(text[start - 1])) start--
        val bare = text.subSequence(0, start).trimEnd().let { it.endsWith("reveal") || it.endsWith("hide") }
        val matching = result.withPrefixMatcher(text.substring(start, offset))
        for (suggestion in suggestions) matching.addElement(element(suggestion, bare))
        // The rest would repeat these names or offer every word in the file.
        result.stopHere()
    }

    private fun element(suggestion: Suggestion, bare: Boolean): LookupElement {
        val symbol = suggestion.symbol
        val argument = suggestion.role == Suggestion.Role.ARGUMENT
        val parameters = symbol?.parameterText?.takeIf { !argument && !suggestion.text.endsWith('?') }
        val icon = symbol?.let { icon(it.kind, it.keyword) }
        val element = LookupElementBuilder.create(suggestion, suggestion.text)
            .withIcon(icon ?: AllIcons.Nodes.Property.takeIf { suggestion.type != null })
            .withBoldness(suggestion.role == Suggestion.Role.KEYWORD)
            .withTailText(if (argument) " :=" else parameters, true)
            .withTypeText(suggestion.type ?: if (suggestion.text.endsWith('?')) "bool" else symbol?.typeText)
            .withInsertHandler(when {
                argument -> ArgumentHandler
                parameters != null && !bare -> CallHandler(parameters != "()")
                else -> null
            })
        return PrioritizedLookupElement.withPriority(element, suggestion.role.ordinal.toDouble())
    }

    private fun icon(kind: SymbolKind, keyword: String): Icon = when (kind) {
        SymbolKind.MODULE, SymbolKind.IMPORT, SymbolKind.EXPORT -> AllIcons.Nodes.Package
        SymbolKind.TYPE -> if (keyword == "trait") AllIcons.Nodes.Interface else AllIcons.Nodes.Class
        SymbolKind.CONSTRUCTOR -> AllIcons.Nodes.Enum
        SymbolKind.FIELD -> AllIcons.Nodes.Field
        SymbolKind.CALLABLE ->
            if (keyword == "function" || keyword == "predicate") AllIcons.Nodes.Function else AllIcons.Nodes.Method
        SymbolKind.LOCAL, SymbolKind.LABEL -> AllIcons.Nodes.Variable
    }
}

private object ArgumentHandler : InsertHandler<LookupElement> {
    override fun handleInsert(context: InsertionContext, item: LookupElement) {
        context.document.insertString(context.tailOffset, " := ")
        context.editor.caretModel.moveToOffset(context.tailOffset)
    }
}

/** Adds the brackets of a call and leaves the caret inside if there is something to pass. */
private class CallHandler(private val arguments: Boolean) : InsertHandler<LookupElement> {
    override fun handleInsert(context: InsertionContext, item: LookupElement) {
        val tail = context.tailOffset
        val text = context.document.immutableCharSequence
        val existing = tail < text.length && (text[tail] == '(' || text[tail] == '<')
        if (context.completionChar == '(') context.setAddCompletionChar(false)
        if (!existing) context.document.insertString(tail, "()")
        else if (text[tail] == '<') return
        context.editor.caretModel.moveToOffset(tail + if (arguments || existing) 1 else 2)
        if (arguments) AutoPopupController.getInstance(context.project).autoPopupParameterInfo(context.editor, null)
    }
}
