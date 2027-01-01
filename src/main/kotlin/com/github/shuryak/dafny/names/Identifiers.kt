package com.github.shuryak.dafny.names

import com.intellij.openapi.editor.Document
import com.intellij.openapi.util.TextRange

/** Characters that Dafny allows in names. */
internal fun isIdentifierPart(char: Char) =
    char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char == '_' || char == '\'' || char == '?'

/** Whether Dafny accepts [text] as the name of a new declaration. */
internal fun isIdentifier(text: String) = tokenize(text).singleOrNull()?.isName == true && !text.startsWith('_')

/**
 * The name at [offset], or the one that ends there: the IDE reports this offset
 * for the right half of the last letter.
 */
internal fun identifierAt(text: CharSequence, offset: Int): TextRange? =
    wordAt(text, offset) ?: wordAt(text, offset - 1)

private fun wordAt(text: CharSequence, offset: Int): TextRange? {
    if (offset !in text.indices || !isIdentifierPart(text[offset])) return null
    var start = offset
    var end = offset + 1
    while (start > 0 && isIdentifierPart(text[start - 1])) start--
    while (end < text.length && isIdentifierPart(text[end])) end++
    if (text[start] in '0'..'9') return null
    return TextRange(start, end)
}

/** The offset of a place that Dafny reports, counted from zero. Null if the text no longer has it. */
internal fun Document.offset(line: Int, column: Int): Int? {
    if (line !in 0 until lineCount || column < 0) return null
    val start = getLineStartOffset(line)
    return if (column > getLineEndOffset(line) - start) null else start + column
}
