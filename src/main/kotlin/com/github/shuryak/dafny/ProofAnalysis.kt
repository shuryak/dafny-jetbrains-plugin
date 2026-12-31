package com.github.shuryak.dafny

import com.github.shuryak.dafny.names.Source
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.platform.lsp.api.customization.LspDiagnosticsSupport
import com.intellij.psi.PsiFile
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.Range

/** Turns on warnings about parts of a proof that are unused or contradict each other. */
internal class AnalyzeProofsAction : DumbAwareToggleAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        super.update(e)
        e.presentation.isEnabledAndVisible = e.sourceEditor() != null
    }

    override fun isSelected(e: AnActionEvent) = e.project?.service<DafnySettings>()?.state?.analyzeProofs == true

    override fun setSelected(e: AnActionEvent, state: Boolean) {
        val project = e.project ?: return
        val settings = project.service<DafnySettings>()
        settings.replace(settings.state.copy(analyzeProofs = state))
        project.messageBus.syncPublisher(DafnyServerControl.TOPIC).restart()
    }
}

/** Dafny reports what a proof doesn't need but offers no way to fix it. */
internal class DafnyDiagnostics : LspDiagnosticsSupport() {
    override fun createAnnotation(
        holder: AnnotationHolder, diagnostic: Diagnostic, textRange: TextRange, quickFixes: List<IntentionAction>
    ) {
        // The type of `Diagnostic.message` differs between 2026.2 and 2026.3.
        val message = getMessage(diagnostic)
        val fix = ProofFix.entries.firstOrNull { it.message in message }
        val fixes = if (fix == null) quickFixes else quickFixes + ProofFixAction(fix, diagnostic.range)
        super.createAnnotation(holder, diagnostic, textRange, fixes)
    }
}

internal class Replacement(val range: TextRange, val text: String)

internal enum class ProofFix(val message: String, val title: String) {
    REMOVE_REQUIRES("unnecessary requires clause", "Remove unnecessary requires clause") {
        override fun replacement(text: CharSequence, range: TextRange): Replacement? {
            val source = Source("", text)
            val first = source.indexAt(range.startOffset)
            val last = source.indexAt(range.endOffset - 1)
            if (first < 0 || last < first) return null
            // Attributes and a label can stand between the keyword and the condition.
            val keyword = (first - 1 downTo maxOf(0, first - MAX_PREFIX)).firstOrNull { source.text(it) == "requires" } ?: return null
            if (source.text(last + 1) !in AFTER_CLAUSE) return null
            var start = source.tokens[keyword].start
            var end = source.tokens[last].end
            val lineStart = text.lastIndexOf('\n', start - 1) + 1
            val lineEnd = text.indexOf('\n', end).let { if (it < 0) text.length else it }
            if (text.subSequence(lineStart, start).isBlank() && text.subSequence(end, lineEnd).isBlank()) {
                start = lineStart
                end = minOf(lineEnd + 1, text.length)
            } else while (end < text.length && text[end] == ' ') end++
            return Replacement(TextRange(start, end), "")
        }
    },
    EXPECT_CONTRADICTION("Use the `{:contradiction}` attribute", "Mark as a proof by contradiction") {
        override fun replacement(text: CharSequence, range: TextRange): Replacement? {
            if (!text.startsWith("assert", range.startOffset)) return null
            return Replacement(TextRange.from(range.startOffset + "assert".length, 0), " {:contradiction}")
        }
    };

    /** Null if the source no longer matches the warning. */
    abstract fun replacement(text: CharSequence, range: TextRange): Replacement?

    private companion object {
        const val MAX_PREFIX = 12
        val AFTER_CLAUSE = setOf("requires", "ensures", "modifies", "reads", "decreases", "{", "", "}", "method",
            "function", "predicate", "lemma", "ghost", "static", "class", "module", "datatype", "const")
    }
}

private class ProofFixAction(private val fix: ProofFix, private val place: Range) : IntentionAction, DumbAware {
    override fun getText() = fix.title
    override fun getFamilyName() = fix.title
    override fun startInWriteAction() = true

    private fun replacement(editor: Editor): Replacement? {
        val document = editor.document
        val start = document.offset(place.start) ?: return null
        val end = document.offset(place.end)?.takeIf { it >= start } ?: return null
        return fix.replacement(document.immutableCharSequence, TextRange(start, end))
    }

    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?) =
        editor != null && replacement(editor) != null

    override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {
        val change = replacement(editor ?: return) ?: return
        editor.document.replaceString(change.range.startOffset, change.range.endOffset, change.text)
    }
}
