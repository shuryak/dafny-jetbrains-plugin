package com.github.shuryak.dafny.execution

import com.github.shuryak.dafny.DAFNY_CONFIG
import com.github.shuryak.dafny.DafnyOptions
import com.github.shuryak.dafny.dafnyProjectConfig
import com.github.shuryak.dafny.names.Source
import com.github.shuryak.dafny.sdk.DafnyInstallation
import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.GeneralCommandLine
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.readText
import kotlin.io.path.writeText

class RunPlanRegressionTest {
    @get:Rule val temporary = TemporaryFolder()
    private val root get() = temporary.root.toPath()

    @Test fun runSnapshotDoesNotShareMutableEnvironmentOrLaterEditorChanges() {
        val source = temporary.newFile("Program.dfy")
        val editor = DafnyRunOptions().apply {
            filePath = source.path
            target = "py"
            mainMethod = "Cli.Main"
            programArguments = "first"
            environment = mutableMapOf("PROMPT" to "initial value")
            inheritEnvironment = false
        }
        val snapshot = DafnyRunOptions().apply { copyFrom(editor) }
        editor.target = "go"
        editor.programArguments = "second"
        editor.environment["PROMPT"] = "changed"
        editor.inheritEnvironment = true

        val plan = snapshot.commandLine(DafnyOptions(), root)
        assertEquals("initial value", plan.environment["PROMPT"])
        assertEquals(GeneralCommandLine.ParentEnvironmentType.NONE, plan.parentEnvironmentType)
        assertEquals(
            listOf("run", "--no-verify", "--target:py", "--main-method:Cli.Main", source.path, "--", "first"),
            plan.parametersList.list
        )
    }

    @Test fun explicitFieldsReplaceAllOptionAliasesWithoutRewritingProgramArguments() {
        val config = temporary.newFile(DAFNY_CONFIG)
        val sdk = DafnyOptions(
            cliPath = "/SDK dir/Dafny.DLL", dotnetExecutablePath = "/dotnet host/dotnet",
            dafnyRunArguments = "--target=go\n-t:js\n--main-method\nOld.Main\n--no-verify:false",
            dafnyServerArguments = "--notify-ghostness:true"
        )
        val run = DafnyRunOptions().apply {
            filePath = config.name
            target = "py"
            mainMethod = "App.Cli.Main"
            dafnyArguments = """--input "lib with spaces.dfy" --target cs --main-method=Ignored"""
            programArguments = """--target:java "--main-method:literal value" "" -- """
        }
        val args = run.commandLine(sdk, root).getCommandLineList(null)
        assertEquals(
            listOf(
                "/dotnet host/dotnet", "/SDK dir/Dafny.DLL", "run", "--no-verify:false",
                "--input", "lib with spaces.dfy", "--target:py", "--main-method:App.Cli.Main",
                config.path, "--", "--target:java", "--main-method:literal value", "", "--"
            ), args
        )
    }

    @Test fun rejectsMisplacedSeparatorsBeforeProgramArgumentsCanConsumeTheInputFile() {
        val file = temporary.newFile("Example.dfy")
        val run = DafnyRunOptions().apply { filePath = file.name }
        for ((global, local) in listOf("--target:py\n--\nfirst" to "", "" to "--target:py -- second")) {
            run.dafnyArguments = local
            assertThrows(ExecutionException::class.java) {
                run.commandLine(DafnyOptions(dafnyRunArguments = global), root)
            }
        }
    }

    @Test fun staleSourceDoesNotAccidentallyRunASiblingFromTheSurvivingProject() {
        temporary.newFile(DAFNY_CONFIG)
        temporary.newFile("Other.dfy")
        val run = DafnyRunOptions().apply { filePath = "Deleted.dfy" }
        val failure = assertThrows(ExecutionException::class.java) { run.commandLine(DafnyOptions(), root) }
        assertTrue(failure.message.orEmpty().contains("Deleted.dfy"))
    }

