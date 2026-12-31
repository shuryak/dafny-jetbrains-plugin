package com.github.shuryak.dafny

import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.junit.Assert.*
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

class StalledProofsTest {
    private val proofs = StalledProofs<String>()

    private fun symbols(version: Int?, vararg statuses: Int) = SymbolStatus("file:///A.dfy", version,
        statuses.mapIndexed { line, status -> Verifiable(Range(Position(line, 7), Position(line, 8)), status) })

    @Test fun waitsLongerThanAnyProofMayRun() {
        assertNull(DafnyOptions().stallTimeout)
        assertEquals(25.seconds, DafnyOptions(analyzeProofs = true).stallTimeout)
        assertEquals(60.seconds, DafnyOptions(analyzeProofs = true, verificationTimeLimit = 0).stallTimeout)
    }

    @Test fun onlyFilesWithPendingProofsVerifyAgain() {
        proofs.put("done", symbols(1, 5, 4, 0))
        assertTrue(proofs.isEmpty)
        proofs.put("queued", symbols(1, 5, 1))
        proofs.put("running", symbols(3, 2, 5))
        assertEquals("queued", proofs.next()?.first)
        assertEquals(listOf(Position(0, 7)), proofs.next()?.second?.pending())
        assertNull(proofs.next())
    }

    @Test fun slowProofIsRestartedOnlyOnceUntilTheTextChanges() {
        proofs.put("slow", symbols(1, 2))
        assertNotNull(proofs.next())
        // Closing the file clears its symbols, and the new compilation queues the proof again.
        proofs.put("slow", symbols(null))
        assertTrue(proofs.isEmpty)
        proofs.put("slow", symbols(1, 1))
        proofs.put("slow", symbols(1, 2))
        assertNull(proofs.next())
        proofs.edited("slow")
        assertTrue(proofs.isEmpty)
        proofs.put("slow", symbols(2, 2))
        assertNotNull(proofs.next())
    }
}
