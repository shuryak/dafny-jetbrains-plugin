package com.github.shuryak.dafny

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.io.path.readText

/** The Dafny to test with. Without one, the tests that run it are skipped. */
internal fun realDafny(): String {
    val cli = System.getenv("DAFNY_TEST_CLI")
    assumeTrue("Set DAFNY_TEST_CLI to test with a real Dafny", !cli.isNullOrBlank())
    return cli
}

internal data class Output(val code: Int, val text: String) {
    fun success(): String {
        assertEquals(text, 0, code)
        return text
    }
}

/** Runs a command to its end and gives it a minute. */
internal fun ProcessBuilder.output(): Output {
    val directory = Files.createTempDirectory("dafny")
    val log = directory.resolve("output.log")
    // Apple's Python keeps the compiled programs in the home directory unless told otherwise.
    environment()["PYTHONPYCACHEPREFIX"] = directory.toString()
    val process = redirectErrorStream(true).redirectOutput(log.toFile()).start()
    try {
        assertTrue("Timed out: ${command()}", process.waitFor(60, TimeUnit.SECONDS))
        return Output(process.exitValue(), log.readText())
    } finally {
        process.destroyForcibly()
        directory.toFile().deleteRecursively()
    }
}
