package com.github.shuryak.dafny.ide

import com.github.shuryak.dafny.execution.AssumptionUsage
import com.github.shuryak.dafny.execution.DafnyToolProfile
import com.intellij.notification.Notification
import com.intellij.notification.Notifications
import com.intellij.usages.UsageInfo2UsageAdapter
import com.intellij.usages.UsageViewManager
import kotlinx.coroutines.CompletableDeferred

internal suspend fun Scenario.checkAudit() {
    val editor = open("analysis/Review.dfy")
    val original = editor.document.text
    fun found() = UsageViewManager.getInstance(project).selectedUsageView?.usages.orEmpty()
        .filterIsInstance<UsageInfo2UsageAdapter>().filter { it.usageInfo is AssumptionUsage }
    fun declarations() = found().map { (it.usageInfo as AssumptionUsage).assumption.declaration }.toSet()
    try {
        // The audit reads files from the disk, so it must save this edit first.
        edit { editor.document.insertString(original.indexOf("y := x"), "assume x > 5;\n  ") }
        perform("Dafny.Audit", editor)
        await("assumptions in the usage view", 60) { declarations() == setOf("Trusted", "Shift") }
        check(found().all { it.usageType.toString() == (it.usageInfo as AssumptionUsage).assumption.title })
        snapshot("audit")
        val assume = found().single { (it.usageInfo as AssumptionUsage).assumption.declaration == "Shift" }
        assume.navigate(true)
        await("assume statement") {
            manager.selectedTextEditor?.caretModel?.offset == editor.document.text.indexOf("assume x > 5")
        }
        edit { editor.document.insertString(0, "method Broken( {\n") }
        val code = execute("audit of a broken file", { it is DafnyToolProfile && it.name == "Dafny audit — Review.dfy" }) {
            perform("Dafny.Audit", editor)
        }
        check(code == 2) { "Audit of a broken file exited with $code" }
    } finally {
        edit { editor.document.setText(original) }
    }
    val clean = open("run/Hello.dfy")
    kotlin.run {
        val told = CompletableDeferred<Unit>()
        val connection = project.messageBus.connect()
        try {
            connection.subscribe(Notifications.TOPIC, object : Notifications {
                override fun notify(notification: Notification) {
                    if (notification.title == "No assumptions found") told.complete(Unit)
                }
            })
            perform("Dafny.Audit", clean)
            await("message about a clean project", 60) { told.isCompleted }
        } finally {
            connection.disconnect()
        }
    }
}
