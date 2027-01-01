package com.github.shuryak.dafny.execution

import com.github.shuryak.dafny.DafnyOptions
import com.intellij.execution.ExecutionException
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Path

class PathsTest {
    private val root = Path.of("work").toAbsolutePath()

    @Test fun pathsCanBeRelativeAbsoluteOrInvalid() {
        assertEquals(root.resolve("Main.dfy"), pathIn(root, "src/../Main.dfy"))
        assertEquals(root.resolveSibling("Other.dfy"), pathIn(root, "${root.resolveSibling("Other.dfy")}"))
        assertEquals(Path.of("Main.dfy"), pathIn(null, "./Main.dfy"))
        assertNull(pathIn(root, "Main\u0000.dfy"))
    }

    @Test fun aRunWithoutAUsablePathExplainsTheProblem() {
        for (path in listOf("Main.dfy", "Main\u0000.dfy")) {
            val options = DafnyRunOptions().apply { filePath = path }
            val error = assertThrows(ExecutionException::class.java) { options.commandLine(DafnyOptions(), null) }
            assertEquals("Specify an absolute path for $path", error.message)
        }
    }
}
