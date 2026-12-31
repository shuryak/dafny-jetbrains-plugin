package com.github.shuryak.dafny.editor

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

class ProjectOptionsTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun place(text: String): Pair<String, ConfigPlace?> {
        val offset = text.indexOf('|')
        val source = text.removeRange(offset, offset + 1)
        return source to configPlace(source, offset)
    }
    private fun offered(text: String): List<String> {
        val (source, place) = place(text)
        return projectOptions(source, place ?: return emptyList()).flatMap { option ->
            if (place is ConfigPlace.Value) option.values else listOf(option.name)
        }
    }

    @Test fun sectionsLimitTheKeysAndUsedOnesDisappear() {
        assertEquals(listOf("includes", "excludes", "base"), offered("|"))
        assertEquals(listOf("excludes", "base"), offered("includes = [\"a\"]\n|"))
        val options = offered("includes = []\n[options]\ntarget = \"py\"\n  ver|\ncores = 2\n")
        assertTrue("verification-time-limit" in options)
        assertFalse("target" in options || "cores" in options || "includes" in options)
        assertTrue("target" in offered("[options]\ntarg|et = \"py\"\n"))
        assertEquals(emptyList<String>(), offered("[other]\n|"))
    }

    @Test fun valuesFollowTheKey() {
        assertEquals(listOf("true", "false"), offered("[options]\nno-verify = |"))
        assertEquals(DafnyBackend.entries.map { it.id }, offered("[options]\ntarget = \"|\""))
        assertEquals(emptyList<String>(), offered("[options]\ncores = |"))
        val quoted = place("[options]\ntarget = \"p|\"").second as ConfigPlace.Value
        assertTrue(quoted.quoted)
        assertEquals("[options]\ntarget = \"".length, quoted.start)
    }

    @Test fun staysQuietElsewhere() {
        for (text in listOf("# tar|", "includes = [\n  |\n]", "includes = [\"a|\"]\n", "[options] |",
            "[options]\ntarget = \"py\" |", "[options]\ntarget = \"py\" # |", "a b|")) {
            assertEquals(text, emptyList<String>(), offered(text))
        }
        // A bracket or a hash inside a string is only text.
        assertTrue(offered("includes = [\"[a#\"]\n|").isNotEmpty())
    }

    @Test fun realDafnyKnowsEveryKeyAndValue() {
        val cli = System.getenv("DAFNY_TEST_CLI")
        assumeTrue("Set DAFNY_TEST_CLI to check project options", !cli.isNullOrBlank())
        val root = temporary.root.toPath()
        root.resolve("a.dfy").writeText("lemma Fine() { assert 1 + 1 == 2; }\n")
        root.resolve("base.toml").writeText("includes = [\"a.dfy\"]\n")
        fun dafny(verb: String, options: List<Pair<ProjectOption, String>>): Pair<Int, String> {
            val project = root.resolve(DAFNY_CONFIG)
            project.writeText("base = \"base.toml\"\nincludes = [\"a.dfy\"]\nexcludes = [\"b.dfy\"]\n\n[options]\n" +
                options.joinToString("") { (option, value) ->
                    val text = if (option.kind == ProjectOption.Kind.CHOICE || option.kind == ProjectOption.Kind.TEXT) "\"$value\"" else value
                    "${option.name} = $text\n"
                })
            val output = root.resolve("output.log")
            val process = ProcessBuilder(cli, verb, project.toString())
                .redirectErrorStream(true).redirectOutput(output.toFile()).start()
            try {
                assertTrue(process.waitFor(60, TimeUnit.SECONDS))
                return process.exitValue() to output.readText()
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
        }
        val (_, names) = dafny("resolve", PROJECT_OPTIONS.map { it to if (it.kind == ProjectOption.Kind.LIST) "[]" else it.values.firstOrNull() ?: "1" })
        assertFalse(names, "not a valid Dafny option" in names || "do not have the property" in names)
        // Paths and lists have no fixed values. Every other option must also work.
        val fixed = PROJECT_OPTIONS.filter { it.values.isNotEmpty() || it.kind == ProjectOption.Kind.NUMBER }
        for (round in 0 until fixed.maxOf { it.values.size }) {
            val (code, output) = dafny("verify", fixed.map { it to (it.values.getOrNull(round) ?: it.values.lastOrNull() ?: "1000000") })
            assertEquals(output, 0, code)
        }
    }
}
