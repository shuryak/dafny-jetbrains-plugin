package com.github.shuryak.dafny.names

import com.github.shuryak.dafny.DAFNY_CONFIG
import com.github.shuryak.dafny.DafnyOptions
import com.github.shuryak.dafny.VerifyOn
import com.github.shuryak.dafny.lsp.CompilationStatus
import com.github.shuryak.dafny.lsp.asPath
import com.github.shuryak.dafny.lsp.open
import com.github.shuryak.dafny.lsp.withServer
import org.eclipse.lsp4j.DefinitionParams
import org.eclipse.lsp4j.Position
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.io.path.extension
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Dafny is the reference for our own search, which answers when Dafny cannot. */
class NamesAgainstDafnyTest {
    @get:Rule val temporary = TemporaryFolder()
    @get:Rule val deadline = Timeout.seconds(90)

    private class Sample(val path: Path) {
        val text = path.readText()
        val source = Source(path.toUri().toString(), text)

        fun position(offset: Int): Position {
            val before = text.substring(0, offset)
            return Position(before.count { it == '\n' }, offset - before.lastIndexOf('\n') - 1)
        }
    }

    private data class Target(val path: Path, val position: Position) {
        override fun toString() = "${path.fileName}:${position.line + 1}:${position.character + 1}"
    }

    @Test fun everyIdentifierLeadsWhereDafnySays() {
        val samples = copy(Path.of(System.getenv("NAMES_CORPUS") ?: "src/test/resources/names"))
        val names = Names(samples.map { it.source })
        val problems = mutableListOf<String>()
        withServer(samples.first().path, DafnyOptions(automaticVerification = VerifyOn.NEVER)) { _, server, probe ->
            val service = server.textDocumentService
            // Dafny resolves the project once and doesn't repeat the status for files opened later.
            val opened = samples.associateWith { service.open(it.path, 1) }
            probe.await<CompilationStatus>(opened.getValue(samples.first()), 1) { it.status == "ResolutionSucceeded" }
            for ((sample, id) in opened) {
                val source = sample.source
                for ((index, token) in source.tokens.withIndex()) {
                    if (!token.isName || source.text(index - 1) == "{:") continue
                    val place = Target(sample.path, sample.position(token.start))
                    val answer = service.definition(DefinitionParams(id, place.position)).get(10, SECONDS)
                    val expected = answer.left.orEmpty().map { Target(it.uri.asPath, it.range.start) }.toSet()
                    // Our search may know more than Dafny, but not less.
                    if (expected.isEmpty()) continue
                    val symbols = names.find(source, token.start)
                    val found = symbols.map { symbol ->
                        val target = samples.single { it.source === symbol.source }
                        Target(target.path, target.position(symbol.start))
                    }.toSet()
                    // Dafny opens the constructor from any part of `new Type.Constructor()`.
                    val agrees = found == expected || found.isNotEmpty() && source.text(index - 1) == "new" ||
                        symbols.singleOrNull()?.kind == SymbolKind.LOCAL &&
                        samples.any { it.isRefinedParameter(token.text, place, found.single(), expected) }
                    if (!agrees) problems += "$place $token leads to $found, Dafny: $expected"
                }
            }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    /** In a refining module Dafny jumps to the same parameter of the refined declaration. */
    private fun Sample.isRefinedParameter(name: String, place: Target, found: Target, expected: Set<Target>): Boolean {
        val (target, position) = expected.singleOrNull() ?: return false
        return target == path && text.lines()[position.line].startsWith(name, position.character) &&
            (target != place.path || position.line < found.position.line)
    }

    private fun copy(directory: Path): List<Sample> {
        val root = temporary.newFolder("names").toPath().toRealPath()
        root.resolve(DAFNY_CONFIG).writeText("includes = [\"**/*.dfy\"]\n")
        return Files.walk(directory).use { paths -> paths.filter { it.extension == "dfy" }.toList() }.map {
            val copy = root.resolve(directory.relativize(it).toString())
            Files.createDirectories(copy.parent)
            Sample(Files.copy(it, copy))
        }
    }
}
