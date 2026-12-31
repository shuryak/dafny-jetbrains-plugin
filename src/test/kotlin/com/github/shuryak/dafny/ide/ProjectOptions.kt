package com.github.shuryak.dafny.ide

import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.codeInsight.lookup.impl.LookupImpl
import com.intellij.openapi.actionSystem.IdeActions

internal suspend fun Scenario.checkProjectOptions() {
    val editor = open("run/dfyconfig.toml")
    val document = editor.document
    val original = document.text
    fun lookup() = LookupManager.getActiveLookup(editor) as? LookupImpl
    fun offered() = lookup()?.items.orEmpty().map { it.lookupString }
    suspend fun choose(name: String) {
        checkNotNull(lookup()).currentItem = checkNotNull(lookup()).items.first { it.lookupString == name }
        perform(IdeActions.ACTION_CHOOSE_LOOKUP_ITEM, editor)
    }
    try {
        editor.caretModel.moveToOffset(document.textLength)
        editor.type("default")
        await("options without the one already set") {
            "default-function-opacity" in offered() && "target" !in offered()
        }
        editor.type("-f")
        await("popup after a dash") { offered() == listOf("default-function-opacity") }
        choose("default-function-opacity")
        await("values right after the key") { offered().toSet() == setOf("\"Transparent\"", "\"AutoRevealDependencies\"", "\"Opaque\"") }
        snapshot("project-options", lookup()?.component)
        choose("\"Opaque\"")
        await("complete option") { document.text == original + "default-function-opacity = \"Opaque\"" }
    } catch (failure: IllegalStateException) {
        throw IllegalStateException("Suggested ${offered()} in:\n${document.text}", failure)
    } finally {
        LookupManager.hideActiveLookup(project)
        edit { document.setText(original) }
    }
}
