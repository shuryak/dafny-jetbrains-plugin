package com.github.shuryak.dafny.ide

import com.github.shuryak.dafny.DAFNY_CONFIG
import com.github.shuryak.dafny.DafnyBackend
import com.github.shuryak.dafny.DafnyServerControl
import com.github.shuryak.dafny.createDafnyConfig
import com.github.shuryak.dafny.lsp.Verification
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.codeInsight.lookup.impl.LookupImpl
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.ui.EditorNotificationPanel
import com.intellij.usages.UsageInfo2UsageAdapter
import com.intellij.usages.UsageViewManager
import com.intellij.usages.impl.UsageNode
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.JTable
import javax.swing.SwingUtilities

internal fun Editor.banner() = SwingUtilities.getWindowAncestor(contentComponent).descendants()
    .filterIsInstance<EditorNotificationPanel>().filter { it.isShowing }.map { it.text }.firstOrNull { "Dafny" in it }

/** Dafny checks a lone file without its neighbors and knows none of its names. */
internal suspend fun Scenario.checkNames() {
    val editor = open("names/Rules.dfy")
    val text = editor.document.text
    await("banner about the missing project file") {
        editor.banner() == "Dafny can't see Facts in other files without a $DAFNY_CONFIG"
    }
    snapshot("names-banner")

    suspend fun follow(name: String, from: Int, file: String, target: Int, at: Int = from + 1) {
        val source = open("names/Rules.dfy")
        source.hover(name, from, at)
        source.move(0, 0)
        source.caretModel.moveToOffset(at)
        perform(IdeActions.ACTION_GOTO_DECLARATION, source)
        await("$name in $file at $target") {
            manager.selectedEditor?.file == file("names/$file") && manager.selectedTextEditor?.caretModel?.offset == target
        }
    }
    val facts = String(file("names/Facts.dfy").contentsToByteArray())
    val steps = text.indexOf("|steps|") + 1
    follow("steps", steps, "Rules.dfy", text.indexOf("steps"))
    follow("steps", steps, "Rules.dfy", text.indexOf("steps"), at = steps + "steps".length)
    follow("Facts", text.indexOf("Facts"), "Facts.dfy", facts.indexOf("Facts"))
    follow("Fact", text.indexOf("Fact>"), "Facts.dfy", facts.indexOf("Fact ="))
    follow("Weight", text.indexOf("Weight"), "Facts.dfy", facts.indexOf("Weight"))
    follow("Known?", text.indexOf("Known?"), "Facts.dfy", facts.indexOf("Known"))

    // `Fact` is used once in its own file and four times in the other one. The popup joins uses on one line.
    suspend fun usagesOfFact() {
        val library = open("names/Facts.dfy")
        library.contentComponent.requestFocusInWindow()
        await("focus before Show Usages") { focus === library.contentComponent }
        library.awaitProof(3, Verification.VERIFIED)
        library.hover("Fact", facts.indexOf("Fact ="))
        library.follow(facts.indexOf("Fact =") + 1)
        await("usages in both files") { (focus as? JTable)?.rowCount == 3 }
        val table = focus as JTable
        fun usage(row: Int) = (table.getValueAt(row, 0) as UsageNode).usage as UsageInfo2UsageAdapter
        val files = (0 until table.rowCount).flatMap { usage(it).mergedInfos.toList() }
            .groupingBy { it.virtualFile?.name }.eachCount()
        check(files == mapOf("Facts.dfy" to 1, "Rules.dfy" to 4)) { "Usages: $files" }
        snapshot("names-usages", table)
        val row = (0 until table.rowCount).first { usage(it).file.name == "Rules.dfy" }
        val target = usage(row).navigationOffset
        table.setRowSelectionInterval(row, row)
        await("usage selected") { table.selectedRow == row && focus === table }
        table.enter()
        await("usage in the other file") {
            manager.selectedEditor?.file == file("names/Rules.dfy") && manager.selectedTextEditor?.caretModel?.offset == target
        }
    }
    usagesOfFact()
    val rulesEditor = open("names/Rules.dfy")
    rulesEditor.caretModel.moveToOffset(text.indexOf("Fact>"))
    perform(IdeActions.ACTION_FIND_USAGES, rulesEditor)
    await("usages in the Find window, also from a use") {
        UsageViewManager.getInstance(project).selectedUsageView?.usages.orEmpty()
            .flatMap { (it as UsageInfo2UsageAdapter).mergedInfos.toList() }
            .distinctBy { it.virtualFile to it.navigationOffset }.size == 5
    }
    snapshot("names-find")
    val titles = UsageViewManager.getInstance(project).selectedUsageView?.presentation
        ?.run { listOf(tabText, searchString, targetsNodeText) }
    check(titles == listOf("Fact in Project Files", "Usages of Fact", "Datatype")) { "Titles: $titles" }

    // Dafny knows the uses of a pattern variable but not its declaration.
    val library = open("names/Facts.dfy")
    library.awaitProof(3, Verification.VERIFIED)
    check(library.banner() == null) { "Unexpected banner in a file without imports" }
    val years = facts.indexOf("years")
    library.hover("years", years)
    library.move(0, 0)
    library.caretModel.moveToOffset(years + 1)
    perform(IdeActions.ACTION_GOTO_DECLARATION, library)
    await("the only use of a pattern variable") { library.caretModel.offset == facts.lastIndexOf("years") }
    // The server answers for `Known`, but not when the caret is right after the word.
    val pattern = facts.lastIndexOf("Known")
    library.caretModel.moveToOffset(pattern + "Known".length)
    perform(IdeActions.ACTION_GOTO_DECLARATION, library)
    await("definition from the end of a word") { library.caretModel.offset == facts.indexOf("Known") }

    val rules = open("names/Rules.dfy")
    // The server also finds a project file above the directory open in the IDE.
    val outside = Path.of(root).resolveSibling(DAFNY_CONFIG)
    try {
        Files.writeString(outside, "includes = [\"${Path.of(root).fileName}/names/*.dfy\"]\n")
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(outside)
        project.messageBus.syncPublisher(DafnyServerControl.TOPIC).restart()
        await("no banner with a project file above the project") { rules.banner() == null }
        await("declarations with a project file above the project") { rules.proof(3)?.outdated == false }
    } finally {
        Files.delete(outside)
        LocalFileSystem.getInstance().refreshNioFiles(listOf(outside))
    }
    project.messageBus.syncPublisher(DafnyServerControl.TOPIC).restart()
    await("banner without the project file") { rules.banner() != null }

    val config = Path.of(root, "names", DAFNY_CONFIG)
    createDafnyConfig(config, DafnyBackend.PYTHON)
    LocalFileSystem.getInstance().refreshAndFindFileByNioFile(config)
    project.messageBus.syncPublisher(DafnyServerControl.TOPIC).restart()
    await("no banner with a project file") { rules.banner() == null }
    // Dafny may recheck only one of the open files, but it reports declarations in all of them.
    await("declarations from the restarted server") { rules.proof(3)?.outdated == false }
    follow("Weight", text.indexOf("Weight"), "Facts.dfy", facts.indexOf("Weight"))
    usagesOfFact()
}

