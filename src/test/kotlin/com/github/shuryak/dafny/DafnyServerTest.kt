package com.github.shuryak.dafny

import com.github.shuryak.dafny.names.Names
import com.github.shuryak.dafny.names.Source
import com.github.shuryak.dafny.names.SymbolKind
import com.intellij.execution.configurations.GeneralCommandLine
import org.eclipse.lsp4j.*
import org.eclipse.lsp4j.jsonrpc.Launcher
import org.eclipse.lsp4j.services.LanguageClient
import org.eclipse.lsp4j.services.TextDocumentService
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.io.path.extension
import kotlin.io.path.readText
import kotlin.io.path.writeText

class DafnyServerTest {
    @get:Rule val temporary = TemporaryFolder()
    @get:Rule val deadline = Timeout.seconds(90)

    private val failing = "method Check() {\n  assert false;\n}\n"
    private val passing = failing.replace("false", "true")

    private fun fixture(text: String = failing): Path =
        temporary.newFolder("Dafny project").toPath().toRealPath().resolve("Check.dfy").also { it.writeText(text) }

    @Test fun verifyOnSaveWaitsForSaveAndClearsThePreviousError() {
        val file = fixture()
        withServer(file, DafnyOptions(automaticVerification = VerifyOn.SAVE)) { _, server, probe ->
            val service = server.textDocumentService
            val id = service.open(file, 1)
            probe.awaitSymbol(id, 1, 0, Verification.STALE)
            service.didSave(DidSaveTextDocumentParams(id, failing))
            probe.awaitSymbol(id, 1, 0, Verification.FAILED)
            probe.await<PublishDiagnosticsParams>(id, 1) { it.hasErrors() }

            val replacement = TextDocumentContentChangeEvent(Range(Position(1, 9), Position(1, 14)), "true")
            service.didChange(
                DidChangeTextDocumentParams(VersionedTextDocumentIdentifier(id.uri, 2), listOf(replacement))
            )
            probe.awaitSymbol(id, 2, 0, Verification.STALE)
            file.writeText(passing)
            service.didSave(DidSaveTextDocumentParams(id, passing))
            probe.await<PublishDiagnosticsParams>(id, 2) { it.diagnostics.isEmpty() }
            probe.awaitSymbol(id, 2, 0, Verification.VERIFIED)
            probe.await<LineVerificationStatus>(id, 2) { it.perLineStatus.getOrNull(1) == 200 }
            service.didClose(DidCloseTextDocumentParams(id))
        }
    }

    @Test fun unresolvedNameInvalidatesProofsAndRepairRestoresGhostRanges() {
        val source = "method Valid(x: int) {\n  assert x == x;\n}\n"
        withServer(fixture(source), DafnyOptions()) { file, server, probe ->
            val service = server.textDocumentService
            val id = service.open(file, 1)
            probe.awaitSymbol(id, 1, 0, Verification.VERIFIED)
            fun replace(version: Int, text: String) = service.didChange(DidChangeTextDocumentParams(
                VersionedTextDocumentIdentifier(id.uri, version), listOf(TextDocumentContentChangeEvent(text))
            ))
            replace(2, source.replace("== x", "== missing"))
            probe.await<CompilationStatus>(id, 2) { it.status == "ResolutionFailed" }
            probe.await<PublishDiagnosticsParams>(id, 2) {
                it.diagnostics.any { d -> d.severity == DiagnosticSeverity.Error && d.range.start == Position(1, 14) }
            }
            val invalid = probe.await<LineVerificationStatus>(id, 2) { it.perLineStatus.getOrNull(1) == 500 }
            assertTrue(invalid.stripes().none { it.stripe == VerificationStripe.VERIFIED })
            replace(3, "// restored\n$source")
            probe.awaitSymbol(id, 3, 1, Verification.VERIFIED)
            probe.await<GhostDiagnostics>(id, 3) { it.diagnostics.any { d -> d.range.start == Position(2, 2) } }
            probe.await<PublishDiagnosticsParams>(id, 3) { !it.hasErrors() }
            service.didClose(DidCloseTextDocumentParams(id))
        }
    }

