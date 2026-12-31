package com.github.shuryak.dafny.execution

import com.github.shuryak.dafny.DafnyAction
import com.github.shuryak.dafny.DafnyCommand
import com.github.shuryak.dafny.launch
import com.github.shuryak.dafny.names.identifierAt
import com.github.shuryak.dafny.offset
import com.github.shuryak.dafny.sdk.DafnySdks
import com.intellij.execution.ExecutionException
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.notification.Notification
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.usageView.UsageInfo
import com.intellij.usages.Usage
import com.intellij.usages.UsageInfo2UsageAdapter
import com.intellij.usages.UsageTarget
import com.intellij.usages.UsageViewManager
import com.intellij.usages.UsageViewPresentation
import com.intellij.usages.impl.rules.UsageType
import org.eclipse.lsp4j.Position
import java.nio.file.Path

internal data class Assumption(val link: SourceLink, val declaration: String, val issue: String, val advice: String) {
    /** Marked with `{:axiom}`: somebody decided to trust it. */
    val intended get() = "{:axiom}" in issue
    // The IDE sorts reasons by name. This prefix puts what somebody accepted after everything else.
    val title: String get() {
        val text = "$issue. $advice".replace("`", "")
        return if (intended) "Trusted on purpose: ${text.replaceFirstChar(Char::lowercase)}" else text
    }
}

private val FINDING = Regex("""\): Warning: ([^\s:]+): (.+)\. Possible mitigation: (.+?)\.?$""")

/** Reads `dafny audit`. It also repeats usual warnings, which the editor already shows. */
internal fun assumptions(output: String): List<Assumption> = output.lineSequence().mapNotNull { line ->
    val link = sourceLink(line) ?: return@mapNotNull null
    val (declaration, issue, advice) = FINDING.find(line)?.destructured ?: return@mapNotNull null
    Assumption(link, declaration, issue, advice)
}.distinct().toList()

internal class AuditDafnyAction : DafnyAction() {
    override fun perform(event: AnActionEvent, project: Project, file: VirtualFile) {
        FileDocumentManager.getInstance().saveAllDocuments()
        AuditTask(project, file).queue()
    }
}

private class AuditTask(project: Project, private val file: VirtualFile) :
    Task.Backgroundable(project, "Auditing Dafny assumptions", true) {
    private val profile = DafnyToolProfile(file, DafnyCommand.AUDIT, fileOnly = false, arguments = null)
    private var usages: List<Usage>? = null

    override fun run(indicator: ProgressIndicator) {
        val line = profile.commandLine(DafnySdks.options(project), project.basePath?.let(Path::of))
        val output = CapturingProcessHandler(line).runProcessWithProgressIndicator(indicator)
        indicator.checkCanceled()
        if (output.exitCode != 0) return
        val found = assumptions(output.stdout)
        // Types with the same name are still different groups.
        val reasons = found.map { it.title }.distinct().associateWith { UsageType { it } }
        usages = runReadActionBlocking {
            found.mapNotNull { usage(it, line.workingDirectory, reasons.getValue(it.title)) }
        }
    }

    private fun usage(assumption: Assumption, directory: Path?, reason: UsageType): Usage? {
        val path = Path.of(assumption.link.path).let { directory?.resolve(it) ?: it }.normalize()
        val source = LocalFileSystem.getInstance().findFileByNioFile(path) ?: return null
        val psi = PsiManager.getInstance(project).findFile(source) ?: return null
        val document = FileDocumentManager.getInstance().getDocument(source) ?: return null
        val start = document.offset(Position(assumption.link.line - 1, assumption.link.column)) ?: return null
        val name = identifierAt(document.immutableCharSequence, start) ?: TextRange.from(start, 1)
        return AssumptionNode(AssumptionUsage(psi, name, assumption), reason)
    }

    override fun onSuccess() {
        val found = usages
        when {
            // The Run window shows why Dafny rejected the sources, with links to the errors.
            found == null -> profile.launch(project)
            found.isEmpty() -> Notification("Dafny", "No assumptions found",
                "Dafny found nothing in ${file.name} or its project that is trusted without a proof.",
                NotificationType.INFORMATION).notify(project)
            else -> UsageViewManager.getInstance(project).showUsages(
                UsageTarget.EMPTY_ARRAY, found.toTypedArray(), UsageViewPresentation().apply {
                    tabText = "Dafny Assumptions"
                    toolwindowTitle = "Dafny Assumptions"
                    codeUsagesString = "Trusted without a proof"
                    isOpenInNewTab = false
                    isExcludeAvailable = false
                    isUsageTypeFilteringAvailable = false
                }
            )
        }
    }

    override fun onThrowable(error: Throwable) {
        if (error is ExecutionException) Messages.showErrorDialog(project, error.message.orEmpty(), profile.name)
        else super.onThrowable(error)
    }
}

internal class AssumptionUsage(file: PsiFile, name: TextRange, val assumption: Assumption) :
    UsageInfo(file, name.startOffset, name.endOffset) {
    override fun getTooltipText() = "${assumption.declaration}: ${assumption.title}"
}

/** The usage view groups results by their type, so the type is the reason. */
private class AssumptionNode(info: AssumptionUsage, private val reason: UsageType) : UsageInfo2UsageAdapter(info) {
    override fun getUsageType() = reason
}
