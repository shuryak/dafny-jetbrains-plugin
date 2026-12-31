package com.github.shuryak.dafny.lsp

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.wm.ToolWindowManager
import java.time.LocalTime

internal const val RESULTS_WINDOW = "Dafny"

internal data class ProofResult(
    val name: String,
    val line: Int,
    val column: Int,
    val status: Verification,
    val declaration: String,
)

internal data class ProofReport(
    val path: String,
    val stamp: Long,
    val results: List<ProofResult>,
    val time: LocalTime = LocalTime.now(),
) {
    val fileName get() = path.substringAfterLast('/')
    val summary: String
        get() = Verification.entries.mapNotNull { status ->
            val count = results.count { it.status == status }
            if (count == 0) null else "$count ${status.message.lowercase()}"
        }.joinToString("  ·  ")
}

private fun SymbolStatus.report(path: String, document: Document): ProofReport {
    val results = namedVerifiables.mapNotNull { symbol ->
        val start = document.offset(symbol.nameRange.start) ?: return@mapNotNull null
        val end = document.offset(symbol.nameRange.end) ?: return@mapNotNull null
        if (start >= end || symbol.nameRange.start.line != symbol.nameRange.end.line) return@mapNotNull null
        val line = symbol.nameRange.start.line
        val lineStart = document.getLineStartOffset(line)
        val lineEnd = minOf(lineStart + 512, document.getLineEndOffset(line))
        val declaration = document.getText(TextRange(lineStart, lineEnd))
        ProofResult(
            document.getText(TextRange(start, end)), line, symbol.nameRange.start.character,
            symbol.verification() ?: Verification.STALE, declaration.trim()
        )
    }.sortedWith(compareBy(ProofResult::line, ProofResult::column))
    return ProofReport(path, document.modificationStamp, results)
}

internal class ProofHistory {
    var current: ProofReport? = null
        private set
    val older = ArrayDeque<ProofReport>()

    // Dafny may check the same text again. An edit during that check must not lose the finished results.
    private var finished: ProofReport? = null

    fun update(report: ProofReport) {
        val last = current
        if (last != null && (last.path != report.path || last.stamp != report.stamp)) {
            (finished ?: last.takeIf { it.results.any(::hasVerdict) })?.let(older::addFirst)
            if (older.size > 10) older.removeLast()
            finished = null
        }
        current = report
        if (report.results.isNotEmpty() && report.results.all(::hasVerdict)) finished = report
    }

    private fun hasVerdict(result: ProofResult) =
        result.status == Verification.VERIFIED || result.status == Verification.FAILED
}

// Only collect results for the file explicitly opened from the gutter. All calls are on the EDT.
@Service(Service.Level.PROJECT)
internal class DafnyResults(private val project: Project) {
    private val history = ProofHistory()
    private var selection: Pair<Int, Int>? = null
    private var panel: ResultsPanel? = null

    fun attach(view: ResultsPanel) {
        panel = view
        view.render(history, selection)
    }

    fun detach(view: ResultsPanel) {
        if (panel === view) panel = null
    }

    fun show(path: String, document: Document, symbols: SymbolStatus, line: Int, column: Int) {
        selection = line to column
        history.update(symbols.report(path, document))
        panel?.render(history, selection)
        val window = ToolWindowManager.getInstance(project).getToolWindow(RESULTS_WINDOW) ?: return
        if (window.isAvailable) window.show() else window.setAvailable(true) { window.show() }
    }

    fun refresh(path: String, document: Document, symbols: SymbolStatus) {
        if (history.current?.path != path) return
        history.update(symbols.report(path, document))
        panel?.render(history, null)
    }

    fun invalidate(path: String, stamp: Long) {
        val last = history.current ?: return
        if (last.path != path || last.stamp == stamp || last.results.isEmpty()) return
        history.update(ProofReport(path, stamp, emptyList()))
        panel?.render(history, null)
    }
}
