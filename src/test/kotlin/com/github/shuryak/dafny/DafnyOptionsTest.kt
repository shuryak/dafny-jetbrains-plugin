package com.github.shuryak.dafny

import com.intellij.util.xmlb.XmlSerializer
import org.junit.Assert.*
import org.junit.Test

class DafnyOptionsTest {
    @Test fun fileSelection() {
        listOf("a.dfy", "a.dfyi", "dfyconfig.toml").forEach { assertTrue(isDafnyFile(it)) }
        listOf("a.dfy.bak", "mydfyconfig.toml", "build.toml").forEach { assertFalse(isDafnyFile(it)) }
    }

    @Test fun defaultsFollowVsCode() {
        assertEquals(
            listOf("dafny", "server", "--verify-on:Change", "--verification-time-limit:20",
                "--cache-verification=0", "--cores:5", "--notify-ghostness:true",
                "--notify-line-verification-status:true"),
            DafnyOptions().serverCommand(8)
        )
        assertTrue("--cores:1" in DafnyOptions().serverCommand(1))
    }

    @Test fun dllAndServerArgumentsStaySeparate() {
        val options = DafnyOptions(
            cliPath = "/Dafny 4/Dafny.dll", dotnetExecutablePath = "/dot net/dotnet",
            automaticVerification = VerifyOn.SAVE, verificationTimeLimit = 0, verificationVirtualCores = 2,
            verificationCachingPolicy = Caching.ADVANCED, markGhostStatements = false,
            displayVerificationStripe = false,
            dafnyServerArguments = "--plugin:/path with spaces/a.dll\n\n--warn-shadowing",
        )
        assertEquals(
            listOf("/dot net/dotnet", "/Dafny 4/Dafny.dll", "server", "--verify-on:Save",
                "--verification-time-limit:0", "--cache-verification=3", "--cores:2",
                "--notify-ghostness:false", "--notify-line-verification-status:false",
                "--plugin:/path with spaces/a.dll", "--warn-shadowing"),
            options.serverCommand()
        )
    }

    @Test fun onlyPersonalSettingsStayLocal() {
        val options = DafnyOptions(
            cliPath = "/a/dafny", dotnetExecutablePath = "/a/dotnet", automaticVerification = VerifyOn.NEVER,
            verificationTimeLimit = 0, verificationVirtualCores = 2, verificationCachingPolicy = Caching.BASIC,
            markGhostStatements = false, displayGutterStatus = false, displayVerificationStripe = false,
            dafnyServerArguments = "--warn-shadowing", compilerOutputDir = "build here",
            dafnyRunArguments = "--target:py",
        )
        assertEquals(TeamOptions(0, "--warn-shadowing", "build here", "--target:py"), options.team)
        assertEquals(options, options.with(TeamOptions()).with(options.team))
        assertEquals(options.copy(verificationTimeLimit = 20, dafnyServerArguments = "", compilerOutputDir = "bin",
            dafnyRunArguments = ""), options.with(TeamOptions()))
        assertEquals(TeamOptions(), DafnyOptions().team)
    }

    @Test fun everyOptionIsSaved() {
        val options = DafnyOptions("/a/dafny", "/a/dotnet", VerifyOn.NEVER, 0, 2, Caching.BASIC, false, false, false,
            "--warn-shadowing", "build here", "--target:py\n--no-verify")
        val saved = XmlSerializer.serialize(options)
        assertEquals(options.javaClass.declaredFields.size, saved.getChildren("option").size)
        assertEquals(options, XmlSerializer.deserialize(saved, DafnyOptions::class.java))
    }

    @Test fun independentEditorAndBuildOptionsDoNotLeakIntoServerFlags() {
        val defaults = DafnyOptions()
        for (mode in VerifyOn.entries) for (cache in Caching.entries) {
            val options = defaults.copy(automaticVerification = mode, verificationCachingPolicy = cache)
            val command = options.serverCommand(4)
            assertEquals("--verify-on:${mode.argument}", command.single { it.startsWith("--verify-on:") })
            assertEquals("--cache-verification=${cache.level}",
                command.single { it.startsWith("--cache-verification=") })
            assertEquals(command, options.copy(displayGutterStatus = false, compilerOutputDir = "tmp",
                dafnyRunArguments = "--target:py").serverCommand(4))
            assertEquals(defaults.command(DafnyCommand.RUN, "Demo.dfy"), options.command(DafnyCommand.RUN, "Demo.dfy"))
        }
    }
}
