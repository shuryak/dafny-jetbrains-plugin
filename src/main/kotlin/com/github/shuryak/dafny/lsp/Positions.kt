package com.github.shuryak.dafny.lsp

import com.intellij.openapi.editor.Document
import org.eclipse.lsp4j.Position

/** Null if the text no longer has this position. */
internal fun Document.offset(position: Position): Int? {
    if (position.line !in 0 until lineCount || position.character < 0) return null
    val start = getLineStartOffset(position.line)
    if (position.character > getLineEndOffset(position.line) - start) return null
    return start + position.character
}

internal fun Document.position(offset: Int): Position {
    val line = getLineNumber(offset)
    return Position(line, offset - getLineStartOffset(line))
}