/** Dafny offers nothing for datatypes, modules and plain names, so these come from the plugin. */
internal suspend fun Scenario.checkCompletion() {
    val editor = open("names/Rules.dfy")
    val document = editor.document
    val original = document.text
    fun lookup() = LookupManager.getActiveLookup(editor) as? LookupImpl
    fun offered() = lookup()?.items.orEmpty().map { it.lookupString }

    /** Types [text] at the start of the body of `Heavy` like a user would. */
    suspend fun type(text: String) {
        LookupManager.hideActiveLookup(project)
        edit { document.setText(original) }
        editor.caretModel.moveToOffset(original.indexOf("Weight(fact) >"))
        editor.type(text)
    }
    try {
        type("fact.")
        await("members of a datatype after a dot") { offered().toSet() == setOf("Known?", "Lost?", "id", "age") }
        snapshot("completion-members", lookup()?.component)

        type("Wei")
        await("function from an imported module") { offered().contains("Weight") }
        check(offered().count { it == "Weight" } == 1) { "Duplicate suggestions: ${offered()}" }
        snapshot("completion-names", lookup()?.component)
        checkNotNull(lookup()).currentItem = checkNotNull(lookup()).items.first { it.lookupString == "Weight" }
        perform(IdeActions.ACTION_CHOOSE_LOOKUP_ITEM, editor)
        await("call with the caret between brackets") {
            document.text.contains("{ Weight()Weight(fact)") &&
                editor.caretModel.offset == document.text.indexOf("Weight()Weight") + "Weight(".length
        }

        type("fa")
        await("declarations before keywords") { offered() == listOf("fact", "false") }
    } catch (failure: IllegalStateException) {
        throw IllegalStateException("Suggested ${offered()} in:\n${document.text}", failure)
    } finally {
        LookupManager.hideActiveLookup(project)
        edit { document.setText(original) }
    }
}
