package com.github.shuryak.dafny

import com.github.shuryak.dafny.wizard.starterFiles
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.openapi.util.SystemInfoRt
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import kotlin.io.path.readText
import kotlin.io.path.writeText

class DafnyProjectTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun nearestConfigurationWinsAndTheProjectRootIsABoundary() {
        val root = temporary.newFolder("workspace").toPath()
        val nested = Files.createDirectories(root.resolve("nested project"))
        val source = Files.createDirectories(nested.resolve("src")).resolve("Main.dfy")
        root.parent.resolve(DAFNY_CONFIG).writeText("outside workspace")
        assertEquals(source, dafnyInput(source, root))
        val outer = root.resolve(DAFNY_CONFIG)
        outer.writeText(dafnyProjectConfig("go"))
        assertEquals(outer, dafnyInput(source, root))
        assertEquals(source, dafnyInput(source, null))
        val inner = nested.resolve(DAFNY_CONFIG)
        inner.writeText(dafnyProjectConfig("py"))
        assertEquals(inner, dafnyInput(source, root))
        assertEquals(outer, dafnyInput(outer, root))
        assertEquals(inner, dafnyInput(inner, root))
        assertEquals(source, dafnyInput(source, root.resolve("other")))
    }

    @Test fun projectConfigIsVisibleOnDiskAndNeverOverwritesAnotherWriter() {
        val path = temporary.root.toPath().resolve(DAFNY_CONFIG)
        createDafnyConfig(path, DafnyBackend.GO)
        assertEquals(dafnyProjectConfig("go"), path.readText())
        path.writeText("# edited outside IDEA")
        createDafnyConfig(path, DafnyBackend.PYTHON)
        assertEquals("# edited outside IDEA", path.readText())
    }

    @Test fun templateRejectsInvalidTargetsAndBuildUsesProjectName() {
        assertThrows(IllegalArgumentException::class.java) { dafnyProjectConfig("other") }
        val input = "/work/hello.world/dfyconfig.toml"
        val command = DafnyOptions().command(DafnyCommand.BUILD, input)
        assertEquals(listOf("dafny", "build", "--output:bin/hello.world", input), command)
    }

    @Test fun verifierLocaleIsLocalToTheToolProcess() {
        val verifier = GeneralCommandLine("dafny", "verify").useVerifierLocale()
        val program = GeneralCommandLine("dafny", "run")
        assertEquals(if (SystemInfoRt.isMac) "en_US.UTF-8" else null, verifier.environment["LC_ALL"])
        assertFalse("LC_ALL" in program.environment)
    }

    @Test fun generatedProjectVerifiesBuildsAndRunsWithItsOwnTarget() {
        val options = DafnyOptions(cliPath = realDafny())
        val root = temporary.newFolder("Example").toPath()
        starterFiles(DafnyBackend.PYTHON, true).forEach { (name, text) -> root.resolve(name).writeText(text) }
        Files.createDirectories(root.resolve("bin")).resolve("Invalid.dfy").writeText("unparseable content")
        val file = dafnyInput(root.resolve("Main.dfy"), root)
        fun execute(command: DafnyCommand) =
            ProcessBuilder(options.command(command, file.toString())).directory(root.toFile()).output().success()
        assertTrue(execute(DafnyCommand.VERIFY).contains("0 errors"))
        execute(DafnyCommand.BUILD)
        assertTrue(Files.isRegularFile(root.resolve("bin/Example-py/__main__.py")))
        assertTrue(execute(DafnyCommand.RUN).contains("Hello, Dafny!"))
    }
}
