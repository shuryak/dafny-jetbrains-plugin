package com.github.shuryak.dafny.editor

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.AnActionResult
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.ex.AnActionListener

/**
 * Tells a navigation command from other questions about the name at the caret, such as a pointer that only
 * rests on it with Cmd or Ctrl pressed. The IDE asks the same extensions, and for TextMate files only
 * the command may get an answer.
 */
internal class NavigationListener : AnActionListener {
    override fun beforeActionPerformed(action: AnAction, event: AnActionEvent) {
        val id = ActionManager.getInstance().getId(action)
        if (id in DECLARATION || id == IdeActions.ACTION_GOTO_IMPLEMENTATION) running = id
    }

    override fun afterActionPerformed(action: AnAction, event: AnActionEvent, result: AnActionResult) {
        if (running != null && ActionManager.getInstance().getId(action) == running) running = null
    }

    companion object {
        private val DECLARATION = setOf(IdeActions.ACTION_GOTO_DECLARATION, "GotoDeclarationOnly")

        // The IDE searches in the background while the action waits on the UI thread.
        @Volatile private var running: String? = null

        val toDeclaration get() = running in DECLARATION
        val toImplementation get() = running == IdeActions.ACTION_GOTO_IMPLEMENTATION
    }
}
