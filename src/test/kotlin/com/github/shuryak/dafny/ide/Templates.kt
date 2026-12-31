package com.github.shuryak.dafny.ide

import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.ide.IdeEventQueue
import com.intellij.openapi.editor.Editor
import java.awt.event.KeyEvent

private fun Editor.pressTab() = IdeEventQueue.getInstance().postEvent(
    KeyEvent(contentComponent, KeyEvent.KEY_PRESSED, System.currentTimeMillis(), 0, KeyEvent.VK_TAB, '\t')
)

internal suspend fun Scenario.checkTemplates() {
    val editor = open("Absolute.dfy")
    val document = editor.document
    val original = document.text
    fun lookup() = LookupManager.getActiveLookup(editor)
    try {
        // Typing the word opens completion with the same keyword. Tab must still expand the template.
        edit { document.setText("$original\nmodule M {\n  \n}\n") }
        editor.caretModel.moveToOffset(document.text.indexOf("{\n  \n}") + 4)
        editor.type("lemma")
        await("completion of the keyword") { lookup()?.items.orEmpty().any { it.lookupString == "lemma" } }
        editor.pressTab()
        await("expanded and indented lemma") {
            "module M {\n  lemma Name(x: int)\n    ensures true\n  {\n    \n  }\n}" in document.text
        }
        check(editor.selectionModel.selectedText == "Name") { "Selected ${editor.selectionModel.selectedText}" }
        snapshot("live-template")
        editor.type("Twice")
        editor.pressTab()
        await("caret on the parameters") { editor.selectionModel.selectedText == "x: int" }
        check("lemma Twice(x: int)" in document.text)
        TemplateManagerImpl.getTemplateState(editor)?.gotoEnd(true)

        LookupManager.hideActiveLookup(project)
        edit { document.setText("$original\n// ") }
        editor.caretModel.moveToOffset(document.textLength)
        editor.type("lemma")
        editor.pressTab()
        await("plain Tab in a comment") { document.text.substringAfter("// lemma", "").let { it.isNotEmpty() && it.isBlank() } }
    } catch (failure: IllegalStateException) {
        throw IllegalStateException("Lookup ${lookup()?.items?.map { it.lookupString }} in:\n${document.text}", failure)
    } finally {
        TemplateManagerImpl.getTemplateState(editor)?.gotoEnd(true)
        LookupManager.hideActiveLookup(project)
        edit { document.setText(original) }
    }
}
