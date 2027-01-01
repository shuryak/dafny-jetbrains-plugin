package com.github.shuryak.dafny.ide

import com.github.shuryak.dafny.DafnyServerControl
import com.github.shuryak.dafny.lsp.Verification

/** Dafny compiles the whole project but by itself verifies only the file that was opened first or edited. */
internal suspend fun Scenario.checkProjectFiles() {
    manager.openFiles.forEach(manager::closeFile)
    project.messageBus.syncPublisher(DafnyServerControl.TOPIC).restart()
    open("editing/Client.dfy").awaitProof(2, Verification.VERIFIED)

    suspend fun openLibrary() = open("editing/Library.dfy").also {
        it.awaitProof(0, Verification.VERIFIED)
        it.awaitProof(6, Verification.FAILED)
        await("status of a file that opened second") { statusBar() == "Dafny: 1 of 2 failed" }
    }
    openLibrary()
    manager.closeFile(file("editing/Library.dfy"))
    val library = openLibrary()
    snapshot("second-file")

    val original = library.document.text
    try {
        edit { library.document.insertString(0, "// Moved\n") }
        library.awaitProof(1, Verification.VERIFIED)
        library.awaitProof(7, Verification.FAILED)
        open("editing/Client.dfy").awaitProof(2, Verification.VERIFIED)
        open("editing/Library.dfy")
    } finally {
        edit { library.document.setText(original) }
    }
    library.awaitProof(6, Verification.FAILED)
}
