package com.github.shuryak.dafny.editor

import com.github.shuryak.dafny.information
import com.github.shuryak.dafny.isDafnySource
import com.github.shuryak.dafny.names.Place
import com.github.shuryak.dafny.names.findImplementations
import com.github.shuryak.dafny.names.findSupers
import com.github.shuryak.dafny.names.identifierAt
import com.github.shuryak.dafny.names.isIdentifier
import com.github.shuryak.dafny.names.relations
import com.intellij.codeInsight.CodeInsightActionHandler
import com.intellij.codeInsight.daemon.GutterIconNavigationHandler
import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.LineMarkerProviderDescriptor
import com.intellij.codeInsight.navigation.PsiTargetNavigator
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.project.Project
import com.intellij.pom.Navigatable
import com.intellij.pom.PomDeclarationSearcher
import com.intellij.pom.PomNamedTarget
import com.intellij.pom.PomTarget
import com.intellij.pom.PomTargetPsiElement
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.search.searches.DefinitionsScopedSearch
import com.intellij.util.Consumer
import com.intellij.util.Processor
import com.intellij.util.QueryExecutor
import javax.swing.Icon

/** Gives Go to Implementation the name at the caret. TextMate files have no elements for names. */
internal class DafnyDeclarationSearcher : PomDeclarationSearcher() {
    override fun findDeclarationsAt(element: PsiElement, offsetInElement: Int, consumer: Consumer<in PomTarget>) {
        if (!NavigationListener.toImplementation) return
        val file = element.containingFile ?: return
        val source = file.virtualFile?.takeIf { it.isDafnySource } ?: return
        val text = file.viewProvider.contents
        val range = identifierAt(text, element.textRange.startOffset + offsetInElement) ?: return
        val name = range.subSequence(text).toString().takeIf(::isIdentifier) ?: return
        consumer.consume(NameTarget(DafnyTarget(file, Place(source, range, name))))
    }
}

private class NameTarget(val element: DafnyTarget) : PomNamedTarget, Navigatable by element {
    override fun getName() = element.name
    override fun isValid() = element.isValid
}

internal class DafnyImplementationSearch : QueryExecutor<PsiElement, DefinitionsScopedSearch.SearchParameters> {
    override fun execute(
        parameters: DefinitionsScopedSearch.SearchParameters, consumer: Processor<in PsiElement>,
    ): Boolean {
        val target = ((parameters.element as? PomTargetPsiElement)?.target as? NameTarget)?.element ?: return true
        val found = ReadAction.nonBlocking<List<DafnyTarget>> {
            val (file, range) = target.place.run { file to range }
            if (!file.isValid) emptyList()
            else findImplementations(target.project, file, range.startOffset).targets(target.project)
        }.executeSynchronously()
        return found.all(consumer::process)
    }
}

/** Go to Super: from a member to the one that it implements, or from a type to its traits. */
internal class DafnyGotoSuper : CodeInsightActionHandler {
    override fun startInWriteAction() = false

    override fun invoke(project: Project, editor: Editor, file: PsiFile) {
        val source = file.virtualFile?.takeIf { it.isDafnySource } ?: return
        val offset = editor.caretModel.offset
        val targets = ActionUtil.underModalProgress(project, "Looking for the Super Declaration") {
            findSupers(project, source, offset).targets(project)
        }
        if (targets.isEmpty()) editor.information("No super declaration found")
        else PsiTargetNavigator(targets).navigate(editor, "Choose Super Declaration")
    }
}

/** Gutter icons between traits and their implementations. */
internal class DafnyInheritanceMarkers : LineMarkerProviderDescriptor() {
    override fun getName() = "Implementations"
    override fun getIcon(): Icon = AllIcons.Gutter.ImplementedMethod
    override fun getLineMarkerInfo(element: PsiElement): LineMarkerInfo<*>? = null

    override fun collectSlowLineMarkers(
        elements: List<PsiElement>, result: MutableCollection<in LineMarkerInfo<*>>,
    ) {
        // The whole text is one leaf.
        val text = elements.firstOrNull { it.firstChild == null && it.textRange.startOffset == 0 } ?: return
        val file = text.containingFile?.virtualFile?.takeIf { it.isDafnySource } ?: return
        for (relation in relations(text.project, file)) {
            fun mark(icon: Icon, tooltip: String, title: String, find: (Project, Place) -> List<Place>) {
                val click = GutterIconNavigationHandler<PsiElement> { event, element ->
                    val project = element.project
                    PsiTargetNavigator { find(project, relation.place).targets(project) }
                        .navigate(event, title, project)
                }
                result += LineMarkerInfo(text, relation.place.range, icon, { tooltip }, click,
                    GutterIconRenderer.Alignment.LEFT, { tooltip })
            }
            if (relation.supers.isNotEmpty()) {
                val tooltip = "Implements ${relation.supers.joinToString()}"
                mark(AllIcons.Gutter.ImplementingMethod, tooltip, "Choose Super Declaration", ::findSupers)
            }
            if (relation.implementations.isNotEmpty()) {
                val tooltip = "Implemented in ${relation.implementations.joinToString()}"
                mark(AllIcons.Gutter.ImplementedMethod, tooltip, "Choose Implementation", ::findImplementations)
            }
        }
    }
}
