package com.github.shuryak.dafny

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.openapi.util.SystemInfoRt

internal enum class VerifyOn(val argument: String, private val label: String) {
    CHANGE("Change", "On change"), SAVE("Save", "On save"), NEVER("Never", "Never");

    override fun toString() = label
}

internal enum class Caching(val level: Int, private val label: String) {
    NONE(0, "No caching"), BASIC(1, "Basic caching"), ADVANCED(3, "Advanced caching");

    override fun toString() = label
}

/** The part of [DafnyOptions] that means the same on every computer. */
internal data class TeamOptions(
    var verificationTimeLimit: Int = 20,
    var dafnyServerArguments: String = "",
    var compilerOutputDir: String = "bin",
    var dafnyRunArguments: String = "",
)

/** Nothing changes a published value: the IDE needs `var` to save and load it. */
internal data class DafnyOptions(
    var cliPath: String = "",
    var dotnetExecutablePath: String = "",
    var automaticVerification: VerifyOn = VerifyOn.CHANGE,
    var verificationTimeLimit: Int = 20,
    var verificationVirtualCores: Int = 0,
    var verificationCachingPolicy: Caching = Caching.NONE,
    var markGhostStatements: Boolean = true,
    var displayGutterStatus: Boolean = true,
    var displayVerificationStripe: Boolean = true,
    var dafnyServerArguments: String = "",
    var compilerOutputDir: String = "bin",
    var dafnyRunArguments: String = "",
) {
    val team get() = TeamOptions(verificationTimeLimit, dafnyServerArguments, compilerOutputDir, dafnyRunArguments)

    fun with(team: TeamOptions) = copy(
        verificationTimeLimit = team.verificationTimeLimit, dafnyServerArguments = team.dafnyServerArguments,
        compilerOutputDir = team.compilerOutputDir, dafnyRunArguments = team.dafnyRunArguments,
    )

    fun executable(): List<String> {
        val cli = cliPath.trim().ifEmpty { "dafny" }
        return if (cli.endsWith(".dll", ignoreCase = true)) {
            listOf(dotnetExecutablePath.trim().ifEmpty { "dotnet" }, cli)
        } else {
            listOf(cli)
        }
    }

    fun serverCommand(processors: Int = Runtime.getRuntime().availableProcessors()): List<String> {
        val cores = if (verificationVirtualCores == 0) processors / 2 + 1 else verificationVirtualCores
        return executable() + listOf(
            "server",
            "--verify-on:${automaticVerification.argument}",
            "--verification-time-limit:$verificationTimeLimit",
            "--cache-verification=${verificationCachingPolicy.level}",
            "--cores:$cores",
            "--notify-ghostness:$markGhostStatements",
            "--notify-line-verification-status:$displayVerificationStripe",
        ) + argumentLines(dafnyServerArguments)
    }
}

/** Settings and dialogs take one argument per line. */
internal fun argumentLines(text: String) = text.lines().filter(String::isNotBlank)

internal enum class DafnyCommand(val verb: String, val label: String = verb) {
    VERIFY("verify"), ANALYZE("verify", "proof analysis"), MEASURE("measure-complexity"),
    ISOLATE("verify", "assertions"), AUDIT("audit"),
    PROOF_COVERAGE("verify", "proof coverage"), TEST_COVERAGE("test", "test coverage"),
    BUILD("build"), RUN("run"), TEST("test");

    val isTest get() = this == TEST || this == TEST_COVERAGE
    val reportsCoverage get() = this == PROOF_COVERAGE || this == TEST_COVERAGE
}

// `--analyze-proofs` also suggests hiding functions, which crashes Dafny 4.11 on lemmas without a body.
// The findings are advice and must not fail a verified program.
private val ANALYSIS_FLAGS =
    listOf("--warn-contradictory-assumptions", "--warn-redundant-assumptions", "--allow-warnings")

internal fun DafnyOptions.command(
    command: DafnyCommand, file: String, arguments: List<String> = argumentLines(dafnyRunArguments),
): List<String> {
    val flags = when (command) {
        DafnyCommand.VERIFY, DafnyCommand.AUDIT, DafnyCommand.MEASURE, DafnyCommand.PROOF_COVERAGE -> emptyList()
        DafnyCommand.ANALYZE -> ANALYSIS_FLAGS
        DafnyCommand.ISOLATE -> listOf("--isolate-assertions", "--log-format:text")
        DafnyCommand.BUILD, DafnyCommand.RUN, DafnyCommand.TEST, DafnyCommand.TEST_COVERAGE -> arguments
    }
    return buildList {
        addAll(executable())
        add(command.verb)
        // Like ide-vscode, running the program or its tests doesn't wait for proof checking.
        val keys = flags.map { it.substringBefore(':').substringBefore('=') }
        if ((command == DafnyCommand.RUN || command.isTest) && "--no-verify" !in keys) {
            add("--no-verify")
        }
        if (command == DafnyCommand.BUILD && "--output" !in keys && "-o" !in keys) {
            val path = file.replace('\\', '/')
            val name = if (path.endsWith("/$DAFNY_CONFIG")) {
                path.substringBeforeLast('/').substringAfterLast('/').ifBlank { "dafny" }
            } else path.substringAfterLast('/').substringBeforeLast('.')
            val directory = compilerOutputDir.trim().ifEmpty { "bin" }.trimEnd('/', '\\')
            add("--output:$directory/$name")
        }
        addAll(flags)
        add(file)
    }
}

// Dafny 4.11 can fail to parse Z3 decimal literals on macOS with a comma decimal
// separator. Keep this workaround scoped to tooling, never the user's program.
internal fun GeneralCommandLine.useVerifierLocale(): GeneralCommandLine =
    if (SystemInfoRt.isMac) withEnvironment("LC_ALL", "en_US.UTF-8") else this
