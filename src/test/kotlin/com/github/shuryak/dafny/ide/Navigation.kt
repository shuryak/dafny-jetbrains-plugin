package com.github.shuryak.dafny.ide

import com.github.shuryak.dafny.lsp.Verification
import com.intellij.ide.IdeEventQueue
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.MouseShortcut
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.keymap.KeymapManager
import com.intellij.openapi.ui.popup.util.PopupUtil
import kotlinx.coroutines.delay
import java.awt.event.MouseEvent
import javax.swing.JTable

internal fun Editor.move(offset: Int, modifiers: Int) {
    val point = logicalPositionToXY(offsetToLogicalPosition(offset))
    contentComponent.dispatchEvent(MouseEvent(contentComponent, MouseEvent.MOUSE_MOVED,
        System.currentTimeMillis(), modifiers, point.x, point.y + lineHeight / 2, 0, false))
}

/** Links of the plugin and of the IDE itself, which draws its own without a color key. */
internal fun Editor.links() = markupModel.allHighlighters.filter { it.isValid && it.layer == HighlighterLayer.HYPERLINK }

/** Cmd/Ctrl-click that goes through the event queue and the keymap of the IDE. */
internal fun Editor.follow(offset: Int) {
    val point = logicalPositionToXY(offsetToLogicalPosition(offset))
    for (id in listOf(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) {
        IdeEventQueue.getInstance().postEvent(MouseEvent(contentComponent, id, System.currentTimeMillis(),
            navigationShortcut().modifiers, point.x + 1, point.y + lineHeight / 2, 1, false, MouseEvent.BUTTON1))
    }
}

internal fun navigationShortcut() = KeymapManager.getInstance().activeKeymap
    .getShortcuts(IdeActions.ACTION_GOTO_DECLARATION).filterIsInstance<MouseShortcut>()
    .first { it.button == MouseEvent.BUTTON1 && it.clickCount == 1 }

internal suspend fun Editor.hover(name: String, offset: Int, at: Int = offset + 1) {
    check(offset >= 0 && document.text.startsWith(name, offset))
    await("link on $name at $offset") {
        // Scrolling or the real pointer can hide the link. A hand never holds the mouse still either.
        move(at, navigationShortcut().modifiers)
        links().singleOrNull()?.let { it.startOffset == offset && it.endOffset == offset + name.length } == true
    }
    // The IDE answers later than the plugin, and every move cancels its search.
    delay(500)
    val others = links().filter { it.startOffset != offset || it.endOffset != offset + name.length }
    check(others.isEmpty()) { "Links around $name at $offset: ${others.map { it.startOffset to it.endOffset }}" }
}

internal suspend fun Scenario.checkNavigation() {
    val editor = open("Absolute.dfy")
    editor.awaitProof(6, Verification.VERIFIED)
    val text = editor.document.text
    val origin = text.indexOf("Absolute(-3)")
    editor.hover("Absolute", origin)
    editor.move(origin, 0)
    await("release of navigation modifier") { editor.links().isEmpty() }
    editor.hover("Absolute", text.indexOf("Absolute"))
    editor.move(origin, 0)
    check(editor.links().isEmpty())

    // Move away before the asynchronous definition lookup can paint its answer.
    editor.move(origin + 1, navigationShortcut().modifiers)
    editor.move(origin + "Absolute".length, navigationShortcut().modifiers)
    editor.hover("Check", text.indexOf("Check"))
    editor.move(origin, 0)
    check(editor.links().isEmpty())

    editor.caretModel.moveToOffset(origin + 2)
    perform(IdeActions.ACTION_GOTO_DECLARATION, editor)
    await("same-file definition") { editor.caretModel.offset == text.indexOf("Absolute") }
    perform(IdeActions.ACTION_GOTO_BACK, editor)
    await("same-file Back") { manager.selectedTextEditor === editor && editor.caretModel.offset == origin + 2 }

    val caller = open("navigation/Caller.dfy")
    caller.awaitProof(2, Verification.VERIFIED)
    val call = caller.document.text.indexOf("Twice")
    caller.hover("Twice", call)
    caller.move(call, 0)
    caller.caretModel.moveToOffset(call + 1)
    perform(IdeActions.ACTION_GOTO_DECLARATION, caller)
    val target = file("navigation/Definitions.dfy")
    await("target in included file") {
        manager.selectedEditor?.file == target && manager.selectedTextEditor?.let {
            it.caretModel.offset == it.document.text.indexOf("Twice")
        } == true
    }
    perform(IdeActions.ACTION_GOTO_BACK, checkNotNull(manager.selectedTextEditor))
    await("Back to original file, editor and offset") {
        manager.selectedTextEditor === caller && caller.caretModel.offset == call + 1
    }
}

internal suspend fun Scenario.checkUsagePopup() {
    val editor = open("Usages.dfy")
    editor.awaitProof(1, Verification.VERIFIED)
    val text = editor.document.text
    val visited = mutableSetOf<Int>()
    for (caller in 0..1) {
        editor.contentComponent.requestFocusInWindow()
        await("editor focus before Show Usages") { focus === editor.contentComponent }
        val declaration = text.indexOf("Increment(x")
        if (caller == 0) {
            editor.caretModel.moveToOffset(declaration + 2)
            perform(IdeActions.ACTION_GOTO_DECLARATION, editor)
        } else {
            editor.hover("Increment", declaration)
            editor.follow(declaration + 2)
        }
        await("usage popup with two callers") { (focus as? JTable)?.rowCount in 2..3 }
        val table = focus as JTable
        val popup = checkNotNull(PopupUtil.getPopupContainerFor(table))
        try {
            // Some platform builds include the declaration as the first usage.
            val row = table.rowCount - 2 + caller
            table.setRowSelectionInterval(row, row)
            await("usage row $row selected") { table.selectedRow == row && focus === table }
            check(popup.isVisible && manager.selectedTextEditor === editor)
            if (caller == 0) table.enter() else table.doubleClick(table.getCellRect(row, 0, true))
            await("usage destination after ${if (caller == 0) "Enter" else "double click"}") {
                !popup.isVisible && manager.selectedTextEditor === editor &&
                    editor.caretModel.logicalPosition.line in setOf(9, 16)
            }
            visited.add(editor.caretModel.logicalPosition.line)
        } finally {
            if (popup.isVisible) popup.cancel()
        }
    }
    check(visited == setOf(9, 16)) { "Did not navigate to both calls: $visited" }
}
