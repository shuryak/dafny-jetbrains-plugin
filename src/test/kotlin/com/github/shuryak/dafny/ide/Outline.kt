package com.github.shuryak.dafny.ide

import com.intellij.ide.structureView.TreeBasedStructureViewBuilder
import com.intellij.ide.util.treeView.smartTree.TreeElement
import com.intellij.lang.LanguageStructureViewBuilder
import com.intellij.openapi.util.Disposer
import com.intellij.psi.PsiDocumentManager

/** The IDE builds the Structure window and the breadcrumbs from the answers of Dafny's server. */
internal suspend fun Scenario.checkOutline() {
    val editor = open("outline/Garden.dfy")
    val source = checkNotNull(PsiDocumentManager.getInstance(project).getPsiFile(editor.document))
    fun names(element: TreeElement): List<String> = element.children.flatMap { child ->
        val name = child.presentation.presentableText.orEmpty()
        listOf(name) + names(child).map { "$name.$it" }
    }
    fun outline(): Set<String> {
        val builder = LanguageStructureViewBuilder.getInstance().getStructureViewBuilder(source)
        val model = (builder as? TreeBasedStructureViewBuilder)?.createStructureViewModel(editor) ?: return emptySet()
        return try {
            names(model.root).toSet()
        } finally {
            Disposer.dispose(model)
        }
    }
    val members = listOf(
        "Plant", "Plant.Rose", "Plant.Fern", "Season", "Limit", "Keeper", "Keeper.Water",
        "Robot", "Robot.tank", "Robot.constructor", "Robot.Water", "Robot.Empty", "Tallest", "Grows",
    )
    val expected = members.map { "Garden.$it" }.toSet() + setOf("Garden", "Plan")
    await("structure of the file") { outline() == expected }
}
