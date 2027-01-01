package com.github.shuryak.dafny.lsp

import com.github.shuryak.dafny.isDafnySource
import com.github.shuryak.dafny.names.findPlaces
import com.github.shuryak.dafny.names.identifierAt
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.IdeActions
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
import org.eclipse.lsp4j.Position
import java.awt.Cursor
import java.awt.event.*

// TextMate does not expose identifier leaves, so the IDE can't underline a name under the pointer.
// A click runs Go to Declaration of the IDE, see DafnyDeclarationHandler.
internal class DafnyNavigation(
    private val editor: Editor,
    private val source: DafnyDescriptor,
    private val scope: CoroutineScope,
) : EditorMouseListener, EditorMouseMotionListener, Disposable {
    private val component = editor.contentComponent
    private val document = editor.document
    private var pointer: Int? = null
    private var request: Job? = null
    private var token: TextRange? = null
    private var link: RangeHighlighter? = null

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
        val start = document.position(range.startOffset)
        token = range
        val stamp = document.modificationStamp
        request = scope.launch {
            delay(50)
            val known = isDefined(file, start) || readAction {
                file.isValid && stamp == document.modificationStamp && file.isDafnySource &&
                    findPlaces(project, file, range.startOffset).isNotEmpty()
            }
            if (known) withContext(Dispatchers.EDT) {
                if (!editor.isDisposed && stamp == document.modificationStamp && token == range) highlight(range)
            }
        }
    }

    private suspend fun isDefined(file: VirtualFile, start: Position): Boolean {
        val client = source.runningClient() ?: return false
        val params = DefinitionParams(client.getDocumentIdentifier(file), start)
        val response = client.sendRequest { it.textDocumentService.definition(params) } ?: return false
        return !(response.left ?: response.right).isNullOrEmpty()
    }

    private fun highlight(range: TextRange) {
        link = editor.markupModel.addRangeHighlighter(
            EditorColors.REFERENCE_HYPERLINK_COLOR, range.startOffset, range.endOffset,
            HighlighterLayer.HYPERLINK, HighlighterTargetArea.EXACT_RANGE
        )
        (editor as? EditorEx)?.setCustomCursor(this, Cursor.getPredefinedCursor(Cursor.HAND_CURSOR))
    }

    private fun resetLink() {
        request?.cancel()
        request = null
        token = null
        if (link != null) {
            link?.dispose()
            link = null
            if (!editor.isDisposed) (editor as? EditorEx)?.setCustomCursor(this, null)
        }
    }

    fun clear() {
        pointer = null
        resetLink()
    }

    override fun dispose() {
        clear()
        component.removeKeyListener(keys)
        component.removeFocusListener(focus)
    }
}
