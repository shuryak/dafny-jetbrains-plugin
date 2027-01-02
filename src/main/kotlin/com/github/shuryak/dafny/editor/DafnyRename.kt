package com.github.shuryak.dafny.editor

import com.github.shuryak.dafny.dafnyProjectDirectory
import com.github.shuryak.dafny.isDafnySource
import com.github.shuryak.dafny.names.Place
import com.github.shuryak.dafny.names.RenameProblem
import com.github.shuryak.dafny.names.findRenamed
import com.github.shuryak.dafny.names.identifierAt
import com.github.shuryak.dafny.names.isIdentifier
import com.intellij.codeInsight.hint.HintManager
import com.intellij.codeInsight.template.Template
import com.intellij.codeInsight.template.TemplateEditingAdapter
import com.intellij.codeInsight.template.TemplateManager
import com.intellij.codeInsight.template.impl.ConstantNode
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.command.impl.FinishMarkAction
import com.intellij.openapi.command.impl.StartMarkAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.ReadonlyStatusHandler
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.refactoring.rename.RenameHandler

private const val COMMAND = "Rename"

/** Renames in place without a project file, where Dafny can't. Inside a project its server does it. */
internal class DafnyRename : RenameHandler {
    override fun isAvailableOnDataContext(dataContext: DataContext): Boolean {
        val editor = CommonDataKeys.EDITOR.getData(dataContext) ?: return false
        val file = FileDocumentManager.getInstance().getFile(editor.document) ?: return false
        if (editor.project == null || !file.isDafnySource || file.dafnyProjectDirectory != null) return false
        return nameAt(editor) != null
    }

    override fun invoke(project: Project, editor: Editor, file: PsiFile, dataContext: DataContext?) {
        val source = file.virtualFile ?: return
        val range = nameAt(editor) ?: return
        // Say at once that the name can't be changed, before anyone types a new one.
        val places = find(project, editor, source, range.startOffset, null) ?: return
        val name = places.first().name
        val marker = editor.document.createRangeMarker(range.startOffset, range.startOffset + name.length)
        marker.isGreedyToLeft = true
        marker.isGreedyToRight = true
        InlineRename(project, editor, source, name, marker).start()
    }

    override fun invoke(project: Project, elements: Array<out PsiElement>, dataContext: DataContext?) = Unit

    private fun nameAt(editor: Editor) = identifierAt(editor.document.immutableCharSequence, editor.caretModel.offset)
        ?.takeIf { isIdentifier(it.substring(editor.document.text)) }
}

private fun find(
    project: Project, editor: Editor, file: VirtualFile, offset: Int, newName: String?,
): List<Place>? {
    var message = ""
    val places = ActionUtil.underModalProgress(project, "Looking for the Uses of the Name") {
        try {
            findRenamed(project, file, offset, newName)
        } catch (problem: RenameProblem) {
            message = problem.message.orEmpty()
            null
        }
    }
    if (places == null) HintManager.getInstance().showErrorHint(editor, message)
    return places
}

/** Typing the new name, the changes in all files and their undo are one step. */
private class InlineRename(
    private val project: Project, private val editor: Editor, private val file: VirtualFile,
    private val oldName: String, private val marker: RangeMarker,
) : TemplateEditingAdapter() {
    private val document = editor.document
    private var mark: StartMarkAction? = null

    fun start() {
        val template = TemplateManager.getInstance(project).createTemplate("", "")
        template.addVariable("NAME", ConstantNode(oldName), true)
        CommandProcessor.getInstance().executeCommand(project, {
            mark = StartMarkAction.start(editor, project, COMMAND)
            ApplicationManager.getApplication().runWriteAction {
                editor.caretModel.moveToOffset(marker.startOffset)
                document.deleteString(marker.startOffset, marker.endOffset)
            }
            TemplateManager.getInstance(project).startTemplate(editor, template, this)
        }, COMMAND, null)
    }

    override fun templateFinished(template: Template, brokenOff: Boolean) = finish(!brokenOff)
    override fun templateCancelled(template: Template?) = finish(false)

    private fun finish(accepted: Boolean) {
        if (!marker.isValid) return close()
        val newName = document.getText(marker.textRange)
        WriteCommandAction.writeCommandAction(project).withName(COMMAND).run<RuntimeException> {
            document.replaceString(marker.startOffset, marker.endOffset, oldName)
        }
        // The template still has to end before the search opens its progress window.
        ApplicationManager.getApplication().invokeLater({
            try {
                if (accepted && newName != oldName) rename(newName)
            } finally {
                close()
            }
        }, project.disposed)
    }

    private fun rename(newName: String) {
        if (!isIdentifier(newName)) {
            return HintManager.getInstance().showErrorHint(editor, "$newName isn't a name in Dafny.")
        }
        val places = find(project, editor, file, marker.startOffset, newName) ?: return
        val files = places.map { it.file }.distinct()
        if (ReadonlyStatusHandler.getInstance(project).ensureFilesWritable(files).hasReadonlyFiles()) return
        WriteCommandAction.writeCommandAction(project).withName(COMMAND).withGlobalUndo().run<RuntimeException> {
            for ((changed, uses) in places.groupBy { it.file }) {
                val text = FileDocumentManager.getInstance().getDocument(changed) ?: continue
                for (use in uses.sortedByDescending { it.range.startOffset }) {
                    text.replaceString(use.range.startOffset, use.range.endOffset, newName)
                }
            }
        }
    }

    private fun close() {
        marker.dispose()
        val started = mark ?: return
        mark = null
        if (!editor.isDisposed) FinishMarkAction.finish(project, editor, started)
    }
}
