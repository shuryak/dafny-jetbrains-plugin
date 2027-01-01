package com.github.shuryak.dafny.lsp

import com.github.shuryak.dafny.DafnyOptions
import com.github.shuryak.dafny.editor.DafnyColors
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.util.Disposer
import kotlinx.coroutines.CoroutineScope

/** What Dafny knows about the text of one editor and how the editor shows it. See ProofCommands for the clicks. */
internal class DafnyEditorView(
    val source: DafnyDescriptor,
    val editor: Editor,
    private val options: DafnyOptions,
    val scope: CoroutineScope,
    // Stays hidden until the current version resolves.
    published: PublishedFile? = null,
) {
    private enum class Phase { EDITING, FAILED, RESOLVED }

    val document = editor.document
    var stamp = document.modificationStamp
        private set
    private var phase = Phase.EDITING
    val resolved get() = phase == Phase.RESOLVED && stamp == document.modificationStamp

    /** Sorted first lines of the declarations with proofs. */
    var declarationLines = emptyList<Int>()
        private set
    var lastSymbols = published?.symbols
        private set
    private var lastGhosts = published?.ghosts
    private var ranges = published?.stripes.orEmpty()
    private var receivedLines = false
    private var counterexample = emptyList<CounterexampleState>()

    private val gutter = if (options.displayVerificationStripe) StripeGutter(editor, ::inspect) else null
    private val icons = ProofIcons(editor)
    private val ghosts = mutableListOf<RangeHighlighter>()
    private val explanations = mutableListOf<Inlay<*>>()

    fun copyTo(other: Editor) = DafnyEditorView(source, other, options, scope).also { view ->
        view.phase = phase
        view.receivedLines = receivedLines
        view.ranges = ranges
        view.declarationLines = declarationLines
        view.lastSymbols = lastSymbols
        view.lastGhosts = lastGhosts
        if (phase == Phase.RESOLVED) {
            lastSymbols?.let(view::symbols)
            lastGhosts?.let(view::ghosts)
        } else {
            view.icons.show(icons.current)
        }
        view.paintStripes()
        view.explain(counterexample)
    }

    fun explain(states: List<CounterexampleState>) {
        explanations.forEach { Disposer.dispose(it) }
        explanations.clear()
        counterexample = states
        // Each failing path has its own states, so one line can show several alternatives.
        val labels = states.mapNotNull { state -> state.label?.let { state.position.line to it } }.distinct()
        for ((line, label) in labels) {
            if (line !in 0 until document.lineCount) continue
            val end = document.getLineEndOffset(line)
            editor.inlayModel.addAfterLineEndElement(end, true, CounterexampleRenderer(label))
                ?.let(explanations::add)
        }
    }

    fun accept(update: DafnyUpdate, version: Int) {
        edited()
        when (update) {
            is CompilationStatus -> compilation(update, version)
            is SymbolStatus -> symbols(update)
            is VerificationLines -> stripes(update.stripes)
            is GhostDiagnostics -> if (options.markGhostStatements) ghosts(update)
        }
    }

    fun edited() {
        if (stamp == document.modificationStamp) return
        stamp = document.modificationStamp
        phase = Phase.EDITING
        receivedLines = false
        ghosts.forEach { it.dispose() }
        ghosts.clear()
        explain(emptyList())

        icons.edited()
        declarationLines = icons.current.keys.sorted()
        paintStripes()
    }

    private fun compilation(update: CompilationStatus, version: Int) {
        when {
            update.failed -> {
                phase = Phase.FAILED
                // Dafny may announce pending proofs for the new text right before it fails to parse.
                icons.expire()
                paintStripes()
            }
            update.resolved -> {
                phase = Phase.RESOLVED
                // Dafny suppresses unchanged snapshots, e.g. after a comment edit.
                // Rebind only after this version has resolved successfully.
                lastSymbols?.let {
                    if (it.version != version || it.namedVerifiables.isEmpty()) symbols(it.copy(version = version))
                }
                lastGhosts?.let { if (it.version != version) ghosts(it.copy(version = version)) }
                paintStripes()
            }
        }
    }

    private fun stripes(snapshot: Set<StripeRange>) {
        if (gutter == null) return
        ranges = snapshot
        receivedLines = true
        paintStripes()
    }

    private fun paintStripes() {
        if (gutter == null) return
        val visible = when (phase) {
            Phase.RESOLVED -> ranges
            Phase.FAILED -> outdatedRanges(document.lineCount, if (receivedLines) ranges else emptySet())
            Phase.EDITING -> if (receivedLines) ranges else outdatedRanges(document.lineCount, emptySet())
        }
        gutter.update(splitStripes(visible, declarationLines))
    }

    private fun symbols(update: SymbolStatus) {
        lastSymbols = update
        // Dafny emits an empty symbol list before ParsingFailed. It does not mean
        // every declaration has been removed from the document.
        if (phase == Phase.FAILED || update.namedVerifiables.isEmpty() && phase != Phase.RESOLVED) return
        val version = update.version ?: return
        val lines = update.lines()
        val newStarts = lines.keys.sorted()
        if (newStarts != declarationLines) {
            declarationLines = newStarts
            paintStripes()
        }
        if (options.displayGutterStatus) {
            icons.show(lines.mapValues { (line, status) -> StatusIcon(status.state, line, status.column, version) })
        }
    }

    private fun ghosts(update: GhostDiagnostics) {
        lastGhosts = update
        ghosts.forEach { it.dispose() }
        ghosts.clear()
        for (statement in update.diagnostics) {
            val start = document.offset(statement.range.start) ?: continue
            val end = document.offset(statement.range.end) ?: continue
            if (start >= end) continue
            ghosts += editor.markupModel.addRangeHighlighter(
                DafnyColors.GHOST, start, end, HighlighterLayer.ADDITIONAL_SYNTAX, HighlighterTargetArea.EXACT_RANGE
            )
        }
    }

    fun dispose() {
        gutter?.dispose()
        explanations.forEach { Disposer.dispose(it) }
        icons.dispose()
        ghosts.forEach { it.dispose() }
    }
}