    // IntelliJ numbers documents from zero. Dafny's ghost counter starts at one, so matching
    // its raw number against the document silently dropped every ghost highlight in the IDE.
    @Test fun ghostRangesFollowTheDocumentVersionInsteadOfTheServerCounter() {
        val source = "method Valid(x: int) {\n  assert x == x;\n}\n"
        withServer(fixture(source), DafnyOptions()) { file, server, probe ->
            val service = server.textDocumentService
            val id = service.open(file, 0)
            probe.await<GhostDiagnostics>(id, 0) { it.diagnostics.single().range.start == Position(1, 2) }
            service.didChange(DidChangeTextDocumentParams(
                VersionedTextDocumentIdentifier(id.uri, 9),
                listOf(TextDocumentContentChangeEvent("// Shifted\n$source"))
            ))
            probe.await<GhostDiagnostics>(id, 9) { it.diagnostics.single().range.start == Position(2, 2) }
            service.didClose(DidCloseTextDocumentParams(id))
        }
    }

    @Test fun counterexamplesCoverEveryFailingBranchAndLoopButNotVerifiedCode() {
        val source = """
            method Branches(x: int, y: int) {
              if x > y { assert x > 10; } else { assert y > 10; }
            }
            method Loop(n: int) requires n > 2 {
              var i := 0;
              while i < 3 { i := i + 1; }
              assert i == 4;
            }
            method Fine() { assert true; }
        """.trimIndent()
        withServer(fixture(source), DafnyOptions()) { file, server, probe ->
            val service = server.textDocumentService
            val id = service.open(file, 0)
            probe.awaitSymbol(id, 0, 0, Verification.FAILED)
            val states = server.counterexample(CounterexampleParams(id)).get(30, SECONDS)
            val branches = states.filter { it.position.line == 0 }.mapNotNull { it.label }
            assertEquals("One state per failing branch: $states", 2, branches.distinct().size)
            assertTrue(branches.all { "x == " in it && "y == " in it })
            assertTrue(states.any { it.position.line == 5 && "i == 3" in it.label.orEmpty() })
            assertTrue(states.none { it.position.line == 8 })
            assertTrue(states.mapNotNull { it.statement }.all { it.startsWith("assume ") && "LoopGuard" !in it })

            service.didChange(DidChangeTextDocumentParams(
                VersionedTextDocumentIdentifier(id.uri, 1), listOf(TextDocumentContentChangeEvent(passing))
            ))
            probe.awaitSymbol(id, 1, 0, Verification.VERIFIED)
            assertTrue(server.counterexample(CounterexampleParams(id)).get(30, SECONDS).isEmpty())
            service.didClose(DidCloseTextDocumentParams(id))
        }
    }

    @Test fun rapidIncrementalEditsResolveOnlyTheLatestText() {
        withServer(fixture(), DafnyOptions()) { file, server, probe ->
            val service = server.textDocumentService
            val id = service.open(file, 1)
            probe.awaitSymbol(id, 1, 0, Verification.FAILED)
            // A typing burst can skip intermediate notifications. The last edit shifts both the
            // method and the assertion, so stale positions from an older version cannot pass.
            fun change(version: Int, vararg edits: TextDocumentContentChangeEvent) {
                service.didChange(
                    DidChangeTextDocumentParams(VersionedTextDocumentIdentifier(id.uri, version), edits.toList())
                )
            }
            val start = Position(1, 9)
            for (version in 2..17) {
                val delete = version % 2 == 0
                val end = if (delete) Position(1, 14) else start
                change(version, TextDocumentContentChangeEvent(Range(start, end), if (delete) "" else "false"))
            }
            change(18,
                TextDocumentContentChangeEvent(Range(start, Position(1, 14)), "true"),
                TextDocumentContentChangeEvent(Range(Position(0, 7), Position(0, 12)), "Latest"),
                TextDocumentContentChangeEvent(Range(Position(0, 0), Position(0, 0)), "// Shifted\n")
            )
            val status = probe.awaitSymbol(id, 18, 1, Verification.VERIFIED)
            assertEquals(Range(Position(1, 7), Position(1, 13)), status.namedVerifiables.single().nameRange)
            probe.await<LineVerificationStatus>(id, 18) { it.perLineStatus.getOrNull(2) == 200 }
            val hover = service.hover(HoverParams(id, Position(1, 9))).get(10, SECONDS)
            assertTrue(hover.contents.toString().contains("Latest"))
            service.didClose(DidCloseTextDocumentParams(id))
        }
    }

