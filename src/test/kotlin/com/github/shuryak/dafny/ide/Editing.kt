package com.github.shuryak.dafny.ide

import com.github.shuryak.dafny.editor.VerificationStripe
import com.github.shuryak.dafny.lsp.CompilationStatus
import com.github.shuryak.dafny.lsp.DafnyDecorations
import com.github.shuryak.dafny.lsp.DafnyDescriptor
import com.github.shuryak.dafny.lsp.STATUS_WIDGET
import com.github.shuryak.dafny.lsp.StripeHover
import com.github.shuryak.dafny.lsp.SymbolStatus
import com.github.shuryak.dafny.lsp.Verifiable
import com.github.shuryak.dafny.lsp.Verification
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.markup.LineMarkerRendererEx
import com.intellij.openapi.wm.CustomStatusBarWidget
import com.intellij.openapi.wm.WindowManager
import com.intellij.openapi.wm.impl.status.TextPanel
import kotlinx.coroutines.yield
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import java.awt.Component
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent

private fun Editor.reservesStripe() = markupModel.allHighlighters.any {
    it.isValid && (it.lineMarkerRenderer as? LineMarkerRendererEx)?.position == LineMarkerRendererEx.Position.LEFT
}

/** Text of the widget in the status bar, or null while it is hidden. */
internal fun Scenario.statusBar(): String? {
    val widget = WindowManager.getInstance().getStatusBar(project)?.getWidget(STATUS_WIDGET) as? CustomStatusBarWidget
    return widget?.component?.takeIf { it.isVisible }?.descendants()?.filterIsInstance<TextPanel>()?.firstOrNull()?.text
}

