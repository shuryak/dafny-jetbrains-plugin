package com.github.shuryak.dafny.ide

import com.github.shuryak.dafny.DafnyServerControl
import com.github.shuryak.dafny.DafnySettings
import com.github.shuryak.dafny.VerifyOn
import com.github.shuryak.dafny.editor.VerificationStripe
import com.github.shuryak.dafny.lsp.StripeHover
import com.github.shuryak.dafny.lsp.Verification
import com.github.shuryak.dafny.settings.DafnyConfigurable
import com.intellij.configurationStore.saveSettings
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.vfs.LocalFileSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Font
import java.nio.file.Path
import javax.swing.JCheckBox
import javax.swing.JComboBox
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

private fun Editor.hasGhostStatement(): Boolean {
    val offset = document.text.indexOf("assert")
    return markupModel.allHighlighters.any {
        it.isValid && it.layer == HighlighterLayer.ADDITIONAL_SYNTAX &&
            offset in it.startOffset until it.endOffset && it.getTextAttributes(colorsScheme)?.fontType == Font.ITALIC
    }
}

internal suspend fun Scenario.checkSettings() {
    val editor = open("Manual.dfy")
    editor.awaitProof(6, Verification.VERIFIED)
    await("ghost assertion") { editor.hasGhostStatement() }
    val settings = project.service<DafnySettings>()
    val original = settings.state
    val panel = DafnyConfigurable(project)
    try {
        val ui = panel.createComponent()
        panel.reset()
        val controls = ui.descendants().filterIsInstance<JCheckBox>().associateBy { it.text }
        val icons = controls.getValue("Show verification icons next to declarations")
        val stripes = controls.getValue("Show a verification stripe in the gutter")
        val ghost = controls.getValue("Mark ghost statements in italics")
        val mode = ui.descendants().filterIsInstance<JComboBox<*>>().single { it.selectedItem is VerifyOn }
        suspend fun applyChanges() {
            val before = checkNotNull(client)
            check(panel.isModified)
            panel.apply()
            check(!panel.isModified)
            await("new server after Apply", 60) { client?.let { it !== before } == true }
        }
        icons.doClick(0)
        check(panel.isModified)
        panel.reset()
        check(icons.isSelected && !panel.isModified && settings.state == original)

        icons.doClick(0)
        ghost.doClick(0)
        applyChanges()
        await("stripe without icons or italics") {
            editor.proofs().isEmpty() && !editor.hasGhostStatement() &&
                editor.stripe(8)?.range?.stripe == VerificationStripe.VERIFIED
        }
        icons.doClick(0)
        stripes.doClick(0)
        mode.selectedItem = VerifyOn.NEVER
        applyChanges()
        editor.awaitProof(6, Verification.STALE)
        check(editor.stripe(8) == null && !editor.hasGhostStatement())
        perform(checkNotNull(editor.proof(6)?.clickAction), editor)
        editor.awaitProof(6, Verification.VERIFIED)
        check(editor.proof(0)?.state == Verification.STALE)
        check(editor.stripe(8) == null)
        // The caret in the body is enough, and the other declaration was left alone until now.
        editor.caretModel.moveToOffset(editor.document.text.indexOf('{') + 1)
        perform("Dafny.VerifyDeclaration", editor)
        editor.awaitProof(0, Verification.VERIFIED)
        stripes.doClick(0)
        ghost.doClick(0)
        mode.selectedItem = VerifyOn.CHANGE
        applyChanges()
        check(settings.state == original)
        editor.awaitProof(6, Verification.VERIFIED)
        val before = checkNotNull(client)
        perform("Dafny.RestartServer", editor)
        await("explicit LSP restart", 60) { client?.let { it !== before } == true }
        editor.awaitProof(6, Verification.VERIFIED)
        await("restored ghost and stripe") {
            editor.hasGhostStatement() && editor.stripe(8)?.range?.stripe == VerificationStripe.VERIFIED
        }
        check((editor.gutter as java.awt.Component).mouseListeners.count { it is StripeHover } == 1)
    } finally {
        panel.disposeUIResources()
        if (settings.state != original) {
            settings.replace(original)
            project.messageBus.syncPublisher(DafnyServerControl.TOPIC).restart()
        }
    }
}

/** The team's part is in a file of its own, which others can change. */
internal suspend fun Scenario.checkTeamSettings() {
    val editor = open("Manual.dfy")
    editor.awaitProof(6, Verification.VERIFIED)
    val directory = Path.of(root, ".idea")
    val file = directory.resolve("dafny.xml")
    suspend fun read(path: Path) = withContext(Dispatchers.IO) { if (path.exists()) path.readText() else "" }
    val settings = project.service<DafnySettings>()
    val original = settings.state
    try {
        settings.replace(original.copy(compilerOutputDir = "made", verificationVirtualCores = 1))
        saveSettings(project, forceSavingAllSettings = true)
        check("made" in read(file)) { "Shared settings: ${read(file)}" }
        check("verificationVirtualCores" !in read(file)) { "Personal settings are shared: ${read(file)}" }
        val workspace = read(directory.resolve("workspace.xml"))
        check("verificationVirtualCores" in workspace && "made" !in workspace) { workspace }

        val before = checkNotNull(client)
        val changed = read(file).replace("</component>",
            "<option name=\"verificationTimeLimit\" value=\"33\" /></component>")
        withContext(Dispatchers.IO) { file.writeText(changed) }
        LocalFileSystem.getInstance().refreshNioFiles(listOf(file))
        await("server with a setting from another computer", 60) {
            settings.state.verificationTimeLimit == 33 && client?.let { it !== before } == true
        }
        check(settings.state.verificationVirtualCores == 1 && settings.state.compilerOutputDir == "made")
    } finally {
        settings.replace(original)
        saveSettings(project, forceSavingAllSettings = true)
        project.messageBus.syncPublisher(DafnyServerControl.TOPIC).restart()
    }
    editor.awaitProof(6, Verification.VERIFIED)
}