    // The server is usually silent about unchanged line statuses, so PublishedUpdates keeps the last ones.
    // On a slow computer it reports the progress again and then has to finish with the same result.
    @Test fun reopeningAnUnchangedFileRepeatsProofs() {
        withServer(fixture(passing), DafnyOptions()) { file, server, probe ->
            val service = server.textDocumentService
            val id = service.open(file, 1)
            probe.awaitSymbol(id, 1, 0, Verification.VERIFIED)
            probe.await<LineVerificationStatus>(id, 1) { it.perLineStatus.getOrNull(1) == 200 }
            service.didClose(DidCloseTextDocumentParams(id))
            service.open(file, 2)
            probe.awaitSymbol(id, 2, 0, Verification.VERIFIED)
            probe.await<CompilationStatus>(id, 2) { it.status == "ResolutionSucceeded" }
            // A round trip after the final status flushes anything still queued for this version.
            service.hover(HoverParams(id, Position(0, 8))).get(10, SECONDS)
            if (probe.hasLineStatus(id, 2)) {
                probe.await<LineVerificationStatus>(id, 2) { it.perLineStatus.getOrNull(1) == 200 }
            }
            service.didClose(DidCloseTextDocumentParams(id))
        }
    }

    @Test fun stalledFileVerifiesAgainUnderTheSameVersion() {
        val file = fixture(passing)
        // An open neighbour keeps the project alive, so opening the file alone would start nothing.
        file.resolveSibling(DAFNY_CONFIG).writeText("includes = [\"*.dfy\"]\n")
        val neighbour = file.resolveSibling("Other.dfy").also { it.writeText("method Other() {}\n") }
        for (mode in listOf(VerifyOn.CHANGE, VerifyOn.NEVER)) {
            val requested = if (mode == VerifyOn.NEVER) listOf(Position(0, 7)) else emptyList()
            withServer(file, DafnyOptions(automaticVerification = mode)) { _, server, probe ->
                val service = server.textDocumentService
                probe.await<CompilationStatus>(service.open(neighbour, 1), 1) { it.resolved }
                val id = service.open(file, 5)
                // Another text shows which answers belong to the new compilation.
                server.reopen(id, 5, failing, requested)
                probe.awaitSymbol(id, 5, 0, Verification.FAILED)
                val fix = TextDocumentContentChangeEvent(Range(Position(1, 9), Position(1, 14)), "true")
                service.didChange(DidChangeTextDocumentParams(VersionedTextDocumentIdentifier(id.uri, 6), listOf(fix)))
                probe.await<CompilationStatus>(id, 6) { it.resolved }
            }
        }
    }

    @Test fun reopenSameUriCanRestartVersionNumbersAndDiscardUnsavedErrors() {
        withServer(fixture(passing), DafnyOptions()) { file, server, probe ->
            val service = server.textDocumentService
            val id = service.open(file, 7, failing)
            probe.awaitSymbol(id, 7, 0, Verification.FAILED)
            probe.await<PublishDiagnosticsParams>(id, 7) { it.diagnostics.isNotEmpty() }
            service.didClose(DidCloseTextDocumentParams(id))
            probe.await<PublishDiagnosticsParams>(id, null) { it.diagnostics.isEmpty() }

            service.open(file, 1)
            probe.awaitSymbol(id, 1, 0, Verification.VERIFIED)
            probe.await<LineVerificationStatus>(id, 1) { it.perLineStatus.getOrNull(1) == 200 }
            service.didClose(DidCloseTextDocumentParams(id))
        }
    }

