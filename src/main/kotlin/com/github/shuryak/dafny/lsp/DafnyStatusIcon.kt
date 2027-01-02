package com.github.shuryak.dafny.lsp

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction

internal data class StatusIcon(
    val state: Verification,
    val line: Int,
    val column: Int,
    val version: Int,
    val outdated: Boolean = false,
) : GutterIconRenderer(), DumbAware {
    private val pending get() = state == Verification.PENDING

    // The IDE centers other icons in the space that their neighbors leave, so they would not form a column.
    override fun getAlignment() = Alignment.RIGHT
    override fun isNavigateAction() = !outdated

    override fun getTooltipText() = if (outdated) {
        "Dafny — Awaiting current results. Previous status: ${state.message}"
    } else {
        "Dafny — ${state.message}. " +
            if (pending) "Click to cancel and show results" else "Click to verify and show results"
    }

    override fun getClickAction() = if (outdated) null else DumbAwareAction.create { event ->
        val editor = event.getData(CommonDataKeys.EDITOR) ?: return@create
        event.project?.service<DafnyDecorations>()?.view(editor)?.click(this)
    }

    override fun getAccessibleName() = tooltipText
    override fun getIcon() = if (outdated) Verification.STALE.icon() else state.icon()
}

internal fun Verification.icon() = when (this) {
    Verification.STALE -> AllIcons.RunConfigurations.TestNotRan
    Verification.PENDING -> AllIcons.Process.Step_passive
    Verification.VERIFIED -> AllIcons.General.InspectionsOK
    Verification.FAILED -> AllIcons.General.InspectionsError
}
