package com.github.shuryak.dafny.editor

import com.github.shuryak.dafny.DAFNY_CONFIG
import com.intellij.codeInsight.AutoPopupController
import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.InsertHandler
import com.intellij.codeInsight.completion.InsertionContext
import com.intellij.codeInsight.completion.PrioritizedLookupElement
import com.intellij.codeInsight.lookup.CharFilter
import com.intellij.codeInsight.lookup.Lookup
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.openapi.project.DumbAware

private const val OPTIONS = "[options]"

/** Completes dfyconfig.toml in any IDE. GoLand, for one, has no TOML plugin. */
internal class ProjectOptionCompletion : CompletionContributor(), DumbAware {
    override fun fillCompletionVariants(parameters: CompletionParameters, result: CompletionResultSet) {
        if (parameters.originalFile.virtualFile?.name != DAFNY_CONFIG) return
        val text = parameters.editor.document.immutableCharSequence
        val offset = parameters.offset
        val place = configPlace(text, offset) ?: return
        val matching = result.withPrefixMatcher(text.substring(place.start, offset))
        val options = projectOptions(text, place)
        val elements = when (place) {
            is ConfigPlace.Key -> options.mapIndexed { index, option ->
                // Keep the order of the list, where the common options come first.
                PrioritizedLookupElement.withPriority(key(option), -index.toDouble())
            } + listOfNotNull(section().takeIf { place.section.isEmpty() && OPTIONS !in text })
            is ConfigPlace.Value -> options.flatMap { option ->
                option.values.mapNotNull { value(option, it, place.quoted) }
            }
        }
        if (elements.isEmpty()) return
        elements.forEach(matching::addElement)
        result.stopHere()
    }

    private fun key(option: ProjectOption) = LookupElementBuilder.create(option.name)
        .withTailText("  ${option.description}", true).withInsertHandler(KeyHandler(option))

    private fun section() = LookupElementBuilder.create(OPTIONS).withLookupString("options")
        .withTailText("  options of the dafny command", true)
        .withInsertHandler { context, _ ->
            // The editor may have closed the bracket already.
            val (document, tail) = context.run { document to tailOffset }
            if (document.immutableCharSequence.startsWith("]", tail)) document.deleteString(tail, tail + 1)
        }

    private fun value(option: ProjectOption, value: String, quoted: Boolean): LookupElement? {
        if (option.kind == ProjectOption.Kind.FLAG) return LookupElementBuilder.create(value).takeIf { !quoted }
        return if (quoted) LookupElementBuilder.create(value)
        else LookupElementBuilder.create("\"$value\"").withLookupString(value)
    }
}

/** Adds the equals sign and what surrounds a value of this kind. */
private class KeyHandler(private val option: ProjectOption) : InsertHandler<LookupElement> {
    override fun handleInsert(context: InsertionContext, item: LookupElement) {
        val document = context.document
        val tail = context.tailOffset
        val end = document.getLineEndOffset(document.getLineNumber(tail))
        val rest = document.immutableCharSequence.subSequence(tail, end)
        if ('=' in rest) return
        if (context.completionChar == '=') context.setAddCompletionChar(false)
        val (before, after) = when (option.kind) {
            ProjectOption.Kind.LIST -> "[\"" to "\"]"
            ProjectOption.Kind.TEXT -> "\"" to "\""
            else -> "" to ""
        }
        document.insertString(tail, " = $before$after")
        context.editor.caretModel.moveToOffset(tail + 3 + before.length)
        if (option.values.isEmpty()) return
        AutoPopupController.getInstance(context.project).scheduleAutoPopup(context.editor)
    }
}

/** A dash is part of an option name and must not close the popup. */
internal class ProjectOptionCharFilter : CharFilter() {
    override fun acceptChar(char: Char, prefixLength: Int, lookup: Lookup): Result? =
        if (char == '-' && lookup.psiFile?.virtualFile?.name == DAFNY_CONFIG) Result.ADD_TO_PREFIX else null
}