    @Test fun projectResolvesDefinitionsAndReferencesAcrossOpenAndUnopenedFiles() {
        val caller = fixture("method Check() {\n  assert Inc(1) == 2;\n}\n")
        val root = caller.parent
        root.resolve(DAFNY_CONFIG).writeText(dafnyProjectConfig("py"))
        val library = root.resolve("Math library.dfy")
        library.writeText("function Inc(x: int): int { x + 1 }\n")
        val other = root.resolve("Other.dfy")
        other.writeText("function Twice(): int { Inc(Inc(1)) }\n")
        Files.createDirectory(root.resolve("bin")).resolve("Ignored.dfy").writeText("this is not valid Dafny")
        withServer(caller, DafnyOptions()) { _, server, probe ->
            val service = server.textDocumentService
            val id = service.open(caller, 1)
            probe.awaitSymbol(id, 1, 0, Verification.VERIFIED)
            val call = Position(1, 9)
            val declaration = Position(0, 9)
            val result = service.definition(DefinitionParams(id, call)).get(10, SECONDS)
            assertEquals(DefinitionKind.REFERENCE, definitionKind(result, id.uri, call))
            val location = result.left.single()
            assertEquals(library.toUri().toString(), location.uri)
            assertEquals(declaration, location.range.start)

            val source = service.open(library, 7)
            val definition = service.definition(DefinitionParams(source, declaration)).get(10, SECONDS)
            assertEquals(DefinitionKind.DECLARATION, definitionKind(definition, source.uri, declaration))
            val request = ReferenceParams(source, declaration, ReferenceContext(false))
            val usages = service.references(request).get(10, SECONDS)
            assertEquals(3, usages.size)
            assertEquals(
                setOf(id.uri to call, other.toUri().toString() to Position(0, 24),
                    other.toUri().toString() to Position(0, 28)),
                usages.map { it.uri to it.range.start }.toSet()
            )
            service.didClose(DidCloseTextDocumentParams(source))
            service.didClose(DidCloseTextDocumentParams(id))
        }
    }

    @Test fun manualCancellationAllowsNextVerificationWithOptionalNotificationsDisabled() {
        val options = DafnyOptions(
            automaticVerification = VerifyOn.NEVER, displayVerificationStripe = false, markGhostStatements = false
        )
        val probe = withServer(fixture(), options) { file, server, events ->
            val service = server.textDocumentService
            val id = service.open(file, 1)
            val symbol = TextDocumentPositionParams(id, Position(0, 7))
            events.awaitSymbol(id, 1, 0, Verification.STALE)
            assertTrue(server.verifySymbol(symbol).get(10, SECONDS))
            // A small proof may finish before the cancellation reaches Dafny.
            // Check the acknowledgement and the ability to verify the next version.
            assertTrue(server.cancelVerifySymbol(symbol).get(10, SECONDS))
            service.didChange(DidChangeTextDocumentParams(
                VersionedTextDocumentIdentifier(id.uri, 2), listOf(TextDocumentContentChangeEvent(passing))
            ))
            events.await<CompilationStatus>(id, 2) { it.status == "ResolutionSucceeded" }
            assertTrue(server.verifySymbol(symbol).get(10, SECONDS))
            events.awaitSymbol(id, 2, 0, Verification.VERIFIED)
            service.didClose(DidCloseTextDocumentParams(id))
        }
        // The server has exited and the LSP reader has drained all notifications.
        assertFalse(probe.hasDecorationNotifications())
    }

    private fun PublishDiagnosticsParams.hasErrors() = diagnostics.any { it.severity == DiagnosticSeverity.Error }

