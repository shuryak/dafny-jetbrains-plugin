package com.github.shuryak.dafny.ide

import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.openapi.actionSystem.IdeActions

/** Types a file from scratch: the IDE adds the closing brackets, Enter adds the indents. */
internal suspend fun Scenario.checkTyping() {
    val editor = open("Absolute.dfy")
    val document = editor.document
    val original = document.text
    suspend fun enter(text: String) {
        editor.type(text)
        LookupManager.hideActiveLookup(project)
        perform(IdeActions.ACTION_EDITOR_ENTER, editor)
    }
    try {
        edit { document.setText("") }
        enter("/**")
        editor.type("Doubles a number.")
        editor.caretModel.moveToOffset(document.textLength)
        enter("")
        enter("method Double(x: int) {")
        enter("var y := x + x;")
        enter("if y > 10 {")
        editor.type("print y;")
        LookupManager.hideActiveLookup(project)
        val expected = """
            /**
             * Doubles a number.
             */
            method Double(x: int) {
              var y := x + x;
              if y > 10 {
                print y;
              }
            }
        """.trimIndent()
        check(document.text == expected) { "Typed:\n${document.text}" }
    } finally {
        LookupManager.hideActiveLookup(project)
        edit { document.setText(original) }
    }
}
