package com.github.shuryak.dafny.lsp

import com.github.shuryak.dafny.isDafnySource
import com.github.shuryak.dafny.names.findPlaces
import com.github.shuryak.dafny.names.identifierAt
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseEventArea
import com.intellij.openapi.editor.event.EditorMouseListener
import com.intellij.openapi.editor.event.EditorMouseMotionListener
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.ex.util.EditorUtil
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.keymap.KeymapManager
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import kotlinx.coroutines.*
import org.eclipse.lsp4j.DefinitionParams
import org.eclipse.lsp4j.Position
import java.awt.Cursor
import java.awt.event.*

/** Names lead somewhere even without a server, so every Dafny editor shows its links. */
internal class DafnyLinks : EditorFactoryListener {
    override fun editorCreated(event: EditorFactoryEvent) {
        val editor = event.editor
        val project = editor.project ?: return
        val file = FileDocumentManager.getInstance().getFile(editor.document) ?: return
        if (editor.editorKind != EditorKind.MAIN_EDITOR || !file.isDafnySource) return
        val navigation = DafnyNavigation(project, editor, file, project.service<LinkSearch>().scope)
        EditorUtil.disposeWithEditor(editor, navigation)
    }
}

@Service(Service.Level.PROJECT)
private class LinkSearch(val scope: CoroutineScope)

// TextMate does not expose identifier leaves, so the IDE can't underline a name under the pointer.
// A click runs Go to Declaration of the IDE, see DafnyDeclarationHandler.
private class DafnyNavigation(
    private val project: Project,
    private val editor: Editor,
    private val file: VirtualFile,
    private val scope: CoroutineScope,
) : EditorMouseListener, EditorMouseMotionListener, DocumentListener, Disposable {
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
        document.addDocumentListener(this, this)
        component.addKeyListener(keys)
        component.addFocusListener(focus)
    }

    override fun mouseMoved(event: EditorMouseEvent) {
        pointer = event.offset.takeIf { event.area == EditorMouseEventArea.EDITING_AREA && event.isOverText }
        update(event.mouseEvent.modifiersEx)
    }

    override fun mouseExited(event: EditorMouseEvent) = clear()
    override fun mouseDragged(event: EditorMouseEvent) = clear()
    override fun documentChanged(event: DocumentEvent) = clear()

    private fun update(modifiers: Int) {
        val offset = pointer ?: return resetLink()
        if (modifiers == 0 || !KeymapUtil.matchActionMouseShortcutsModifiers(
                KeymapManager.getInstance().activeKeymap, modifiers, IdeActions.ACTION_GOTO_DECLARATION
            )) return resetLink()
        val range = identifierAt(document.charsSequence, offset) ?: return resetLink()
        if (range == token) return
        resetLink()
        val start = document.position(range.startOffset)
        token = range
        val stamp = document.modificationStamp
        request = scope.launch {
            delay(50)
            // The server can be busy with a proof, so it is asked only about the rest, such as standard libraries.
            val known = readAction {
                file.isValid && stamp == document.modificationStamp &&
                    findPlaces(project, file, range.startOffset).isNotEmpty()
            }
            if (known || isDefined(start)) withContext(Dispatchers.EDT) {
                if (!editor.isDisposed && stamp == document.modificationStamp && token == range) highlight(range)
            }
        }
    }

    private suspend fun isDefined(start: Position): Boolean {
        val client = runningClient(project) ?: return false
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