    private fun TextDocumentService.open(
        file: Path,
        version: Int,
        content: String = file.readText(),
    ): TextDocumentIdentifier {
        val id = TextDocumentIdentifier(file.toUri().toString())
        didOpen(DidOpenTextDocumentParams(TextDocumentItem(id.uri, "dafny", version, content)))
        return id
    }

    @Test fun verificationRoundTrip() = roundTrip(VerifyOn.CHANGE)
    @Test fun manualVerification() = roundTrip(VerifyOn.NEVER)

    @Test fun declarationUsagesAndDemoColors() = withServer("Usages.dfy", VerifyOn.CHANGE) { file, server, probe ->
        val service = server.textDocumentService
        val text = file.readText()
        val uri = file.toUri().toString()
        val id = TextDocumentIdentifier(uri)
        service.didOpen(DidOpenTextDocumentParams(TextDocumentItem(uri, "dafny", 1, text)))
        val diagnostics = probe.await<PublishDiagnosticsParams>(id, 1) { event ->
            event.diagnostics.any { it.severity == DiagnosticSeverity.Warning } &&
                event.diagnostics.any { it.severity == DiagnosticSeverity.Error }
        }.diagnostics
        assertTrue(diagnostics.any { it.severity == DiagnosticSeverity.Warning && it.range.start.line == 22 })
        assertTrue(diagnostics.any { it.severity == DiagnosticSeverity.Error && it.range.start.line == 17 })
        val stripes = probe.await<LineVerificationStatus>(id, 1) {
            it.perLineStatus.getOrNull(17) == 400 && it.perLineStatus.getOrNull(8) == 200
        }.stripes()
        assertTrue(StripeRange(17, 17, VerificationStripe.ERROR) in stripes)
        assertTrue(stripes.any { it.stripe == VerificationStripe.CONTEXT && 14 in it.first..it.last })
        assertTrue(stripes.any { it.stripe == VerificationStripe.VERIFIED && 8 in it.first..it.last })

        fun references(line: Int): List<Position> {
            val request = ReferenceParams(id, Position(line, 7), ReferenceContext(false))
            return service.references(request).get(10, SECONDS).map { it.range.start }.sortedBy { it.line }
        }
        val calls = references(1)
        assertEquals(listOf(Position(9, 15), Position(16, 15)), calls)
        assertEquals(listOf(Position(15, 2)), references(8))
        assertTrue(references(14).isEmpty())
        for (position in calls + Position(1, 10)) {
            val response = service.definition(DefinitionParams(id, position)).get(10, SECONDS)
            val expected = if (position.line == 1) DefinitionKind.DECLARATION else DefinitionKind.REFERENCE
            val start = if (position.line == 1) Position(1, 7) else position
            assertEquals(expected, definitionKind(response, uri, start))
            val target = response.left.single()
            assertEquals(uri, target.uri)
            assertEquals(Position(1, 7), target.range.start)
        }
        val invalid = text.replace("var value := Increment(2);", "// var value := Increment(2);\n  var value = 4;")
        fun edit(version: Int, source: String) = service.didChange(DidChangeTextDocumentParams(
            VersionedTextDocumentIdentifier(uri, version), listOf(TextDocumentContentChangeEvent(source))
        ))
        edit(2, invalid)
        probe.await<CompilationStatus>(id, 2) { it.status == "ParsingFailed" }
        val error = probe.await<LineVerificationStatus>(id, 2) { it.perLineStatus.getOrNull(17) == 500 }
        val stale = outdatedRanges(error.perLineStatus.size, error.stripes())
        assertEquals(StripeRange(17, 17, VerificationStripe.ERROR),
            stale.single { it.stripe == VerificationStripe.ERROR })
        assertTrue(stale.none { it.stripe == VerificationStripe.VERIFIED })
        edit(3, invalid.replace("var value = 4;", "var value := 4;"))
        probe.await<CompilationStatus>(id, 3) { it.status == "ResolutionSucceeded" }
        assertEquals(4, probe.awaitSymbol(id, 3, 14, Verification.VERIFIED).namedVerifiables.size)
        service.didClose(DidCloseTextDocumentParams(id))
    }

