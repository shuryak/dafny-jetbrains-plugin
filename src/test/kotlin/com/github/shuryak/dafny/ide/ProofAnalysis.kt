package com.github.shuryak.dafny.ide

import com.github.shuryak.dafny.execution.DafnyToolProfile
import com.intellij.execution.impl.ConsoleViewImpl

internal suspend fun Scenario.checkProofAnalysis() {
    val editor = open("analysis/Review.dfy")
    val code = execute("proof analysis", { it is DafnyToolProfile && it.name == "Dafny proof analysis — Review.dfy" }) {
        perform("Dafny.Analyze", editor)
    }
    // Another file of the same project has a false assertion and must stay out of it.
    check(code == 0) { "Proof analysis exited with $code" }
    val proofs = proofTree().allTests.filter { it.isLeaf }
    check(proofs.map { it.name }.toSet() == setOf("Square", "Trusted", "Shift", "Never") && proofs.all { it.isPassed }) {
        "Proofs: ${proofs.map { it.name }}"
    }
    val console = proofConsole().console as ConsoleViewImpl
    await("findings after the verdict") {
        console.flushDeferredText()
        "Parts of proofs to review: 2" in console.text
    }
    snapshot("proof-analysis")
}

internal suspend fun Scenario.checkAssertions() {
    val editor = open("analysis/Broken.dfy")
    val text = editor.document.text
    editor.caretModel.moveToOffset(text.indexOf("assert"))
    val code = execute("single assertions", { it is DafnyToolProfile && it.name == "Dafny assertions — Broken" }) {
        perform("Dafny.MeasureAssertions", editor)
    }
    check(code == 4) { "Assertions exited with $code" }
    val (assertion) = proofTree().allTests.filter { it.isLeaf }
    check(assertion.isDefect && assertion.name.endsWith("assertion always holds")) { "Assertion: ${assertion.name}" }
    snapshot("assertions")
    editor.caretModel.moveToOffset(0)
    openResult(assertion)
    await("caret at the assertion") { editor.caretModel.offset == text.indexOf("assert") }
}
