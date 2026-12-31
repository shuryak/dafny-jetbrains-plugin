package com.github.shuryak.dafny.lsp

import com.github.shuryak.dafny.DafnyOptions
import com.github.shuryak.dafny.editor.DafnyColors
import com.github.shuryak.dafny.names.Source
import com.github.shuryak.dafny.names.SymbolKind
import com.github.shuryak.dafny.names.enclosing
import com.github.shuryak.dafny.names.identifierAt
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.Disposer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.TextDocumentPositionParams
import java.util.concurrent.CompletableFuture

internal class DafnyEditorView(
    val source: DafnyDescriptor,
    private val editor: Editor,
    private val options: DafnyOptions,
    private val scope: CoroutineScope,
    // Stays hidden until the current version resolves.
    published: PublishedFile? = null,
) {
    private enum class Phase { EDITING, FAILED, RESOLVED }
    private data class TrackedIcon(val marker: RangeHighlighter, val name: String)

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

    private val navigation = DafnyNavigation(editor, source, scope)
    private val gutter = if (options.displayVerificationStripe) StripeGutter(editor, ::inspect) else null
    private val icons = mutableMapOf<Int, TrackedIcon>()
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
            view.syncIcons(icons.mapValues { it.value.marker.gutterIconRenderer as StatusIcon })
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
        navigation.invalidate()
        phase = Phase.EDITING
        receivedLines = false
        ghosts.forEach { it.dispose() }
        ghosts.clear()
        explain(emptyList())

        // Range highlighters track insertions and deletions. Keep surviving names in
        // their new positions but never allow a click to verify an obsolete position.
        val old = icons.values.toList()
        icons.clear()
        for (item in old) {
            val marker = item.marker
            if (!marker.isValid || marker.endOffset - marker.startOffset != item.name.length ||
                !document.charsSequence.regionMatches(marker.startOffset, item.name, 0, item.name.length)
            ) {
                marker.dispose()
                continue
            }
            val line = document.getLineNumber(marker.startOffset)
            val icon = marker.gutterIconRenderer as StatusIcon
            val column = marker.startOffset - document.getLineStartOffset(line)
            if (!icon.outdated || line != icon.line || column != icon.column) {
                marker.gutterIconRenderer = icon.copy(line = line, column = column, outdated = true)
            }
            icons.put(line, item)?.marker?.dispose()
        }
        declarationLines = icons.keys.sorted()
        paintStripes()
    }

    private fun compilation(update: CompilationStatus, version: Int) {
        when {
            update.failed -> {
                phase = Phase.FAILED
                navigation.invalidate()
                // Dafny may announce pending proofs for the new text right before it fails to parse.
                for (item in icons.values) {
                    val icon = item.marker.gutterIconRenderer as StatusIcon
                    if (!icon.outdated) item.marker.gutterIconRenderer = icon.copy(outdated = true)
                }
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

    /** Shows the results and checks the declaration again or cancels its running check. */
    fun click(icon: StatusIcon) {
        if (source.runningClient()?.getDocumentVersion(document) != icon.version) return
        val start = Position(icon.line, icon.column)
        showResults(start)
        request(start, if (icon.state == Verification.PENDING) DafnyServer::cancelVerifySymbol else DafnyServer::verifySymbol)
    }

    /** Does the same for the declaration at the caret, but lets a running check go on. */
    fun verify() {
        val proof = proofAt(editor.caretModel.offset) ?: return editor.information("Nothing to verify at the caret")
        val start = proof.nameRange.start
        showResults(start)
        if (proof.verification() != Verification.PENDING) request(start, DafnyServer::verifySymbol)
    }

    private fun showResults(start: Position) {
        val file = FileDocumentManager.getInstance().getFile(document) ?: return
        val symbols = lastSymbols ?: return
        source.project.service<DafnyResults>().show(file.path, document, symbols, start.line, start.character)
    }

    private fun request(start: Position, command: DafnyServer.(TextDocumentPositionParams) -> CompletableFuture<Boolean>) {
        val client = source.runningClient() ?: return
        val file = FileDocumentManager.getInstance().getFile(document) ?: return
        val params = TextDocumentPositionParams(client.getDocumentIdentifier(file), start)
        scope.launch { client.sendRequest { (it as DafnyServer).command(params) } }
    }

    /** The proof of the innermost declaration around [offset] that has one. */
    private fun proofAt(offset: Int): Verifiable? {
        val proofs = lastSymbols?.namedVerifiables.orEmpty()
            .mapNotNull { proof -> document.offset(proof.nameRange.start)?.let { it to proof } }
        val source = Source("", document.immutableCharSequence)
        for (owner in source.enclosing(offset)) {
            proofs.firstOrNull { it.first == owner.start }?.let { return it.second }
            if (owner.kind != SymbolKind.CALLABLE) continue
            // A constructor may have no name of its own.
            val range = source.tokens[owner.extent.first].start until source.tokens[owner.extent.last].end
            proofs.firstOrNull { it.first in range }?.let { return it.second }
        }
        return null
    }

    private fun inspect(line: Int) {
        if (stamp != document.modificationStamp || phase != Phase.RESOLVED) return
        val starts = lastSymbols?.namedVerifiables.orEmpty().map { it.nameRange.start }
        showResults(starts.filter { it.line <= line }.maxByOrNull { it.line } ?: return)
    }

    private fun symbols(update: SymbolStatus) {
        lastSymbols = update
        // Dafny emits an empty symbol list before ParsingFailed. It does not mean
        // every declaration has been removed from the document.
        if (phase == Phase.FAILED || update.namedVerifiables.isEmpty() && phase != Phase.RESOLVED) return
        val version = update.version ?: return
        val lines = update.lines()
        navigation.declarations = lines
        val newStarts = lines.keys.sorted()
        if (newStarts != declarationLines) {
            declarationLines = newStarts
            paintStripes()
        }
        if (options.displayGutterStatus) {
            syncIcons(lines.mapValues { (line, status) -> StatusIcon(status.state, line, status.column, version) })
        }
    }

    private fun syncIcons(lines: Map<Int, StatusIcon>) {
        icons.entries.removeIf { (line, item) ->
            val remove = line !in lines || !item.marker.isValid
            if (remove) item.marker.dispose()
            remove
        }
        for ((line, icon) in lines) {
            if (line !in 0 until document.lineCount) continue
            val start = document.offset(Position(line, icon.column))
            val range = start?.let { identifierAt(document.charsSequence, it) }
            if (range == null) {
                icons.remove(line)?.marker?.dispose()
                continue
            }
            val current = icons[line]?.marker
            if (current != null && current.startOffset == range.startOffset && current.endOffset == range.endOffset) {
                if (current.gutterIconRenderer != icon) current.gutterIconRenderer = icon
                icons[line] = TrackedIcon(current, document.getText(range))
                continue
            }
            val marker = editor.markupModel.addRangeHighlighter(
                range.startOffset, range.endOffset,
                HighlighterLayer.ADDITIONAL_SYNTAX, null, HighlighterTargetArea.EXACT_RANGE
            ).apply { gutterIconRenderer = icon }
            current?.dispose()
            icons[line] = TrackedIcon(marker, document.getText(range))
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
        Disposer.dispose(navigation)
        gutter?.dispose()
        explanations.forEach { Disposer.dispose(it) }
        icons.values.forEach { it.marker.dispose() }
        ghosts.forEach { it.dispose() }
    }
}
