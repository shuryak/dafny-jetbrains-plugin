package com.github.shuryak.dafny.lsp

import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.jsonrpc.services.ServiceEndpoints
import org.junit.Assert.*
import org.junit.Test

class DafnyVerificationTest {
    @Test fun clientAdvertisesCustomNotifications() {
        val methods = ServiceEndpoints.getSupportedMethods(DafnyClient::class.java)
        assertTrue("dafny/textDocument/symbolStatus" in methods)
        assertTrue("dafny/ghost/diagnostics" in methods)
        assertTrue("dafny/verification/status/gutter" in methods)
    }

    @Test fun ghostSnapshotsNeedASuccessfulResolutionOfTheSameFile() {
        val versions = ResolvedVersions()
        fun status(version: Int?, name: String, uri: String = "file:///a.dfy") =
            versions.update(CompilationStatus(uri, version, name))
        fun bound() = versions.bind(GhostDiagnostics("file:///a.dfy", 1, emptyList())).version
        assertNull(bound())
        status(0, "ResolutionSucceeded")
        assertEquals(0, bound())
        status(8, "ResolutionSucceeded", "file:///b.dfy")
        assertEquals(0, bound())
        status(4, "ResolutionSucceeded")
        assertEquals(4, bound())
        status(5, "ParsingFailed")
        assertNull(bound())
        status(6, "ResolutionSucceeded")
        status(null, "Parsing")
        assertNull("Closing the document must drop its ghost ranges", bound())
    }

    @Test fun failedSymbolTakesPrecedenceOnSharedLine() {
        fun symbol(line: Int, status: Int) = Verifiable(Range(Position(line, 0), Position(line, 1)), status)
        val update = SymbolStatus("file:///case.dfy", 7, listOf(
            symbol(0, 4), symbol(0, 5), symbol(1, 5), symbol(1, 2), symbol(2, 0), symbol(3, 999)
        ))
        assertEquals(
            mapOf(0 to Verification.FAILED, 1 to Verification.PENDING, 2 to Verification.STALE),
            update.lines().mapValues { it.value.state }
        )
    }

    @Test fun historyUpdatesInPlaceAndKeepsOnlyCompletedSnapshots() {
        val history = ProofHistory()
        fun report(stamp: Long, state: Verification, path: String = "a.dfy") =
            ProofReport(path, stamp, listOf(ProofResult("Check", 6, 7, state, "method Check()")))
        history.update(report(1, Verification.PENDING))
        history.update(report(2, Verification.PENDING))
        history.update(report(2, Verification.FAILED))
        assertTrue(history.older.isEmpty())
        // Dafny started to check the same text again when the user edited it.
        history.update(report(2, Verification.PENDING))
        history.update(report(3, Verification.PENDING))
        history.update(report(3, Verification.VERIFIED))
        assertEquals(Verification.FAILED, history.older.single().results.single().status)
        history.update(report(3, Verification.VERIFIED, "b.dfy"))
        assertEquals("b.dfy", history.current?.fileName)
        assertEquals("a.dfy", history.older.first().fileName)
        for (stamp in 4L..25L) history.update(report(stamp, Verification.VERIFIED))
        assertEquals(10, history.older.size)
        assertEquals(24L, history.older.first().stamp)
    }
}
