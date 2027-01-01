package com.github.shuryak.dafny.lsp

import com.github.shuryak.dafny.isDafnySource
import com.github.shuryak.dafny.names.Place
import com.github.shuryak.dafny.names.findPlaces
import com.github.shuryak.dafny.names.identifierAt
import com.intellij.codeInsight.navigation.actions.GotoDeclarationHandler
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.AnActionResult
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.ex.AnActionListener
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.lsp.api.LspServerState
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.impl.FakePsiElement
import org.eclipse.lsp4j.DefinitionParams
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import java.net.URI
import java.nio.file.Path

/**
 * Answers Go to Declaration when Dafny can't, and shows the uses of a declaration.
 * The IDE asks this handler before the server, so it leaves every other name that Dafny knows
 * to the standard LSP navigation.
 */
internal class DafnyDeclarationHandler : GotoDeclarationHandler {
    override fun getGotoDeclarationTargets(element: PsiElement?, offset: Int, editor: Editor): Array<PsiElement>? {
        // A TextMate file is one element, so for a pointer over a name the IDE would underline the whole file.
        // DafnyNavigation underlines the name. The LSP client of the IDE ignores the pointer too.
        if (!GoToDeclarationListener.running) return null
        val project = editor.project ?: return null
        val document = editor.document
        val file = FileDocumentManager.getInstance().getFile(document)?.takeIf { it.isDafnySource } ?: return null
        val range = identifierAt(document.immutableCharSequence, offset) ?: return null
        fun isHere(place: Place) = place.file == file && place.range.startOffset == range.startOffset

        val known = definitions(project, file, document.position(range.startOffset)).mapNotNull(::placeAt)
        // The server doesn't recognize a name when the caret is right after it.
        if (offset < range.endOffset && known.any { !isHere(it) }) return null
        val places = known.ifEmpty { findPlaces(project, file, range.startOffset) }
        val manager = PsiManager.getInstance(project)
        if (places.isNotEmpty() && places.all(::isHere)) {
            return manager.findFile(file)?.let { arrayOf(UsagesTarget(it, places.first(), editor)) }
        }
        return places.mapNotNull { place -> manager.findFile(place.file)?.let { DafnyTarget(it, place) } }
            .toTypedArray<PsiElement>().takeIf { it.isNotEmpty() }
    }

    private fun definitions(project: Project, file: VirtualFile, start: Position): List<Location> {
        val client = dafnyClients(project).firstOrNull { it.state == LspServerState.Running } ?: return emptyList()
        val params = DefinitionParams(client.getDocumentIdentifier(file), start)
        val response = client.sendRequestSync(SERVER_TIMEOUT_MS) { it.textDocumentService.definition(params) }
        return response?.left ?: response?.right?.map { Location(it.targetUri, it.targetSelectionRange) }.orEmpty()
    }

    private companion object {
        /** Our own answer is better than a long wait for a server that is busy with a proof. */
        const val SERVER_TIMEOUT_MS = 2_000
    }
}

/** Tells Go to Declaration from a pointer that only rests on a name with Cmd or Ctrl pressed. */
internal class GoToDeclarationListener : AnActionListener {
    override fun beforeActionPerformed(action: AnAction, event: AnActionEvent) {
        if (action.isGoToDeclaration) running = true
    }

    override fun afterActionPerformed(action: AnAction, event: AnActionEvent, result: AnActionResult) {
        if (action.isGoToDeclaration) running = false
    }

    private val AnAction.isGoToDeclaration
        get() = ActionManager.getInstance().getId(this) in setOf(IdeActions.ACTION_GOTO_DECLARATION, "GotoDeclarationOnly")

    companion object {
        // The IDE searches in the background while the action waits on the UI thread.
        @Volatile var running = false
            private set
    }
}

/** Call it in a read action. */
internal fun placeAt(location: Location): Place? {
    val file = dafnyFile(location.uri) ?: return null
    val document = FileDocumentManager.getInstance().getDocument(file) ?: return null
    val start = document.offset(location.range.start) ?: return null
    val end = document.offset(location.range.end)?.takeIf { it >= start } ?: return null
    val range = TextRange(start, end)
    return Place(file, range, document.getText(range))
}

private fun dafnyFile(uri: String): VirtualFile? = runCatching { Path.of(URI(uri)) }.getOrNull()
    ?.let { VirtualFileManager.getInstance().findFileByNioPath(it) }

/** A name inside a TextMate file, which has no syntax tree of its own. */
internal open class DafnyTarget(private val file: PsiFile, val place: Place) : FakePsiElement() {
    private val line = file.viewProvider.document?.let { document ->
        val number = document.getLineNumber(place.range.startOffset)
        number + 1 to document.getText(TextRange(document.getLineStartOffset(number), document.getLineEndOffset(number)))
    }

    override fun getParent(): PsiElement = file
    override fun getContainingFile(): PsiFile = file
    override fun getName() = place.name
    override fun getTextOffset() = place.range.startOffset
    override fun getTextRange(): TextRange = place.range
    // Several targets are shown in a list, where the source line tells them apart.
    override fun getPresentableText() = line?.second?.trim() ?: place.name
    override fun getLocationString() = place.file.name + line?.let { ":${it.first}" }.orEmpty()
    override fun canNavigate() = place.file.isValid
    override fun canNavigateToSource() = canNavigate()
    override fun navigate(requestFocus: Boolean) =
        OpenFileDescriptor(project, place.file, place.range.startOffset).navigate(requestFocus)
    override fun equals(other: Any?) =
        other is DafnyTarget && other.place.file == place.file && other.place.range == place.range
    override fun hashCode() = 31 * place.file.hashCode() + place.range.hashCode()
}

/** The declaration itself. Like in other languages, going to it shows its uses. */
private class UsagesTarget(file: PsiFile, place: Place, private val editor: Editor) : DafnyTarget(file, place) {
    override fun navigate(requestFocus: Boolean) {
        if (editor.isDisposed) return
        editor.caretModel.moveToOffset(place.range.startOffset)
        val manager = ActionManager.getInstance()
        val action = manager.getAction("ShowUsages") ?: return
        manager.tryToExecute(action, null, editor.contentComponent, ActionPlaces.EDITOR_POPUP, false)
    }
}
