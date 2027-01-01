package com.github.shuryak.dafny.lsp

import com.github.shuryak.dafny.names.identifierAt
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import org.eclipse.lsp4j.Position

/** Icons beside declarations. One line has one icon, which moves with the name of its declaration. */
internal class ProofIcons(private val editor: Editor) {
    private class Tracked(val marker: RangeHighlighter, val name: String) {
        val icon get() = marker.gutterIconRenderer as StatusIcon

        fun show(icon: StatusIcon) {
            if (marker.gutterIconRenderer != icon) marker.gutterIconRenderer = icon
        }
    }

    private val document = editor.document
    private val tracked = mutableMapOf<Int, Tracked>()

    val current: Map<Int, StatusIcon> get() = tracked.mapValues { it.value.icon }

    fun show(icons: Map<Int, StatusIcon>) {
        tracked.entries.removeIf { (line, item) ->
            val remove = line !in icons || !item.marker.isValid
            if (remove) item.marker.dispose()
            remove
        }
        for ((line, icon) in icons) {
            val start = document.offset(Position(line, icon.column))
            val range = start?.let { identifierAt(document.charsSequence, it) }
            if (range == null) {
                tracked.remove(line)?.marker?.dispose()
                continue
            }
            val old = tracked[line]?.marker
            val kept = old?.takeIf { it.startOffset == range.startOffset && it.endOffset == range.endOffset }
            if (kept == null) old?.dispose()
            val marker = kept ?: editor.markupModel.addRangeHighlighter(
                range.startOffset, range.endOffset,
                HighlighterLayer.ADDITIONAL_SYNTAX, null, HighlighterTargetArea.EXACT_RANGE
            )
            tracked[line] = Tracked(marker, document.getText(range)).apply { show(icon) }
        }
    }

    /**
     * Range highlighters track insertions and deletions. Keep surviving names in their new positions
     * but never allow a click to verify an obsolete position.
     */
    fun edited() {
        val old = tracked.values.toList()
        tracked.clear()
        for (item in old) {
            val marker = item.marker
            if (!marker.isValid || marker.endOffset - marker.startOffset != item.name.length ||
                !document.charsSequence.regionMatches(marker.startOffset, item.name, 0, item.name.length)
            ) {
                marker.dispose()
                continue
            }
            val start = document.position(marker.startOffset)
            item.show(item.icon.copy(line = start.line, column = start.character, outdated = true))
            tracked.put(start.line, item)?.marker?.dispose()
        }
    }

    fun expire() = tracked.values.forEach { it.show(it.icon.copy(outdated = true)) }

    fun dispose() = tracked.values.forEach { it.marker.dispose() }
}
