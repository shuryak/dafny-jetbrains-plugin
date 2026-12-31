package com.github.shuryak.dafny.lsp

import com.github.shuryak.dafny.isDafnySource
import com.github.shuryak.dafny.names.findPlaces
import com.github.shuryak.dafny.names.identifierAt
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.*
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseEventArea
import com.intellij.openapi.editor.event.EditorMouseListener
import com.intellij.openapi.editor.event.EditorMouseMotionListener
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.keymap.KeymapManager
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import kotlinx.coroutines.*
import org.eclipse.lsp4j.DefinitionParams
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.LocationLink
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.jsonrpc.messages.Either
import java.awt.Cursor
import java.awt.event.*

internal enum class DefinitionKind { REFERENCE, DECLARATION }

internal fun definitionKind(
    response: Either<out List<Location>, out List<LocationLink>>,
    uri: String,
    start: Position,
): DefinitionKind? {
    val targets = response.left?.map { it.uri to it.range.start }
        ?: response.right.map { it.targetUri to it.targetSelectionRange.start }
    return when {
        targets.isEmpty() -> null
        targets.all { it.first == uri && it.second == start } -> DefinitionKind.DECLARATION
        else -> DefinitionKind.REFERENCE
    }
}

// The platform LSP client owns both navigation and usage search. TextMate does not
// expose identifier leaves, so provide just the link feedback for the active keymap.
internal class DafnyNavigation(
    private val editor: Editor,
    private val source: DafnyDescriptor,
    private val scope: CoroutineScope,
) : EditorMouseListener, EditorMouseMotionListener, Disposable {
    private val component = editor.contentComponent
    private val document = editor.document
    var declarations: Map<Int, LineStatus> = emptyMap()
    private var pointer: Int? = null
    private var request: Job? = null
    private var token: TextRange? = null
    private var link: RangeHighlighter? = null
    private var declaration = false

    private val keys = object : KeyAdapter() {
        override fun keyPressed(e: KeyEvent) = update(e.modifiersEx)
        override fun keyReleased(e: KeyEvent) = update(e.modifiersEx)
    }
    private val focus = object : FocusAdapter() {
        override fun focusLost(e: FocusEvent) = clear()
    }

    init {
        editor.addEditorMouseMotionListener(this, this)
        editor.addEditorMouseListener(this, this)
        editor.scrollingModel.addVisibleAreaListener({ clear() }, this)
        component.addKeyListener(keys)
        component.addFocusListener(focus)
    }

    override fun mouseMoved(event: EditorMouseEvent) {
        pointer = event.offset.takeIf { event.area == EditorMouseEventArea.EDITING_AREA && event.isOverText }
        update(event.mouseEvent.modifiersEx)
    }

    override fun mouseExited(event: EditorMouseEvent) = clear()
    override fun mouseDragged(event: EditorMouseEvent) = clear()

    private fun update(modifiers: Int) {
        val offset = pointer ?: return resetLink()
        if (modifiers == 0 || !KeymapUtil.matchActionMouseShortcutsModifiers(
                KeymapManager.getInstance().activeKeymap, modifiers, IdeActions.ACTION_GOTO_DECLARATION
            )) return resetLink()
        val range = identifierAt(document.charsSequence, offset) ?: return resetLink()
        if (range == token) return
        resetLink()
        val project = editor.project ?: return
        val file = FileDocumentManager.getInstance().getFile(document) ?: return
        val line = document.getLineNumber(offset)
        val start = Position(line, range.startOffset - document.getLineStartOffset(line))
        token = range
        // Avoid a race with a quick click on a declaration already confirmed by Dafny.
        if (declarations[line]?.column == start.character) {
            highlight(range, DefinitionKind.DECLARATION)
            return
        }
        val stamp = document.modificationStamp
        request = scope.launch {
            delay(50)
            val kind = definition(file, start) ?: readAction {
                val known = file.isValid && stamp == document.modificationStamp && file.isDafnySource &&
                    findPlaces(project, file, range.startOffset).isNotEmpty()
                // Go to Declaration opens these places itself, also from a declaration to its uses.
                DefinitionKind.REFERENCE.takeIf { known }
            } ?: return@launch
            withContext(Dispatchers.EDT) {
                if (editor.isDisposed || stamp != document.modificationStamp || token != range) return@withContext
                highlight(range, kind)
            }
        }
    }

    private suspend fun definition(file: VirtualFile, start: Position): DefinitionKind? {
        val client = source.runningClient() ?: return null
        val params = DefinitionParams(client.getDocumentIdentifier(file), start)
        val response = client.sendRequest { it.textDocumentService.definition(params) } ?: return null
        return definitionKind(response, params.textDocument.uri, start)
    }

    private fun highlight(range: TextRange, kind: DefinitionKind) {
        link = editor.markupModel.addRangeHighlighter(
            EditorColors.REFERENCE_HYPERLINK_COLOR, range.startOffset, range.endOffset,
            HighlighterLayer.HYPERLINK, HighlighterTargetArea.EXACT_RANGE
        )
        (editor as? EditorEx)?.setCustomCursor(this, Cursor.getPredefinedCursor(Cursor.HAND_CURSOR))
        if (kind == DefinitionKind.DECLARATION) enableUsages()
    }

    // Only an already resolved declaration needs a local mouse action. Leave calls,
    // standard keyboard shortcuts and all other editors to the IDE.
    private val usages = object : DumbAwareAction() {
        override fun actionPerformed(e: AnActionEvent) {
            val range = token ?: return
            if (link?.isValid != true || editor.isDisposed) return
            val manager = ActionManager.getInstance()
            val action = manager.getAction("ShowUsages") ?: return
            editor.caretModel.moveToOffset(range.startOffset)
            clear()
            manager.tryToExecute(action, null, component, ActionPlaces.EDITOR_POPUP, true)
        }
    }

    private fun enableUsages() {
        val shortcuts = KeymapManager.getInstance().activeKeymap.getShortcuts(IdeActions.ACTION_GOTO_DECLARATION)
            .filterIsInstance<MouseShortcut>().filter { it.button == MouseEvent.BUTTON1 && it.clickCount == 1 }
        if (shortcuts.isEmpty()) return
        usages.registerCustomShortcutSet(CustomShortcutSet(*shortcuts.toTypedArray()), component)
        declaration = true
    }

    private fun resetLink() {
        request?.cancel()
        request = null
        token = null
        if (declaration) usages.unregisterCustomShortcutSet(component)
        declaration = false
        if (link != null) {
            link?.dispose()
            link = null
            if (!editor.isDisposed) (editor as? EditorEx)?.setCustomCursor(this, null)
        }
    }

    fun invalidate() {
        declarations = emptyMap()
        clear()
    }

    private fun clear() {
        pointer = null
        resetLink()
    }

    override fun dispose() {
        clear()
        component.removeKeyListener(keys)
        component.removeFocusListener(focus)
    }
}