    // Dafny is the reference for our own search, which answers when Dafny cannot.
    @Test fun ownNameSearchAgreesWithDafnyOnEveryIdentifier() = compareNames(Path.of(System.getenv("NAMES_CORPUS") ?: "src/test/resources/names"))

    private fun compareNames(directory: Path) {
        val root = temporary.newFolder("names").toPath().toRealPath()
        val files = Files.walk(directory).use { paths -> paths.filter { it.extension == "dfy" }.toList() }.map {
            val copy = root.resolve(directory.relativize(it).toString())
            Files.createDirectories(copy.parent)
            Files.copy(it, copy)
        }
        root.resolve(DAFNY_CONFIG).writeText("includes = [\"**/*.dfy\"]\n")
        val sources = files.associateWith { Source(it.toUri().toString(), it.readText()) }
        val names = Names(sources.values.toList())
        val problems = mutableListOf<String>()
        var agreed = 0
        var added = 0
        var refined = 0
        val unknown = mutableListOf<String>()
        withServer(files.first(), DafnyOptions(automaticVerification = VerifyOn.NEVER)) { _, server, probe ->
            // Dafny resolves the project once and doesn't repeat the status for files opened later.
            val opened = files.associateWith { server.textDocumentService.open(it, 1) }
            probe.await<CompilationStatus>(opened.getValue(files.first()), 1) { it.status == "ResolutionSucceeded" }
            for ((file, source) in sources) {
                val text = file.readText()
                val id = opened.getValue(file)
                for ((index, token) in source.tokens.withIndex()) {
                    if (!token.isName || source.text(index - 1) == "{:") continue
                    val line = text.substring(0, token.start).count { it == '\n' }
                    val position = Position(line, token.start - text.lastIndexOf('\n', token.start - 1) - 1)
                    val expected = server.textDocumentService.definition(DefinitionParams(id, position)).get(10, SECONDS)
                        .left.orEmpty().map { it.uri to it.range.start }.toSet()
                    val symbols = names.find(source, token.start)
                    // In a refining module Dafny jumps to the same parameter of the refined declaration.
                    val nearer = symbols.singleOrNull()?.kind == SymbolKind.LOCAL && expected.singleOrNull()?.let { (uri, start) ->
                        val target = sources.values.first { it.id == uri }
                        val content = files.first { it.toUri().toString() == uri }.readText().lines()
                        content[start.line].startsWith(token.text, start.character) &&
                            (target !== source || start.line < symbols.single().let { s -> text.substring(0, s.start).count { it == '\n' } })
                    } == true
                    val found = symbols.map {
                        val target = checkNotNull(sources.values.firstOrNull { s -> s === it.source })
                        val content = files.first { f -> f.toUri().toString() == target.id }.readText()
                        target.id to Position(content.substring(0, it.start).count { c -> c == '\n' },
                            it.start - content.lastIndexOf('\n', it.start - 1) - 1)
                    }.toSet()
                    val place = "${file.fileName}:${line + 1}:${position.character + 1} $token"
                    when {
                        found.isEmpty() && expected.isEmpty() -> unknown += "$token"
                        found.isEmpty() -> problems += "$place not found, Dafny: ${expected.map { it.second.line + 1 to it.second.character + 1 }}"
                        expected.isEmpty() -> added++
                        found == expected -> agreed++
                        // Dafny opens the constructor from any part of `new Type.Constructor()`.
                        source.text(index - 1) == "new" -> agreed++
                        nearer -> refined++
                        else -> problems += "$place is ${found.map { it.first.substringAfterLast('/') to it.second.line + 1 }}, Dafny: ${expected.map { it.first.substringAfterLast('/') to it.second.line + 1 }}"
                    }
                }
            }
        }
        println("NAMES agreed=$agreed added=$added refined=$refined problems=${problems.size} unknown=$unknown")
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    private fun roundTrip(mode: VerifyOn) = withServer("Absolute.dfy", mode) { file, server, client ->
        val uri = file.toUri().toString()
        val service = server.textDocumentService
        val text = file.readText()
        val broken = text.replace("== 3", "== 2")
        service.didOpen(DidOpenTextDocumentParams(TextDocumentItem(uri, "dafny", 1, broken)))
        val id = TextDocumentIdentifier(uri)
        val symbol = TextDocumentPositionParams(id, Position(6, 7))
        if (mode == VerifyOn.NEVER) {
            client.awaitSymbol(id, 1, 6, Verification.STALE)
            assertTrue(server.verifySymbol(symbol).get(10, SECONDS))
        }
        client.awaitSymbol(id, 1, 6, Verification.FAILED)
        client.await<PublishDiagnosticsParams>(id, 1) { it.hasErrors() }
        client.await<GhostDiagnostics>(id, 1) { it.diagnostics.isNotEmpty() }

        if (mode == VerifyOn.CHANGE) {
            val stripes = client.await<LineVerificationStatus>(id, 1) {
                it.perLineStatus.getOrNull(8) == 400 && it.perLineStatus.first() == 200
            }.stripes()
            assertTrue(StripeRange(8, 8, VerificationStripe.ERROR) in stripes)
            assertTrue(stripes.any { it.first == 0 && it.stripe == VerificationStripe.VERIFIED })
        }

        val position = Position(8, 11)
        assertTrue(service.hover(HoverParams(id, position)).get(10, SECONDS).contents.toString().contains("Absolute"))
        val definition = service.definition(DefinitionParams(id, position)).get(10, SECONDS)
        val target = definition.left.single()
        assertEquals(Position(0, 9), target.range.start)
        val call = broken.lines()[position.line]
        val declaration = broken.lines()[target.range.start.line]
        assertEquals(
            declaration.substring(target.range.start.character, target.range.end.character),
            identifierAt(call, position.character)?.substring(call)
        )

        service.didChange(DidChangeTextDocumentParams(
            VersionedTextDocumentIdentifier(uri, 2), listOf(TextDocumentContentChangeEvent(text))
        ))
        if (mode == VerifyOn.NEVER) {
            client.awaitSymbol(id, 2, 6, Verification.STALE)
            assertTrue(server.verifySymbol(symbol).get(10, SECONDS))
        }
        client.awaitSymbol(id, 2, 6, Verification.VERIFIED)
        if (mode == VerifyOn.CHANGE) {
            val stripes = client.await<LineVerificationStatus>(id, 2) { it.perLineStatus.getOrNull(8) == 200 }.stripes()
            assertTrue(stripes.any { it.first <= 6 && it.last >= 9 && it.stripe == VerificationStripe.VERIFIED })
            assertFalse(stripes.any { it.stripe == VerificationStripe.ERROR })
        }
        service.didClose(DidCloseTextDocumentParams(id))
    }

    private fun withServer(example: String, mode: VerifyOn, test: (Path, DafnyServer, Probe) -> Unit) {
        withServer(Path.of("examples", example).toAbsolutePath(), DafnyOptions(automaticVerification = mode), test)
    }

    private fun withServer(file: Path, options: DafnyOptions, test: (Path, DafnyServer, Probe) -> Unit): Probe {
        val cli = System.getenv("DAFNY_TEST_CLI")
        assumeTrue("Set DAFNY_TEST_CLI to enable the real server test", !cli.isNullOrBlank())
        // Start it like the plugin does. With a comma as the decimal separator, Dafny on macOS
        // cannot read the solver's model and reports no counterexample at all.
        val command = options.copy(cliPath = cli).serverCommand()
        val process = ProcessBuilder(command)
            .apply { environment().putAll(GeneralCommandLine(command).useVerifierLocale().environment) }
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val executor = Executors.newCachedThreadPool()
        try {
            val client = Probe()
            val launcher = Launcher.Builder<DafnyServer>()
                .setRemoteInterface(DafnyServer::class.java).setLocalService(client)
                .setExecutorService(executor)
                .setInput(process.inputStream).setOutput(process.outputStream).create()
            val listener = launcher.startListening()
            val server = launcher.remoteProxy
            server.initialize(InitializeParams().apply {
                capabilities = ClientCapabilities()
                workspaceFolders = listOf(
                    WorkspaceFolder(file.parent.toUri().toString(), file.parent.fileName.toString())
                )
            }).get(30, SECONDS)
            server.initialized(InitializedParams())
            test(file, server, client)
            server.shutdown().get(10, SECONDS)
            server.exit()
            assertTrue("Dafny did not exit after shutdown", process.waitFor(10, SECONDS))
            listener.get(5, SECONDS)
            return client
        } finally {
            if (process.isAlive) process.destroyForcibly()
            executor.shutdownNow()
        }
    }
}

// A notification can arrive before its corresponding request returns, or after
// the next edit. Match by type, URI, version and payload, retaining other events.
private class Probe : LanguageClient, DafnyNotifications {
    private data class Event(val uri: String, val version: Int?, val value: Any)
    private val inbox = LinkedBlockingQueue<Event>()
    private val received = mutableListOf<Event>()
    private val resolved = ResolvedVersions()

