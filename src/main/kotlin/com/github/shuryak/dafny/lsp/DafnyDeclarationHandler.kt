package com.github.shuryak.dafny.lsp

import com.github.shuryak.dafny.editor.DafnyTarget
import com.github.shuryak.dafny.editor.NavigationListener
import com.github.shuryak.dafny.editor.targets
import com.github.shuryak.dafny.isDafnySource
import com.github.shuryak.dafny.names.Place
import com.github.shuryak.dafny.names.findPlaces
import com.github.shuryak.dafny.names.identifierAt
import com.intellij.codeInsight.navigation.actions.GotoDeclarationHandler
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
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
        if (!NavigationListener.toDeclaration) return null
        val project = editor.project ?: return null
        val document = editor.document
        val file = FileDocumentManager.getInstance().getFile(document)?.takeIf { it.isDafnySource } ?: return null
        val range = identifierAt(document.immutableCharSequence, offset) ?: return null
        fun isHere(place: Place) = place.file == file && place.range.startOffset == range.startOffset

        val known = definitions(project, file, document.position(range.startOffset)).mapNotNull(::placeAt)
        // The server doesn't recognize a name when the caret is right after it.
        if (offset < range.endOffset && known.any { !isHere(it) }) return null
        val places = known.ifEmpty { findPlaces(project, file, range.startOffset) }
        if (places.isNotEmpty() && places.all(::isHere)) {
            return PsiManager.getInstance(project).findFile(file)?.let { arrayOf(UsagesTarget(it, places.first(), editor)) }
        }
        return places.targets(project).toTypedArray<PsiElement>().takeIf { it.isNotEmpty() }
    }

    private fun definitions(project: Project, file: VirtualFile, start: Position): List<Location> {
        val client = runningClient(project) ?: return emptyList()
        val params = DefinitionParams(client.getDocumentIdentifier(file), start)
        val response = client.sendRequestSync(ANSWER_TIMEOUT_MS) { it.textDocumentService.definition(params) }
        return response?.left ?: response?.right?.map { Location(it.targetUri, it.targetSelectionRange) }.orEmpty()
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
