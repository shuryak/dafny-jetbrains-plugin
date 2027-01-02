package com.github.shuryak.dafny.editor

import com.github.shuryak.dafny.DafnyAction
import com.github.shuryak.dafny.isDafnySource
import com.github.shuryak.dafny.names.parse
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.impl.DocumentMarkupModel
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile

/** Colors covered and uncovered code in every editor until an edit or another report. */
@Service(Service.Level.PROJECT)
internal class CoverageHighlights(private val project: Project) : DocumentListener, Disposable {
    // Documents stay in memory while they have colors, so a file can be closed and opened again.
    private val shown = HashMap<Document, Disposable>()
    val isShown get() = visible
    @Volatile private var visible = false

    private class Colors(val document: Document, val stamp: Long, val ranges: List<Pair<TextRange, Coverage>>)

    /** Call it in the background. Files that changed after [started] don't fit the report. */
    fun show(reports: List<CoverageReport>, started: Long) {
        val colors = runReadActionBlocking { reports.mapNotNull { colors(it, started) } }
        ApplicationManager.getApplication().invokeLater({
            hide()
            for (item in colors) if (item.document.modificationStamp == item.stamp) apply(item)
            visible = shown.isNotEmpty()
        }, project.disposed)
    }

    private fun colors(report: CoverageReport, started: Long): Colors? {
        val file = LocalFileSystem.getInstance().findFileByNioFile(report.file)?.takeIf { it.isDafnySource }
        val documents = FileDocumentManager.getInstance()
        val document = file?.let(documents::getDocument) ?: return null
        if (documents.isDocumentUnsaved(document) || file.timeStamp > started) return null
        return Colors(document, document.modificationStamp, report.ranges(parse(file), document.immutableCharSequence))
    }

    private fun apply(colors: Colors) {
        val markup = DocumentMarkupModel.forDocument(colors.document, project, true)
        val highlighters = colors.ranges.map { (range, coverage) ->
            val key = when (coverage) {
                Coverage.FULL -> DafnyColors.COVERED
                Coverage.PARTIAL -> DafnyColors.PARTIALLY_COVERED
                Coverage.NONE -> DafnyColors.NOT_COVERED
            }
            markup.addRangeHighlighter(key, range.startOffset, range.endOffset, HighlighterLayer.ADDITIONAL_SYNTAX,
                HighlighterTargetArea.EXACT_RANGE)
        }
        val lifetime = Disposer.newDisposable(this, "Dafny coverage")
        Disposer.register(lifetime) { highlighters.forEach(RangeHighlighter::dispose) }
        colors.document.addDocumentListener(this, lifetime)
        shown[colors.document] = lifetime
    }

    // The report says nothing about the new text.
    override fun documentChanged(event: DocumentEvent) = hide(event.document)

    private fun hide(document: Document) {
        Disposer.dispose(shown.remove(document) ?: return)
        visible = shown.isNotEmpty()
    }

    fun hide() = shown.keys.toList().forEach(::hide)

    override fun dispose() = shown.clear()
}

internal class HideCoverageAction : DafnyAction() {
    override fun update(e: AnActionEvent) {
        super.update(e)
        if (e.project?.service<CoverageHighlights>()?.isShown != true) e.presentation.isEnabledAndVisible = false
    }

    override fun perform(event: AnActionEvent, project: Project, file: VirtualFile) =
        project.service<CoverageHighlights>().hide()
}
