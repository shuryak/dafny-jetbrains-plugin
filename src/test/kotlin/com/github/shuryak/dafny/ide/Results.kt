package com.github.shuryak.dafny.ide

import com.github.shuryak.dafny.editor.VerificationStripe
import com.github.shuryak.dafny.lsp.ProofReport
import com.github.shuryak.dafny.lsp.ProofResult
import com.github.shuryak.dafny.lsp.RESULTS_WINDOW
import com.github.shuryak.dafny.lsp.Verification
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.ScrollType
import java.awt.event.MouseEvent
import javax.swing.JComponent
import javax.swing.JTextArea
import javax.swing.JTree
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.TreePath

private suspend fun Editor.inspectStripe(line: Int) {
    val position = LogicalPosition(line, 0)
    caretModel.moveToLogicalPosition(position)
    scrollingModel.scrollToCaret(ScrollType.CENTER)
    val gutter = gutter as JComponent
    val y = logicalPositionToXY(position).y + lineHeight / 2
    await("visible amber stripe") {
        gutter.visibleRect.contains(1, y) && stripe(line)?.range?.stripe == VerificationStripe.CONTEXT
    }
    fun event(id: Int, x: Int, button: Int = MouseEvent.NOBUTTON) =
        MouseEvent(gutter, id, System.currentTimeMillis(), 0, x, y, 1, false, button)
    var x = -1
    await("clickable amber stripe") {
        gutter.paintImmediately(gutter.visibleRect)
        x = (0 until gutter.width).firstOrNull {
            stripe(line)?.canDoAction(this, event(MouseEvent.MOUSE_MOVED, it)) == true
        } ?: -1
        x >= 0
    }
    val renderer = checkNotNull(stripe(line))
    gutter.dispatchEvent(event(MouseEvent.MOUSE_MOVED, x))
    val click = event(MouseEvent.MOUSE_RELEASED, x, MouseEvent.BUTTON1)
    renderer.doAction(this, click)
    check(click.isConsumed)
}

private fun JTree.selected() = (lastSelectedPathComponent as? DefaultMutableTreeNode)?.userObject as? ProofResult
private fun DefaultMutableTreeNode.child(index: Int) = getChildAt(index) as DefaultMutableTreeNode

internal suspend fun Scenario.checkResults() {
    val editor = open("Usages.dfy")
    editor.awaitProof(1, Verification.VERIFIED)
    editor.awaitProof(14, Verification.FAILED)
    perform(checkNotNull(editor.proof(1)?.clickAction), editor)
    val window = checkNotNull(windows.getToolWindow(RESULTS_WINDOW))
    await("Verification Results tool window") { window.isVisible && window.contentManager.contentCount == 1 }
    val content = checkNotNull(window.contentManager.selectedContent)
    check(content.displayName == "Verification Results")
    val tree = content.component.descendants().filterIsInstance<JTree>().single()
    val details = content.component.descendants().filterIsInstance<JTextArea>().single()
    await("selected declaration in results") { tree.selected()?.name == "Increment" }
    check(!details.isEditable && "method Increment" in details.text)
    editor.inspectStripe(16)
    await("amber segment links to adjacent failed assertion") {
        editor.caretModel.logicalPosition == LogicalPosition(17, 2) &&
            tree.selected()?.let { it.name == "SecondCaller" && it.status == Verification.FAILED } == true
    }
    check("Usages.dfy:15" in details.text && "Verification failed" in details.text)
    val root = tree.model.root as DefaultMutableTreeNode
    check(root.child(0).childCount == 4)
    for (index in listOf(1, 2)) {
        val node = root.child(0).child(index)
        val proof = node.userObject as ProofResult
        val path = TreePath(node.path)
        tree.selectionPath = path
        tree.scrollPathToVisible(path)
        tree.requestFocusInWindow()
        await("result tree focus") { focus === tree }
        if (index == 1) tree.enter() else tree.doubleClick(checkNotNull(tree.getPathBounds(path)))
        await("navigate to ${proof.name}") {
            manager.selectedTextEditor === editor && focus === editor.contentComponent &&
                editor.caretModel.logicalPosition == LogicalPosition(proof.line, proof.column)
        }
    }

    val digit = editor.document.text.indexOf("== 4;") + 3
    edit { editor.document.replaceString(digit, digit + 1, "3") }
    try {
        editor.awaitProof(14, Verification.VERIFIED)
        await("preserve failed snapshot after repair") {
            root.childCount == 2 && (root.child(0).userObject as ProofReport).results
                .any { it.name == "SecondCaller" && it.status == Verification.VERIFIED }
        }
        val old = root.child(1).child(0)
        val snapshot = old.userObject as ProofReport
        check(snapshot.results.single { it.name == "SecondCaller" }.status == Verification.FAILED)
        tree.selectionPath = TreePath(old.child(2).path)
        check("Verification failed" in details.text)
    } finally {
        edit { editor.document.replaceString(digit, digit + 1, "4") }
    }
}
