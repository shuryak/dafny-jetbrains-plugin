package com.github.shuryak.dafny.ide

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Path
import kotlin.io.path.readLines
import kotlin.io.path.writeText

// Only packaged into the test plugin. Never exit an IDE that opened a different project.
class DafnyIdeSuite : ProjectActivity {
    override suspend fun execute(project: Project) {
        val root = System.getProperty("dafny.test.project") ?: return
        if (project.basePath != root) return
        val output = Path.of(root).parent
        val code = try {
            withContext(Dispatchers.EDT) {
                val scenario = Scenario(project, root)
                scenario.run()
            }
            withContext(Dispatchers.IO) {
                // The log also keeps earlier runs.
                val blamed = PathManager.getLogDir().resolve("idea.log").readLines()
                    .takeLastWhile { "IDE STARTED" !in it }.filter { "Plugin to blame: Dafny Language" in it }
                check(blamed.isEmpty()) { "The IDE reported ${blamed.size} errors of the plugin, see idea.log" }
            }
            withContext(Dispatchers.IO) { output.resolve("passed").writeText("OK") }
            println("IDE PASS all Dafny scenarios")
            0
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            failure.printStackTrace()
            withContext(Dispatchers.IO) { output.resolve("failed.txt").writeText(failure.stackTraceToString()) }
            1
        }
        val app = ApplicationManager.getApplication()
        app.invokeLater { app.exit(true, true, false, code) }
    }
}
