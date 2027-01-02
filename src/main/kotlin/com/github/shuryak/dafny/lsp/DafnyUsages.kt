package com.github.shuryak.dafny.lsp

import com.github.shuryak.dafny.editor.DafnyTarget
import com.github.shuryak.dafny.isDafnySource
import com.github.shuryak.dafny.names.Place
import com.github.shuryak.dafny.names.findPlaces
import com.github.shuryak.dafny.names.findUsages
import com.github.shuryak.dafny.names.identifierAt
import com.github.shuryak.dafny.names.isIdentifier
import com.intellij.find.findUsages.FindUsagesHandler
import com.intellij.find.findUsages.FindUsagesHandlerFactory
import com.intellij.find.findUsages.FindUsagesOptions
import com.intellij.find.findUsages.PsiElement2UsageTargetAdapter
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.ElementDescriptionLocation
import com.intellij.psi.ElementDescriptionProvider
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.usageView.UsageInfo
import com.intellij.usageView.UsageViewTypeLocation
import com.intellij.usages.UsageTarget
import com.intellij.usages.UsageTargetProvider
import com.intellij.util.Processor
import org.eclipse.lsp4j.ReferenceContext
import org.eclipse.lsp4j.ReferenceParams

private const val SERVER_TIMEOUT_MS = 10_000

/** Starts Show Usages and Find Usages from the name at the caret. The IDE asks often, so nothing is resolved here. */
internal class DafnyUsageTargets : UsageTargetProvider {
    override fun getTargets(editor: Editor, file: PsiFile): Array<UsageTarget>? {
        val source = file.virtualFile?.takeIf { it.isDafnySource } ?: return null
        val text = editor.document.immutableCharSequence
        val range = identifierAt(text, editor.caretModel.offset) ?: return null
        val name = range.subSequence(text).toString().takeIf(::isIdentifier) ?: return null
        return arrayOf(PsiElement2UsageTargetAdapter(DafnyTarget(file, Place(source, range, name)), false))
    }
}

internal class DafnyUsagesFactory : FindUsagesHandlerFactory() {
    override fun canFindUsages(element: PsiElement) = element is DafnyTarget
    override fun createFindUsagesHandler(element: PsiElement, forHighlightUsages: Boolean): FindUsagesHandler {
        val target = element as DafnyTarget
        return DafnyUsages(if (forHighlightUsages) target else declaration(target) ?: target)
    }

    /** The IDE names the results after the target, so a search from a use has to start at the declaration. */
    private fun declaration(target: DafnyTarget): DafnyTarget? {
        val project = target.project
        val (file, range) = target.place.run { file to range }
        return ActionUtil.underModalProgress(project, "Looking for the Declaration") {
            val place = findPlaces(project, file, range.startOffset).singleOrNull()
            place?.let { PsiManager.getInstance(project).findFile(it.file) }?.let { DafnyTarget(it, place) }
        }
    }
}

/** Names the target in the titles of Show Usages and the Find window. */
internal class DafnyTargetDescription : ElementDescriptionProvider {
    override fun getElementDescription(element: PsiElement, location: ElementDescriptionLocation): String? {
        val place = (element as? DafnyTarget)?.place ?: return null
        return if (location is UsageViewTypeLocation) place.kind ?: "name" else place.name
    }
}

/**
 * The server knows only the files that it checks together, and without an `include` or a project file
 * that is the open one. The plugin searches the whole project by names and adds what the server finds.
 */
internal class DafnyUsages(private val target: DafnyTarget) : FindUsagesHandler(target) {
    override fun processElementUsages(
        element: PsiElement, processor: Processor<in UsageInfo>, options: FindUsagesOptions,
    ): Boolean {
        val seen = HashSet<Pair<VirtualFile, Int>>()
        fun report(search: () -> List<Place>): Boolean {
            val found = ReadAction.nonBlocking<List<Pair<Place, UsageInfo>>> {
                val manager = PsiManager.getInstance(project)
                search().filter { options.searchScope.contains(it.file) }.mapNotNull { place ->
                    val file = manager.findFile(place.file) ?: return@mapNotNull null
                    place to UsageInfo(file, place.range.startOffset, place.range.endOffset)
                }
            }.executeSynchronously()
            return found.filter { (place) -> seen.add(place.file to place.range.startOffset) }
                .all { (_, usage) -> processor.process(usage) }
        }
        val (file, range) = target.place.run { file to range }
        if (!report { if (file.isValid) findUsages(project, file, range.startOffset) else emptyList() }) return false
        val locations = references()
        return report { locations.mapNotNull(::placeAt) }
    }

    private fun references() = runningClient(project)?.let { client ->
        val params = ReadAction.nonBlocking<ReferenceParams?> {
            val place = target.place
            FileDocumentManager.getInstance().getDocument(place.file)?.let {
                ReferenceParams(client.getDocumentIdentifier(place.file), it.position(place.range.startOffset),
                    ReferenceContext(false))
            }
        }.executeSynchronously() ?: return@let null
        client.sendRequestSync(SERVER_TIMEOUT_MS) { it.textDocumentService.references(params) }
    }.orEmpty().filterNotNull()
}
