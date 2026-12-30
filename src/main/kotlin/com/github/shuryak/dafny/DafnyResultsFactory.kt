package com.github.shuryak.dafny

import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.OnePixelSplitter
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.content.ContentFactory
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.JBUI
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.time.format.DateTimeFormatter
import javax.swing.JComponent
import javax.swing.JTree
import javax.swing.KeyStroke
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath

internal class DafnyResultsFactory : ToolWindowFactory, DumbAware {
    override fun shouldBeAvailable(project: Project) = false

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val results = project.service<DafnyResults>()
        val view = ResultsPanel(project)
        val content = ContentFactory.getInstance().createContent(view.component, "Verification Results", false)
        content.setPreferredFocusableComponent(view.tree)
        content.setDisposer { results.detach(view) }
        toolWindow.contentManager.addContent(content)
        results.attach(view)
    }
}

internal class ResultsPanel(private val project: Project) {
    private val root = DefaultMutableTreeNode()
    private val model = DefaultTreeModel(root)
    val tree = Tree(model)
    private val details = JBTextArea().apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
        border = JBUI.Borders.empty(12)
    }
    val component = OnePixelSplitter(false, "Dafny.VerificationResults.Split", 0.4f).apply {
        firstComponent = JBScrollPane(tree)
        secondComponent = JBScrollPane(details)
    }

    init {
        tree.isRootVisible = false
        tree.showsRootHandles = true
        tree.cellRenderer = ResultRenderer()
        tree.addTreeSelectionListener { showDetails() }
        tree.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(event: MouseEvent) {
                if (event.button == MouseEvent.BUTTON1 && event.clickCount == 2 &&
                    tree.getPathForLocation(event.x, event.y) != null) navigate()
            }
        })
        tree.registerKeyboardAction(
            { navigate() }, KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), JComponent.WHEN_FOCUSED
        )
    }

    fun render(history: ProofHistory, selection: Pair<Int, Int>?) {
        val report = history.current ?: return
        val selected = selectedNode()?.userObject as? ProofResult
        val key = selection ?: selected?.let { it.line to it.column }
        root.removeAllChildren()
        val current = node(report)
        root.add(current)
        if (history.older.isNotEmpty()) {
            val previous = DefaultMutableTreeNode("Previous results (${history.older.size})")
            history.older.forEach { previous.add(node(it)) }
            root.add(previous)
        }
        model.reload()
        tree.expandPath(TreePath(current.path))
        val index = report.results.indexOfFirst { (it.line to it.column) == key }
        val target = if (index < 0) current else current.getChildAt(index) as DefaultMutableTreeNode
        tree.selectionPath = TreePath(target.path)
        tree.scrollPathToVisible(tree.selectionPath)
    }

    private fun node(report: ProofReport) = DefaultMutableTreeNode(report).apply {
        report.results.forEach { add(DefaultMutableTreeNode(it, false)) }
    }

    private fun selectedNode() = tree.lastSelectedPathComponent as? DefaultMutableTreeNode

    private fun showDetails() {
        val node = selectedNode() ?: return
        val proof = node.userObject as? ProofResult
        val report = node.userObject as? ProofReport
            ?: (node.parent as? DefaultMutableTreeNode)?.userObject as? ProofReport
        details.text = when {
            report == null -> "Select an earlier verification result."
            proof == null -> "${report.path}\n\n${report.summary.ifEmpty { "No current verification results" }}"
            else -> "${proof.name} — ${proof.status.message}\n" +
                "${report.path}:${proof.line + 1}\n\n${proof.declaration}"
        }
        details.caretPosition = 0
    }

    private fun navigate() {
        val node = selectedNode() ?: return
        val proof = node.userObject as? ProofResult ?: return
        val report = (node.parent as DefaultMutableTreeNode).userObject as ProofReport
        val file = LocalFileSystem.getInstance().findFileByPath(report.path) ?: return
        FileEditorManager.getInstance(project).openTextEditor(
            OpenFileDescriptor(project, file, proof.line, proof.column), true
        )
    }
}

private class ResultRenderer : ColoredTreeCellRenderer() {
    private val timestamp = DateTimeFormatter.ofPattern("HH:mm:ss")

    override fun customizeCellRenderer(
        tree: JTree, value: Any, selected: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean,
    ) {
        when (val item = (value as DefaultMutableTreeNode).userObject) {
            is ProofReport -> {
                append(item.fileName, SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
                append("   ${item.time.format(timestamp)}   ${item.summary}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
            }
            is ProofResult -> {
                icon = item.status.icon()
                append(item.name)
                append("   ${item.status.message}   ·   ${item.line + 1}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
            }
            else -> append(item?.toString().orEmpty(), SimpleTextAttributes.GRAYED_ATTRIBUTES)
        }
    }
}