    inline fun <reified T> await(id: TextDocumentIdentifier, version: Int?, noinline match: (T) -> Boolean): T =
        await(id, version, T::class.java, match)

    private fun <T> await(id: TextDocumentIdentifier, version: Int?, type: Class<T>, match: (T) -> Boolean): T {
        val until = System.nanoTime() + SECONDS.toNanos(30)
        var index = 0
        while (true) {
            if (index == received.size) {
                val event = inbox.poll(until - System.nanoTime(), TimeUnit.NANOSECONDS)
                    ?: error("Timed out waiting for ${type.simpleName} on ${id.uri} v$version. " +
                        "Most recent messages: ${received.takeLast(5)}")
                received.add(event)
            }
            val event = received[index++]
            if (event.uri != id.uri || event.version != version || !type.isInstance(event.value)) continue
            val value = type.cast(event.value)
            if (match(value)) return value
        }
    }

    fun awaitSymbol(id: TextDocumentIdentifier, version: Int, line: Int, state: Verification) =
        await<SymbolStatus>(id, version) { it.lines()[line]?.state == state }

    fun hasLineStatus(id: TextDocumentIdentifier, version: Int): Boolean {
        inbox.drainTo(received)
        return received.any { it.uri == id.uri && it.version == version && it.value is LineVerificationStatus }
    }

    fun hasDecorationNotifications(): Boolean {
        inbox.drainTo(received)
        return received.any { it.value is LineVerificationStatus || it.value is GhostDiagnostics }
    }

    override fun started(version: String) = Unit
    override fun versionReceived(version: String) = Unit
    override fun compilation(params: CompilationStatus) {
        resolved.update(params)
        record(params)
    }
    override fun symbols(params: SymbolStatus) = record(params)
    override fun lineStatus(params: LineVerificationStatus) {
        inbox.add(Event(params.uri, params.version, params))
    }
    override fun ghosts(params: GhostDiagnostics) = record(resolved.bind(params))
    override fun publishDiagnostics(params: PublishDiagnosticsParams) {
        inbox.add(Event(params.uri, params.version, params))
    }

    private fun record(update: DafnyUpdate) {
        inbox.add(Event(update.uri, update.version, update))
    }

    override fun telemetryEvent(data: Any?) = Unit
    override fun showMessage(params: MessageParams) = Unit
    override fun logMessage(params: MessageParams) = Unit
    override fun showMessageRequest(params: ShowMessageRequestParams) =
        CompletableFuture.completedFuture<MessageActionItem>(null)
}