internal suspend fun Scenario.checkEditing() {
    // Dafny doesn't repeat unchanged line statuses when a closed file is opened again.
    repeat(2) {
        val view = open("Absolute.dfy")
        view.awaitProof(6, Verification.VERIFIED)
        await("stripe on opening ${it + 1}") { view.stripe(8)?.range?.stripe == VerificationStripe.VERIFIED }
        manager.closeFile(file("Absolute.dfy"))
    }
    val editor = open("Absolute.dfy")
    editor.awaitProof(6, Verification.VERIFIED)
    editor.awaitProof(0, Verification.VERIFIED)
    await("proofs in the status bar") { statusBar() == "Dafny: 2 verified" }
    await("verified assertion") { editor.stripe(8)?.range?.stripe == VerificationStripe.VERIFIED }
    val initial = checkNotNull(editor.proof(6))
    check(initial.isNavigateAction && initial.clickAction != null && initial.tooltipText.contains("Click to verify"))
    val gutter = editor.gutter as Component
    val width = gutter.preferredSize.width
    val document = editor.document
    val original = document.text
    val factory = EditorFactory.getInstance()
    val split = factory.createEditor(document, project, file("Absolute.dfy"), false, EditorKind.MAIN_EDITOR)
    val otherGutter = split.gutter as Component
    val editors = listOf(editor, split)
    // Capture intermediate resizes too. The final preferred width can hide a one-frame jump.
    val widths = mutableMapOf(gutter.width to "at the start")
    val listener = object : ComponentAdapter() {
        override fun componentResized(event: ComponentEvent) {
            widths.putIfAbsent(gutter.width, "slot=${editor.reservesStripe()} icons=${editor.proofs()}")
        }
    }
    gutter.addComponentListener(listener)
    try {
        // A second editor for the same document receives no didOpen of its own.
        check(split.proof(6) == initial && split.stripe(8)?.range == editor.stripe(8)?.range)
        check(otherGutter.mouseListeners.count { it is StripeHover } == 1)
        val start = original.indexOf("assert Absolute")
        val invalid = "var value = 4; "
        edit { document.insertString(start, invalid) }
        await("parser failure with stable markers in both editors") {
            editors.all { view ->
                view.stripe(8)?.range?.stripe == VerificationStripe.ERROR &&
                    view.proof(6)?.outdated == true && view.proof(0)?.outdated == true
            }
        }
        await("syntax error in the status bar") { statusBar() == "Dafny: syntax errors" }
        val server = checkNotNull(client)
        val source = server.descriptor as DafnyDescriptor
        val uri = server.getDocumentIdentifier(file("Absolute.dfy")).uri
        val decorations = project.service<DafnyDecorations>()
        // Proofs announced for text that does not parse must not look active.
        // Repeat the state Dafny sent last, because it stays silent about unchanged symbols later.
        val symbols = listOf(checkNotNull(split.proof(0)), checkNotNull(split.proof(6))).map {
            Verifiable(Range(Position(it.line, it.column), Position(it.line, it.column + 1)), 5)
        }
        decorations.receive(source, SymbolStatus(uri, server.getDocumentVersion(document), symbols))
        yield()
        for (view in editors) {
            check(view.proofs().size == 2 && view.proofs().all { it.outdated }) { "Active icons: ${view.proofs()}" }
            check(view.proofs().all { !it.isNavigateAction && it.clickAction == null })
            check(view.stripe(0)?.range?.stripe == VerificationStripe.OUTDATED)
        }
        check(width == gutter.preferredSize.width) { "Gutter resized on parse error" }
        val equals = start + invalid.indexOf('=')
        edit { document.insertString(equals, ":") }
        for (view in editors) view.awaitProof(6, Verification.VERIFIED)
        check(width == gutter.preferredSize.width) { "Gutter resized after recovery" }

        val digit = document.text.indexOf("== 3") + 3
        edit { document.replaceString(digit, digit + 1, "2") }
        for (view in editors) {
            view.awaitProof(6, Verification.FAILED)
            view.awaitProof(0, Verification.VERIFIED)
            await("red assertion with amber context") {
                view.stripe(8)?.range?.stripe == VerificationStripe.ERROR &&
                    view.stripe(6)?.range?.stripe == VerificationStripe.CONTEXT
            }
        }
        await("failed proof in the status bar") { statusBar() == "Dafny: 1 of 2 failed" }
        snapshot("status-bar")
        edit { document.setText(original) }
        // Without a marker in the left lane the gutter narrows and the text jumps.
        check(editors.all { it.reservesStripe() }) { "Gutter lost its stripe slot" }
        for (view in editors) {
            view.awaitProof(6, Verification.VERIFIED)
            await("green stripe after repair") { view.stripe(8)?.range?.stripe == VerificationStripe.VERIFIED }
        }
        val previous = checkNotNull(editor.proof(6)).version
        edit { document.insertString(document.getLineEndOffset(8), " // unchanged proof") }
        await("comment edit rebound to current document version") {
            editors.all { view -> view.proof(6)?.let { !it.outdated && it.version > previous } == true }
        }
        // A delayed snapshot for the preceding version must never clear current results.
        decorations.receive(source, SymbolStatus(uri, previous, emptyList()))
        yield()
        for (view in editors) {
            // Dafny checks the edited version again, so a current icon may briefly be pending.
            check(view.proofs().size == 2 && view.proofs().all { !it.outdated && it.version > previous }) {
                "A late snapshot replaced current results: ${view.proofs()}"
            }
            view.awaitProof(6, Verification.VERIFIED)
            check(view.proof(6)?.isNavigateAction == true)
        }
        check(width == gutter.preferredSize.width)
        check(widths.size == 1) { "Gutter changed width during verification: $widths" }
        // The same race in the other order: the failure follows the announced proofs.
        decorations.receive(source, CompilationStatus(uri, server.getDocumentVersion(document), "ParsingFailed"))
        await("icons outdated by a failure") { editors.all { view -> view.proofs().all { it.outdated } } }
    } finally {
        gutter.removeComponentListener(listener)
        factory.releaseEditor(split)
        if (document.text != original) edit { document.setText(original) }
    }
    check(otherGutter.mouseListeners.none { it is StripeHover })
    check(otherGutter.mouseMotionListeners.none { it is StripeHover })
    editor.awaitProof(6, Verification.VERIFIED)
}