    @Test fun looseFilesRequireAnAbsoluteAnchorAndCannotInheritAnUnrelatedWorkingDirectory() {
        val source = temporary.newFile("Example.dfy")
        val run = DafnyRunOptions().apply { filePath = source.name }
        assertThrows(ExecutionException::class.java) { run.commandLine(DafnyOptions(), null) }

        run.filePath = source.path
        val plan = run.commandLine(DafnyOptions(), null)
        assertEquals(root, plan.workingDirectory)
        assertEquals(GeneralCommandLine.ParentEnvironmentType.CONSOLE, plan.parentEnvironmentType)
        run.workingDirectory = "relative"
        assertThrows(ExecutionException::class.java) { run.commandLine(DafnyOptions(), null) }
    }

    @Test fun rerunsResolveFreshProjectFilesAndToolchains() {
        val nested = temporary.newFolder("nested").toPath()
        val source = temporary.newFile("nested/Program.dfy").toPath()
        val run = DafnyRunOptions().apply { filePath = "nested/../nested/Program.dfy" }
        fun invocation(executable: String) = run.commandLine(DafnyOptions(cliPath = executable), root)
            .getCommandLineList(null)

        assertEquals(listOf("first", "run", "--no-verify", source.toString()), invocation("first"))
        val parent = temporary.newFile(DAFNY_CONFIG)
        assertEquals(listOf("second", "run", "--no-verify", parent.path), invocation("second"))
        nested.resolve(DAFNY_CONFIG).writeText(dafnyProjectConfig("py"))
        assertEquals(nested.resolve(DAFNY_CONFIG).toString(), invocation("second").last())
        run.filePath = parent.path
        assertEquals(parent.path, invocation("second").last())
    }

    @Test fun actualNestedProjectUsesDetectedSdkAndSelectedClassInAnIsolatedRunDirectory() {
        val cli = System.getenv("DAFNY_TEST_CLI")
        assumeTrue("Set DAFNY_TEST_CLI to run the multi-file project", !cli.isNullOrBlank())
        val executable = Path.of(cli)
        val home = if (executable.isAbsolute) executable.parent else DafnyInstallation.automaticHome()
        val sdk = checkNotNull(home?.let(DafnyInstallation::inspect))
        val project = temporary.newFolder("nested").toPath()
        val src = temporary.newFolder("nested", "src").toPath()
        val work = temporary.newFolder("working dir").toPath()
        root.resolve(DAFNY_CONFIG).writeText(dafnyProjectConfig("go"))
        root.resolve("Outer.dfy").writeText("invalid outside the selected project")
        project.resolve(DAFNY_CONFIG).writeText(dafnyProjectConfig("cs"))
        src.resolve("Library.dfy").writeText("""module Library { function Tag(): string { "inner" } }""")
        val source = src.resolve("Program.dfy")
        source.writeText("""
            module App {
              import opened Library
              class Cli {
                static method Main(args: seq<string>) {
                  if |args| > 2 { print Tag(), "|", args[1], "|", args[2]; }
                }
              }
            }
        """.trimIndent())
        val run = DafnyRunOptions().apply {
            filePath = root.relativize(source).toString()
            mainMethod = Source("", source.readText()).runnableMethods.single().name
            target = "py"
            programArguments = """"two words" --right"""
            workingDirectory = root.relativize(work).toString()
            inheritEnvironment = false
            environment = mutableMapOf(
                "PATH" to System.getenv("PATH"),
                "PYTHONPYCACHEPREFIX" to root.resolve("cache").toString(),
                "DEMO" to "two=words & more"
            )
        }
        val toolchain = DafnyOptions(cliPath = sdk.home.resolve(DafnyInstallation.executable).toString())
        val builder = run.commandLine(toolchain, root).toProcessBuilder()
        assertEquals(work.toFile(), builder.directory())
        assertEquals("two=words & more", builder.environment()["DEMO"])
        assertFalse(builder.environment().containsKey("DAFNY_TEST_CLI"))
        val output = root.resolve("run.log")
        val process = builder.redirectErrorStream(true).redirectOutput(output.toFile()).start()
        try {
            assertTrue(process.waitFor(45, TimeUnit.SECONDS))
            val text = output.readText()
            assertEquals(text, 0, process.exitValue())
            assertTrue(text, text.contains("inner|two words|--right"))
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }
}
