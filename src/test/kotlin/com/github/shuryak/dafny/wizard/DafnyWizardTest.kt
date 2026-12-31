package com.github.shuryak.dafny.wizard

import com.github.shuryak.dafny.DAFNY_CONFIG
import com.github.shuryak.dafny.DafnyBackend
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeUnit
import kotlin.io.path.readText
import kotlin.io.path.writeText

class DafnyWizardTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun starterUsesSelectedBackendAndCanOmitSample() {
        for (target in DafnyBackend.entries) {
            val configOnly = starterFiles(target, addSample = false)
            assertEquals(setOf(DAFNY_CONFIG), configOnly.keys)
            assertTrue(configOnly.getValue(DAFNY_CONFIG).contains("target = \"${target.id}\""))
            val sample = starterFiles(target, addSample = true)
            assertEquals(configOnly[DAFNY_CONFIG], sample[DAFNY_CONFIG])
            assertTrue(sample.getValue("Main.dfy").contains("method Main()"))
        }
    }

    @Test fun declarationsUseIdentifiersAsNames() {
        for (name in listOf("Account", "Account2.dfy", "Debit_Credit", "Balance'")) {
            assertTrue(name, DeclarationName.checkInput(name))
        }
        for (name in listOf("", ".dfy", "2Files", "a/b", "with spaces", "_private", "a.dfy.dfy", "class", "Счёт")) {
            assertFalse(name, DeclarationName.checkInput(name))
        }
    }

    @Test fun allTemplateKindsArePackaged() {
        assertTrue(template("File").isBlank())
        for (kind in listOf("Module", "Class", "Trait", "Lemma")) {
            assertTrue(template(kind).startsWith("${kind.lowercase()} Example$kind"))
        }
    }

    @Test fun verifyStarterAndResolveEachTemplate() {
        val cli = System.getenv("DAFNY_TEST_CLI")
        assumeTrue("Set DAFNY_TEST_CLI to test the starter project and templates", !cli.isNullOrBlank())
        val root = temporary.newFolder("Dafny starter").toPath()
        fun execute(command: String, name: String) {
            val log = root.resolve("output.log")
            val process = ProcessBuilder(cli, command, name).directory(root.toFile())
                .redirectErrorStream(true).redirectOutput(log.toFile()).start()
            try {
                assertTrue("Timed out running $command $name", process.waitFor(60, TimeUnit.SECONDS))
                assertEquals(log.readText(), 0, process.exitValue())
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
        }

        for ((name, text) in starterFiles(DafnyBackend.PYTHON, addSample = true)) root.resolve(name).writeText(text)
        execute("verify", DAFNY_CONFIG)
        for (kind in listOf("File", "Module", "Class", "Trait", "Lemma")) {
            val filename = "Example$kind.dfy"
            root.resolve(filename).writeText(template(kind))
            execute("resolve", filename)
        }
    }

    private fun template(kind: String): String {
        val path = "/fileTemplates/internal/Dafny $kind.dfy.ft"
        return requireNotNull(javaClass.getResource(path)) { "Missing $path" }.readText()
            .replace("\${NAME}", "Example$kind")
    }
}
