package com.github.shuryak.dafny

import com.intellij.openapi.util.TextRange

internal fun identifierAt(text: CharSequence, offset: Int): TextRange? {
    fun part(c: Char) = c.isLetterOrDigit() || c == '_' || c == '\'' || c == '?'
    if (offset !in text.indices || !part(text[offset])) return null
    var start = offset
    var end = offset + 1
    while (start > 0 && part(text[start - 1])) start--
    while (end < text.length && part(text[end])) end++
    if (text[start].isDigit()) return null
    return TextRange(start, end)
}
