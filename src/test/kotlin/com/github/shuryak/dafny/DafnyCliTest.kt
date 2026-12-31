package com.github.shuryak.dafny

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Path
import kotlin.io.path.copyTo
import kotlin.io.path.isRegularFile

class DafnyCliTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun buildKeepsPathsAndArgumentsIntact() {
        val options = DafnyOptions(
            cliPath = "/Program Files/Dafny.dll", dotnetExecutablePath = "/opt/dotnet",
            compilerOutputDir = "my build/", dafnyRunArguments = "--target:py\n\n--input:lib file.dfy"
        )
        val input = "/src/one.two three.dfy"
        assertEquals(
            listOf("/opt/dotnet", "/Program Files/Dafny.dll", "build", "--output:my build/one.two three",
                "--target:py", "--input:lib file.dfy", input),
            options.command(DafnyCommand.BUILD, input)
        )
    }

    @Test fun windowsPathsAndExplicitVerification() {
        val file = """C:\Dafny Programs\demo.dfy"""
        val options = DafnyOptions(compilerOutputDir = """C:\outputs""", dafnyRunArguments = "--no-verify:false")
        assertTrue("""--output:C:\outputs/demo""" in options.command(DafnyCommand.BUILD, file))
        assertEquals(listOf("dafny", "run", "--no-verify:false", file), options.command(DafnyCommand.RUN, file))
    }

    @Test fun explicitBuildOutputWins() {
        for (override in listOf("-o\nout", "--output\nout", "--output:out", "--output=out", "-o:out")) {
            val args = DafnyOptions(dafnyRunArguments = override).command(DafnyCommand.BUILD, "/src/Hello.dfy")
            assertEquals(listOf("dafny", "build") + override.lines() + "/src/Hello.dfy", args)
        }
    }

    @Test fun verifyDoesNotInheritRunOrServerArguments() {
        val options = DafnyOptions(dafnyRunArguments = "--target:py", dafnyServerArguments = "--warn-shadowing")
        assertEquals(listOf("dafny", "verify", "a.dfy"), options.command(DafnyCommand.VERIFY, "a.dfy"))
        assertEquals(listOf("dafny", "audit", "a.dfy"), options.command(DafnyCommand.AUDIT, "a.dfy"))
        assertEquals(listOf("dafny", "measure-complexity", "a.dfy"), options.command(DafnyCommand.MEASURE, "a.dfy"))
        for (command in listOf(DafnyCommand.RUN, DafnyCommand.TEST)) {
            assertEquals(listOf("dafny", command.verb, "--no-verify", "--target:py", "a.dfy"),
                options.command(command, "a.dfy"))
        }
    }

    @Test fun executeAllCommandsWithPythonBackend() {
        val options = DafnyOptions(cliPath = realDafny(), dafnyRunArguments = "--target:py")
        val project = temporary.root.toPath()
        val input = Path.of("examples/Hello.dfy").copyTo(project.resolve("Hello.dfy"))
        fun execute(command: DafnyCommand) =
            ProcessBuilder(options.command(command, input.toString())).directory(project.toFile()).output().success()
        execute(DafnyCommand.VERIFY)
        execute(DafnyCommand.BUILD)
        assertTrue(project.resolve("bin/Hello-py/__main__.py").isRegularFile())
        assertTrue(execute(DafnyCommand.RUN).contains("Hello, Dafny!"))
        assertTrue(execute(DafnyCommand.TEST).contains("CheckAnswer: PASSED"))
    }
}
