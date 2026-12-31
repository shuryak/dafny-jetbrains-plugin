package com.github.shuryak.dafny.execution

import com.github.shuryak.dafny.DafnyOptions
import com.github.shuryak.dafny.dafnyProjectConfig
import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.GeneralCommandLine
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeUnit
import kotlin.io.path.readText
import kotlin.io.path.writeText

class DafnyExecutionTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun mainDetectionIgnoresCommentsStringsAndGhostMethods() {
        val code = """
            // method Main() {}
            /* outer /* nested */ method Main() {} */
            method Main2() {}
            method Other() {
                print "method Main() {";
                print @"method ""Main()"" }";
                var quote := '"';
            }
            ghost method Main() {}
            method /* trivia */ {:test} Main(args: seq<string>) {}
        """.trimIndent()
        assertEquals(listOf(EntryMethod("Main", code.lastIndexOf("Main"), test = true)), mainMethods(code))
        assertTrue(RunIcon("Main").isNavigateAction)
    }

    @Test fun entryPointsKeepTheirQualifiedModuleAndClassNames() {
        val code = """
            module Outer.Inner {
                class App { static method Main() {} }
                method Main() {}
            }
            method Main() {}
        """.trimIndent()
        assertEquals(listOf("Outer.Inner.App.Main", "Outer.Inner.Main", "Main"), mainMethods(code).map { it.name })
    }

    @Test fun alternativesIncludeNamedMethodsAndIgnoreAncestorTypeQualifiers() {
        val text = "module App { class Cli extends Lib.Base { static method Main() {} static method Tool() {} } }"
        assertEquals(listOf("App.Cli.Main", "App.Cli.Tool"), entryMethods(text).map { it.name })
    }

    @Test fun explicitTargetAndMainOverrideDefaultsAndArgumentsStaySeparate() {
        val root = temporary.root.toPath()
        val source = temporary.newFile("file name.dfy")
        val working = temporary.newFolder("work dir")
        val settings = DafnyRunOptions().apply {
            filePath = source.name
            mainMethod = "App.Main"
            target = "py"
            workingDirectory = working.name
            environment = mutableMapOf("COLOR" to "green")
            inheritEnvironment = false
            programArguments = "\"two words\" --option"
            dafnyArguments = "--verification-time-limit:5"
        }
        val sdk = DafnyOptions(dafnyRunArguments = "-t\ncs\n--main-method:Old.Main")
        val command = settings.commandLine(sdk, root)
        assertEquals(
            listOf("dafny", "run", "--no-verify", "--verification-time-limit:5", "--target:py",
                "--main-method:App.Main",
                source.path, "--", "two words", "--option"),
            command.getCommandLineList(null)
        )
        assertEquals(working.toPath(), command.workingDirectory)
        assertEquals("green", command.environment["COLOR"])
        assertEquals(GeneralCommandLine.ParentEnvironmentType.NONE, command.parentEnvironmentType)
    }

    @Test fun projectConfigAndDefaultBackendAreHonored() {
        val config = temporary.newFile("dfyconfig.toml")
        val source = temporary.newFile("Main.dfy")
        val options = DafnyRunOptions().apply { filePath = source.path }
        val command = options.commandLine(DafnyOptions(), temporary.root.toPath())
        assertEquals(listOf("dafny", "run", "--no-verify", config.path), command.getCommandLineList(null))
        options.workingDirectory = "missing"
        assertThrows(ExecutionException::class.java) { options.commandLine(DafnyOptions(), temporary.root.toPath()) }
    }

    @Test fun realRunUsesConfiguredEntryAndForwardsOptionLikeProgramArguments() {
        val cli = System.getenv("DAFNY_TEST_CLI")
        assumeTrue("Set DAFNY_TEST_CLI to run the real configuration test", !cli.isNullOrBlank())
        val root = temporary.root.toPath()
        val source = temporary.newFile("Main.dfy")
        source.writeText("""
            module Demo {
              method Main(args: seq<string>) {
                if |args| > 2 { print args[1], "|", args[2]; }
              }
            }
            method Main() { print "wrong entry"; }
        """.trimIndent())
        root.resolve("dfyconfig.toml").writeText(dafnyProjectConfig("py"))
        val options = DafnyRunOptions().apply {
            filePath = source.name
            mainMethod = "Demo.Main"
            programArguments = "\"left side\" --right"
        }
        val plan = options.commandLine(DafnyOptions(cliPath = cli), root)
        val output = root.resolve("output.log")
        val process = ProcessBuilder(plan.getCommandLineList(null)).directory(plan.workingDirectory?.toFile())
            .apply { environment()["PYTHONPYCACHEPREFIX"] = root.resolve("cache").toString() }
            .redirectErrorStream(true).redirectOutput(output.toFile()).start()
        try {
            assertTrue(process.waitFor(45, TimeUnit.SECONDS))
            val text = output.readText()
            assertEquals(text, 0, process.exitValue())
            assertTrue(text, text.contains("left side|--right"))
            assertFalse(text.contains("wrong entry"))
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }
}
