package com.github.shuryak.dafny.lsp

import com.github.shuryak.dafny.isDafnySource
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.JBPopupFactory.ActionSelectionAid
import com.intellij.openapi.ui.popup.ListPopup
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.impl.status.EditorBasedStatusBarPopup
import com.intellij.openapi.wm.impl.status.widget.StatusBarEditorBasedWidgetFactory
import com.intellij.platform.lsp.api.LspServerState
import com.intellij.util.messages.MessageBusConnection
import com.intellij.util.messages.Topic

/** Dafny has something new to say about a file, or its server started or stopped. */
internal fun interface DafnyStatusListener {
    fun statusChanged()

    companion object {
        @Topic.ProjectLevel
        val TOPIC = Topic("Dafny status", DafnyStatusListener::class.java, Topic.BroadcastDirection.NONE)
    }
}

internal const val STATUS_WIDGET = "Dafny.Status"

/** A proof can take minutes, and only the status bar tells that Dafny is still busy with it. */
internal class DafnyStatusWidgetFactory : StatusBarEditorBasedWidgetFactory() {
    override fun getId() = STATUS_WIDGET
    override fun getDisplayName() = "Dafny Verification"
    override fun createWidget(project: Project): StatusBarWidget = DafnyStatusWidget(project)
}

private class DafnyStatusWidget(project: Project) : EditorBasedStatusBarPopup(project, false) {
    override fun ID() = STATUS_WIDGET

    override fun createInstance(project: Project): StatusBarWidget = DafnyStatusWidget(project)

    override fun getWidgetState(file: VirtualFile?): WidgetState {
        val status = file?.takeIf { it.isDafnySource }?.let { dafnyStatus(project, it) } ?: return WidgetState.HIDDEN
        return WidgetState("Dafny commands", "Dafny: $status", true)
    }

    override fun createPopup(context: DataContext): ListPopup? {
        val commands = ActionManager.getInstance().getAction("Dafny.Menu") as? ActionGroup ?: return null
        return JBPopupFactory.getInstance()
            .createActionGroupPopup("Dafny", commands, context, ActionSelectionAid.SPEEDSEARCH, false)
    }

    override fun registerCustomListeners(connection: MessageBusConnection) {
        connection.subscribe(DafnyStatusListener.TOPIC, DafnyStatusListener { update() })
    }
}

/** Null without a server, for example in a project that isn't trusted. */
internal fun dafnyStatus(project: Project, file: VirtualFile): String? {
    val client = dafnyClients(project).firstOrNull() ?: return null
    return when {
        (client.descriptor as? DafnyDescriptor)?.failed == true -> "stopped"
        client.state != LspServerState.Running -> "starting…"
        else -> project.serviceIfCreated<DafnyDecorations>()?.status(file) ?: "checking…"
    }
}
