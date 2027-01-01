package com.github.shuryak.dafny.lsp

import com.github.shuryak.dafny.DAFNY_CONFIG
import com.github.shuryak.dafny.DafnyOptions
import com.github.shuryak.dafny.VerifyOn
import com.github.shuryak.dafny.dafnyProjectConfig
import com.github.shuryak.dafny.editor.VerificationStripe
import com.github.shuryak.dafny.names.identifierAt
import org.eclipse.lsp4j.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit.SECONDS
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
            val location = result.left.single()
            assertEquals(library.toUri().toString(), location.uri)
            assertEquals(declaration, location.range.start)

            val source = service.open(library, 7)
            val definition = service.definition(DefinitionParams(source, declaration)).get(10, SECONDS)
            assertEquals(source.uri to declaration, definition.left.single().let { it.uri to it.range.start })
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

}
