package com.github.shuryak.dafny.lsp

import com.github.shuryak.dafny.names.offset
import com.intellij.openapi.editor.Document
import org.eclipse.lsp4j.Position

internal fun Document.offset(position: Position) = offset(position.line, position.character)

internal fun Document.position(offset: Int): Position {
    val line = getLineNumber(offset)
    return Position(line, offset - getLineStartOffset(line))
}
