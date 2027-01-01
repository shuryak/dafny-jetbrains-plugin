package com.github.shuryak.dafny.editor

import com.github.shuryak.dafny.isDafnySource
import com.github.shuryak.dafny.names.Source
import com.github.shuryak.dafny.names.TokenKind
import com.intellij.application.options.CodeStyle
import com.intellij.codeInsight.editorActions.enter.EnterHandlerDelegate
import com.intellij.codeInsight.editorActions.enter.EnterHandlerDelegate.Result
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.editor.actionSystem.EditorActionHandler
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Ref
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.psi.codeStyle.CodeStyleSettings
import com.intellij.psi.codeStyle.CommonCodeStyleSettings.IndentOptions
import com.intellij.psi.codeStyle.FileIndentOptionsProvider

/** Indents like the rest of the file, or by two spaces like the formatter of Dafny. `.editorconfig` wins over both. */
internal class DafnyIndent : FileIndentOptionsProvider() {
    override fun getIndentOptions(project: Project, settings: CodeStyleSettings, file: VirtualFile): IndentOptions? {
        if (!file.isDafnySource) return null
        val unit = FileDocumentManager.getInstance().getDocument(file)?.let { indentUnit(it.immutableCharSequence) }
        return IndentOptions().apply {
            USE_TAB_CHARACTER = unit == "\t"
            INDENT_SIZE = unit?.length?.takeIf { it > 1 } ?: if (USE_TAB_CHARACTER) TAB_SIZE else 2
            CONTINUATION_INDENT_SIZE = INDENT_SIZE
        }
    }
}

private val FIRST_BLOCK = Regex("""\{[ \t]*(?://.*)?\n(?:[ \t]*\n)*(\t| {2,4}| {8})(?=\S)""")

/** The indent in the first block of a source. */
internal fun indentUnit(text: CharSequence) = FIRST_BLOCK.find(text)?.groupValues?.get(1)

/** TextMate only repeats the indent of the previous line, so blocks and comments are continued here. */
internal class DafnyEnter : EnterHandlerDelegate {
    override fun preprocessEnter(
        file: PsiFile, editor: Editor, caretOffset: Ref<Int>, caretAdvance: Ref<Int>,
        dataContext: DataContext, originalHandler: EditorActionHandler?,
    ): Result {
        if (file.virtualFile?.isDafnySource != true || editor.selectionModel.hasSelection()) return Result.Continue
        val options = CodeStyle.getIndentOptions(file)
        val unit = if (options.USE_TAB_CHARACTER) "\t" else " ".repeat(options.INDENT_SIZE)
        val offset = caretOffset.get()
        val added = lineBreak(editor.document.immutableCharSequence, offset, unit) ?: return Result.Continue
        editor.document.replaceString(offset, added.end, added.before + added.after)
        editor.caretModel.moveToOffset(offset + added.before.length)
        editor.scrollingModel.scrollToCaret(ScrollType.RELATIVE)
        return Result.Stop
    }
}

/** What replaces the text from the caret to [end]. The caret moves between [before] and [after]. */
internal class LineBreak(val before: String, val after: String, val end: Int)

/** The line break to type at [offset], or null if the next line only needs the same indent. */
internal fun lineBreak(text: CharSequence, offset: Int, unit: String): LineBreak? {
    val source = Source("", text)
    val start = text.lastIndexOf('\n', offset - 1) + 1
    val indent = indentAt(text, start)
    val end = text.skipSpaces(offset)
    val rest = text.subSequence(end, text.indexOf('\n', end).let { if (it < 0) text.length else it })
    fun next(before: String, after: String = "") = LineBreak("\n$before", after, end)

    val comment = source.commentAt(offset)
    if (comment != null && text.startsWith("/*", comment.first)) {
        val first = comment.first >= start
        // A comment without stars stays as it is.
        if (!first && text[start + indent.length] != '*') return null
        val stars = if (first) "$indent " else indent
        val opened = text.subSequence(comment.first, offset).all { it == '/' || it == '*' }
        val closed = comment.last - comment.first >= 3 && text.startsWith("*/", comment.last - 1)
        return when {
            opened && rest.startsWith("*/") -> next("$stars* ", "\n$stars")
            opened && rest.isEmpty() && !closed -> next("$stars* ", "\n$stars*/")
            rest.startsWith("*/") -> next(stars)
            else -> next("$stars* ")
        }
    }
    if (comment != null && rest.isNotEmpty()) {
        return next(indent + text.subSequence(comment.first, offset).takeWhile { it == '/' } + " ")
    }

    val touched = source.tokens.getOrNull(source.indexAt(offset - 1))
    if (touched?.kind == TokenKind.LITERAL && offset < touched.end) return null
    val code = text.subSequence(start, comment?.first ?: offset).trimEnd()
    if (code.endsWith("*/")) {
        val ended = source.commentAt(start + code.length - 1) ?: return null
        return next(indentAt(text, text.lastIndexOf('\n', ended.first) + 1))
    }
    val closing = source.indexAt(end).takeIf { source.text(it) in CLOSERS }
    val opens = code.lastOrNull() in OPENERS
    return when {
        opens && closing != null && source.text(closing).first() == CLOSERS_OF[code.last()] ->
            next(indent + unit, "\n$indent")
        opens || code.endsWith("=>") -> next(indent + unit)
        closing != null && source.pair[closing] >= 0 -> {
            val opening = source.tokens[source.pair[closing]].start
            next(indentAt(text, text.lastIndexOf('\n', opening) + 1))
        }
        else -> null
    }
}

private val CLOSERS_OF = mapOf('{' to '}', '(' to ')', '[' to ']')
private val OPENERS = CLOSERS_OF.keys
private val CLOSERS = CLOSERS_OF.values.map(Char::toString).toSet()

private fun indentAt(text: CharSequence, start: Int) = text.subSequence(start, text.skipSpaces(start)).toString()

private fun CharSequence.skipSpaces(from: Int): Int {
    var at = from
    while (at < length && (this[at] == ' ' || this[at] == '\t')) at++
    return at
}
