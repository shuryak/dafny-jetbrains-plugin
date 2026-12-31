package com.github.shuryak.dafny.ide

import com.github.shuryak.dafny.execution.DafnyConfigurationProducer
import com.github.shuryak.dafny.execution.DafnyRunConfiguration
import com.github.shuryak.dafny.execution.RunIcon
import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.actions.RunConfigurationProducer
import com.intellij.execution.testframework.TestsUIUtil
import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.Editor

private fun Editor.testIcons() = markupModel.allHighlighters.filter { it.isValid }
    .mapNotNull { it.gutterIconRenderer as? RunIcon }.filter { it.test }.associateBy { it.method }

internal suspend fun Scenario.checkTests() {
    val editor = open("testing/Shop.dfy")
    val text = editor.document.text
    await("an icon for each test") { editor.testIcons().keys == setOf("Shop.AddsPrices", "Shop.IsFree?") }

    suspend fun click(test: String, expected: Int) {
        val code = execute(test, { it is DafnyRunConfiguration && it.options.testing && it.options.testMethod == test }) {
            perform(checkNotNull(editor.testIcons().getValue(test).clickAction), editor)
        }
        check(code == expected) { "$test exited with $code, expected $expected" }
        // A name is a regular expression for Dafny, so a loose one would run other tests too.
        val leaves = proofTree().allTests.filter { it.isLeaf }
        check(leaves.map { it.name } == listOf(test)) { "Tests: ${leaves.map { it.name }}" }
    }
    click("Shop.AddsPrices", 0)
    val passed = proofTree().allTests.single { it.isLeaf }
    check(passed.isPassed)
    checkNotNull(TestsUIUtil.getOpenFileDescriptor(passed, proofConsole().properties)).navigate(true)
    await("declaration of the test") { editor.caretModel.offset == text.indexOf("AddsPrices") }

    click("Shop.IsFree?", 3)
    val failed = proofTree().allTests.single { it.isLeaf }
    check(failed.isDefect && failed.errorMessage == "not free") { "Failure: ${failed.errorMessage}" }
    checkNotNull(TestsUIUtil.getOpenFileDescriptor(failed, proofConsole().properties)).navigate(true)
    await("failed expectation") { editor.caretModel.offset == text.indexOf("expect sum == 0") }
    snapshot("test-failed")

    suspend fun atCaret(place: String): String? {
        editor.caretModel.moveToOffset(text.indexOf(place))
        val data = DataManager.getInstance().getDataContext(editor.contentComponent)
        return readAction {
            val context = ConfigurationContext.getFromContext(data, ActionPlaces.EDITOR_POPUP)
            val found = RunConfigurationProducer.getInstance(DafnyConfigurationProducer::class.java)
                .createConfigurationFromContext(context)?.configuration as? DafnyRunConfiguration
            checkNotNull(found) { "Nothing to run at $place" }.options.testMethod
        }
    }
    check(atCaret("expect sum == 3") == "Shop.AddsPrices")
    check(atCaret("sum := sum") == null) { "Code outside tests must run the program" }

    edit { editor.document.setText(text.replaceFirst("{:test} ", "")) }
    await("no icon without the attribute") { editor.testIcons().keys == setOf("Shop.IsFree?") }
    edit { editor.document.setText(text) }
    await("restored icon") { editor.testIcons().size == 2 }
}
