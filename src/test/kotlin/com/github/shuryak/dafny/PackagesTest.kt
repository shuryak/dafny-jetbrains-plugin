package com.github.shuryak.dafny

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.walk

class PackagesTest {
    // An IDE without the LSP module has no classes for the last package, so nothing else may use it.
    private val dependencies = mapOf(
        "dafny" to setOf(),
        "names" to setOf("dafny"),
        "sdk" to setOf("dafny"),
        "settings" to setOf("dafny", "sdk"),
        "editor" to setOf("dafny", "names"),
        "wizard" to setOf("dafny", "names", "sdk"),
        "execution" to setOf("dafny", "names", "sdk", "editor"),
        "lsp" to setOf("dafny", "names", "sdk", "editor"),
    )

    /** Compiled classes also show inferred types, which no import mentions. */
    @Test fun packagesDependOnlyOnThoseBelowThem() {
        val own = Regex("com/github/shuryak/(dafny)/(?:(\\w+)/)?[A-Z]")
        val lsp = Regex("org/eclipse/lsp4j/|com/intellij/platform/lsp/")
        val classes = Path.of("build/classes/kotlin/main/com/github/shuryak/dafny").walk().filter { it.extension == "class" }
        val extra = classes.mapNotNull { file ->
            val home = file.parent.name
            val text = file.readText(Charsets.ISO_8859_1)
            val used = own.findAll(text).map { it.groupValues[2].ifEmpty { it.groupValues[1] } }.toSet() +
                if (lsp in text) setOf("lsp") else emptySet()
            (used - home - dependencies.getValue(home)).takeIf { it.isNotEmpty() }?.let { "$home/${file.name} uses $it" }
        }.toList()
        assertEquals(emptyList<String>(), extra)
    }
}
