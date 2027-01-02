package com.github.shuryak.dafny.ide

import com.github.shuryak.dafny.lsp.Verification
import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.psi.PsiElement
import java.awt.event.MouseEvent
import javax.swing.JList

/** Gutter icons between traits and implementations as line numbers with tooltips. */
private fun Editor.relations(): List<Pair<Int, LineMarkerInfo.LineMarkerGutterIconRenderer<*>>> =
    (this as EditorEx).filteredDocumentMarkupModel.allHighlighters.filter { it.isValid }.mapNotNull { marker ->
        val icon = marker.gutterIconRenderer as? LineMarkerInfo.LineMarkerGutterIconRenderer<*>
        icon?.let { document.getLineNumber(marker.startOffset) to it }
    }.filter { (_, icon) -> icon.tooltipText.orEmpty().startsWith("Implement") }

/** Dafny's server answers nothing about implementations, so the plugin finds them in every file. */
internal suspend fun Scenario.checkInheritance() {
    val speakers = "inheritance/Speakers.dfy"
    val quiet = "inheritance/Quiet.dfy"
    suspend fun awaitCaret(name: String, target: Int) = await("$name at $target") {
        manager.selectedEditor?.file == file(name) && manager.selectedTextEditor?.caretModel?.offset == target
    }
    suspend fun choice(description: String): JList<*> {
        await(description) { (focus as? JList<*>)?.model?.size == 2 }
        return focus as JList<*>
    }

    val library = open(speakers)
    val text = library.document.text
    val client = String(file(quiet).contentsToByteArray())
    val declaration = text.indexOf("Speak(")
    await("icons of the trait and the class") { library.relations().map { it.first }.sorted() == listOf(0, 1, 7) }
    val tooltips = library.relations().sortedBy { it.first }
        .map { (_, icon) -> icon.tooltipText.orEmpty().split(' ', ',').filter(String::isNotEmpty).toSet() }
    val implemented = setOf("Implemented", "in", "Loud", "Quiet")
    check(tooltips == listOf(implemented, implemented, setOf("Implements", "Speaker"))) { "Tooltips: $tooltips" }
    // Some proofs have an icon beside them and some don't, but all of them stay in one column.
    await("proofs beside the icons") {
        val lines = library.proofs().filter { it.state == Verification.VERIFIED }.map { it.line }
        lines.any { it in listOf(0, 1, 7) } && lines.any { it !in listOf(0, 1, 7) }
    }
    val gutter = (library as EditorEx).gutterComponentEx
    val columns = library.proofs().associate { it.line to gutter.getCenterPoint(it)?.x }
    check(null !in columns.values && columns.values.distinct().size == 1) { "Proof icons by line: $columns" }
    snapshot("inheritance-icons")

    val implementation = open(quiet)
    implementation.caretModel.moveToOffset(client.indexOf("volume := 1"))
    perform("GotoSuperMethod", implementation)
    awaitCaret(speakers, declaration)

    // A name without implementations leads to its declaration.
    val again = open(quiet)
    again.caretModel.moveToOffset(client.indexOf("volume := 1"))
    perform(IdeActions.ACTION_GOTO_IMPLEMENTATION, again)
    awaitCaret(quiet, client.indexOf("volume"))

    // The icon still works after an edit that moved the declaration.
    val edited = open(speakers)
    edit { edited.document.insertString(0, "// A comment.\n") }
    try {
        await("moved icons") { edited.relations().map { it.first }.sorted() == listOf(1, 2, 8) }
        val icon = edited.relations().single { it.first == 8 }.second
        val click = MouseEvent(edited.contentComponent, MouseEvent.MOUSE_CLICKED,
            System.currentTimeMillis(), 0, 5, 5, 1, false)
        @Suppress("UNCHECKED_CAST")
        val info = icon.lineMarkerInfo as LineMarkerInfo<PsiElement>
        checkNotNull(info.navigationHandler).navigate(click, info.element)
        awaitCaret(speakers, edited.document.text.indexOf("Speak("))
    } finally {
        edit { edited.document.setText(text) }
    }

    // A use leads to the implementations too.
    val use = open(quiet)
    use.caretModel.moveToOffset(client.lastIndexOf("Speak(") + 1)
    perform(IdeActions.ACTION_GOTO_IMPLEMENTATION, use)
    choice("implementations from a call")

    val origin = open(speakers)
    origin.caretModel.moveToOffset(declaration + 1)
    perform(IdeActions.ACTION_GOTO_IMPLEMENTATION, origin)
    val list = choice("both implementations of a method")
    snapshot("inheritance-choice", list)
    list.selectedIndex = 1
    list.enter()
    await("an implementation") {
        manager.selectedTextEditor?.caretModel?.offset in listOf(text.lastIndexOf("Speak("), client.indexOf("Speak("))
    }
}
