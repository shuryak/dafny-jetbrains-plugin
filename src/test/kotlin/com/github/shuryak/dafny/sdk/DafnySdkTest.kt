package com.github.shuryak.dafny.sdk

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.io.path.readText
import kotlin.io.path.writeText

class DafnySdkTest {
    @get:Rule val temporary = TemporaryFolder()
    private val root get() = temporary.root.toPath()

    private fun sdk(home: Path, version: String = "4.11.0"): Path {
        Files.createDirectories(home)
        val cli = Files.createFile(home.resolve(DafnyInstallation.executable))
        cli.toFile().setExecutable(true)
        home.resolve("Dafny.deps.json").writeText("""{"targets":{"Dafny/$version":{}}}""")
        return home
    }

    private fun addSolver(home: Path): Path {
        val solver = Files.createDirectories(home.resolve("z3/bin")).resolve("z3-4.12.1")
        Files.createFile(solver).toFile().setExecutable(true)
        return solver
    }

    private fun officialArchive(): Path {
        val archive = System.getenv("DAFNY_TEST_ARCHIVE")
        assumeTrue("Set DAFNY_TEST_ARCHIVE to the official 4.11.0 ZIP for this OS and architecture",
            !archive.isNullOrBlank())
        return Path.of(archive)
    }

    // Dafny has no Linux arm64 release, so such a host tests an emulated x64 archive.
    // The digest names the release, whatever the file is called.
    private fun releaseOf(archive: Path): DafnyDistribution {
        val digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(archive)))
        return DafnyDistribution.entries.single { it.sha256 == digest }
    }

    // Inject the event only after the installer has accepted the digest and started unpacking.
    private fun duringExtraction(directory: Path, event: () -> Unit): () -> Unit {
        var stage: Path? = null
        var triggered = false
        return {
            if (stage == null) stage = Files.list(directory).use { it.findFirst().orElse(null) }
            if (!triggered && stage?.resolve("dafny/Dafny.dll")?.let { Files.isRegularFile(it) } == true) {
                triggered = true
                event()
            }
        }
    }

    @Test fun discoversNestedSdkAndHomebrewPackageVersionsWithoutLaunchingTools() {
        val home = sdk(root.resolve("Dafny SDK/dafny"))
        addSolver(home)
        assertEquals(DafnyInstallation(home, "4.11.0", true), DafnyInstallation.inspect(home.parent))

        val bin = sdk(root.resolve("brew/bin"), "4.10.0")
        val metadata = "Dafny.deps.json"
        Files.move(bin.resolve(metadata), Files.createDirectories(root.resolve("brew/libexec")).resolve(metadata))
        assertEquals(DafnyInstallation(bin, "4.10.0", false), DafnyInstallation.inspect(bin.parent))
    }

    @Test fun discoveryPrefersExplicitEnvironmentAndIgnoresRelativeOrPartialInstallations() {
        val explicit = sdk(root.resolve("explicit"))
        val onPath = sdk(root.resolve("on path"))
        val managed = sdk(root.resolve("sdks/4.11.0"))
        val partial = sdk(root.resolve("sdks/.install-abc"))
        val env = mapOf("DAFNY_HOME" to explicit.toString(), "PATH" to ".${File.pathSeparator}$onPath")
        val detected = DafnyInstallation.detect(env, managed.parent, root).map { it.home }
        assertEquals(listOf(explicit, onPath, managed), detected.take(3))
        assertFalse(partial in detected)
        assertEquals(managed, DafnyInstallation.candidates(emptyMap(), managed.parent, root).first())
    }

    @Test fun distributionMatchesTheRuntimeArchitecture() {
        assertEquals(DafnyDistribution.MAC_ARM, DafnyDistribution.current("Mac OS X", "aarch64"))
        assertEquals(DafnyDistribution.MAC_X64, DafnyDistribution.current("Mac OS X", "x86_64"))
        assertEquals(DafnyDistribution.WINDOWS_X64, DafnyDistribution.current("Windows 11", "amd64"))
        assertEquals(DafnyDistribution.LINUX_X64, DafnyDistribution.current("Linux", "x64"))
        assertNull(DafnyDistribution.current("Linux", "aarch64"))
    }

    @Test fun automaticDiscoverySkipsManagedReleasesForOtherPlatforms() {
        val managed = root.resolve("sdks")
        val current = DafnyDistribution.current()
        // A shared home directory may have executable launchers from more than one OS or architecture.
        for (distribution in DafnyDistribution.entries) {
            sdk(managed.resolve(distribution.destination.fileName))
        }
        val local = sdk(managed.resolve("4.10.0"), "4.10.0")
        val candidates = DafnyInstallation.candidates(emptyMap(), managed, root)
            .filter { it.startsWith(managed) }.toList()
        assertEquals(listOfNotNull(current?.let { managed.resolve(it.destination.fileName) }, local), candidates)
    }

    @Test fun executableAliasesAreDeduplicatedButIndependentCopiesOfTheSameVersionRemain() {
        assumeTrue("Creating symbolic links may require special privileges on Windows", File.separatorChar == '/')
        val home = sdk(root.resolve("real SDK"))
        addSolver(home)
        val alias = Files.createDirectory(root.resolve("on PATH"))
        val cli = DafnyInstallation.executable
        Files.createSymbolicLink(alias.resolve(cli), home.resolve(cli))
        val copy = sdk(root.resolve("second SDK"))
        val env = mapOf("PATH" to listOf(alias, home, alias, copy).joinToString(File.pathSeparator))
        val found = DafnyInstallation.detect(env, root.resolve("sdks"), root).filter { it.home.startsWith(root) }
        assertEquals(listOf(alias, copy), found.map { it.home })
        assertTrue(found.first().bundledZ3)
        assertEquals("4.11.0", found.first().version)
    }

    @Test fun brokenEntriesDoNotHideLaterLaunchersOrTreatPathAsAnSdkParent() {
        val parent = root.resolve("tools")
        val bin = sdk(parent.resolve("bin"))
        val onPath = sdk(root.resolve("valid"))
        val invalid = "invalid\u0000path"
        val env = mapOf(
            "DAFNY_HOME" to invalid,
            "PATH" to listOf("", parent, invalid, onPath).joinToString(File.pathSeparator)
        )
        val detected = DafnyInstallation.candidates(env, root.resolve("sdks"), root).first()
        assertEquals(onPath, detected)
        // In contrast to PATH, DAFNY_HOME and the SDK chooser accept a parent directory.
        assertEquals(bin, DafnyInstallation.candidates(env + ("DAFNY_HOME" to parent.toString()), root, root).first())
        val type = DafnySdkType()
        assertEquals(bin.toString(), type.adjustSelectedSdkHome(parent.toString()))
        assertFalse(type.isValidSdkHome(invalid))
    }

    @Test fun standaloneLaunchersRemainSelectableWithoutRecognizedPackageMetadata() {
        val home = sdk(root.resolve("standalone"))
        val metadata = home.resolve("Dafny.deps.json")
        metadata.writeText("""{"targets":{"DafnyCore/4.11.0":{}}}""")
        val type = DafnySdkType()
        assertTrue(type.isValidSdkHome(home.toString()))
        assertNull(type.getVersionString(home.toString()))
        Files.delete(metadata)
        assertEquals("Dafny", type.suggestSdkName(null, home.toString()))
        Files.delete(home.resolve(DafnyInstallation.executable))
        assertFalse(type.isValidSdkHome(home.toString()))
    }

    @Test fun failedAndCancelledImportsDoNotPublishOrOverwriteFiles() {
        val archive = root.resolve("archive.zip")
        archive.writeText("tampered download")
        val destination = root.resolve("sdks/4.11.0")
        val release = DafnyDistribution.MAC_ARM
        val mismatch = assertThrows(IOException::class.java) { release.install(archive, destination) }
        assertTrue(mismatch.message.orEmpty().contains("SHA-256"))
        assertThrows(CancellationException::class.java) {
            release.install(archive, destination) { throw CancellationException() }
        }
        assertTrue(destination.parent.toFile().listFiles()!!.isEmpty())
        val old = Files.createDirectories(destination).resolve("preserve.txt")
        old.writeText("existing")
        assertThrows(IOException::class.java) { release.install(archive, destination) }
        assertEquals("existing", old.readText())
    }

    @Test fun explicitlySelectedZipIsValidatedEvenWhenTheSdkIsAlreadyInstalled() {
        val existing = sdk(root.resolve("installed"))
        val solver = addSolver(existing)
        val invalid = root.resolve("wrong.zip")
        invalid.writeText("not the selected release")
        val error = assertThrows(IOException::class.java) {
            DafnyDistribution.MAC_ARM.install(invalid, existing)
        }
        assertTrue(error.message.orEmpty().contains("SHA-256"))
        assertTrue(Files.isExecutable(solver))
    }

    @Test fun incompatibleCachesAreNeverReusedOrReplaced() {
        val old = sdk(root.resolve("old"), "4.10.0")
        addSolver(old)
        val missingSolver = sdk(root.resolve("missing solver"))
        Files.createDirectories(missingSolver.resolve("z3/bin/z3-4.12.1"))
        val release = DafnyDistribution.MAC_ARM
        for (home in listOf(old, missingSolver)) {
            val metadata = home.resolve("Dafny.deps.json")
            val original = metadata.readText()
            assertThrows(IOException::class.java) { release.install(target = home) }
            assertEquals(original, metadata.readText())
            assertTrue(Files.isExecutable(home.resolve(DafnyInstallation.executable)))
        }
    }

    @Test fun unreadableInputAndBlockedDestinationLeaveOtherFilesAlone() {
        val blocked = root.resolve("not a directory")
        blocked.writeText("keep")
        val missing = root.resolve("absent.zip")
        val target = root.resolve("managed/release")
        val sibling = Files.createDirectories(target.parent.resolve(".install-other")).resolve("keep.txt")
        sibling.writeText("concurrent operation")
        val release = DafnyDistribution.MAC_ARM
        assertThrows(IOException::class.java) { release.install(missing, blocked.resolve("release")) }
        assertThrows(IOException::class.java) { release.install(missing, target) }
        assertEquals("keep", blocked.readText())
        assertEquals("concurrent operation", sibling.readText())
        assertEquals(listOf(sibling.parent), Files.list(target.parent).use { it.toList() })
    }

    @Test fun cancellingAnImportAfterExtractionStartsCleansThePartialSdk() {
        val archive = officialArchive()
        val release = releaseOf(archive)
        val managed = Files.createDirectory(root.resolve("managed"))
        val destination = managed.resolve("sdk")
        assertThrows(CancellationException::class.java) {
            release.install(archive, destination, duringExtraction(managed) { throw CancellationException() })
        }
        assertFalse(Files.exists(destination))
        assertTrue(Files.list(managed).use { it.findAny().isEmpty })
    }

    @Test fun destinationCreatedDuringExtractionSurvivesFailedPublication() {
        val archive = officialArchive()
        val release = releaseOf(archive)
        val managed = Files.createDirectory(root.resolve("managed"))
        val destination = managed.resolve("sdk")
        val concurrentPublish = duringExtraction(managed) {
            Files.createDirectory(destination).resolve("keep.txt").writeText("first installation")
        }
        assertThrows(IOException::class.java) { release.install(archive, destination, concurrentPublish) }
        assertEquals("first installation", destination.resolve("keep.txt").readText())
        assertEquals(listOf(destination), Files.list(managed).use { it.toList() })
        assertFalse(Files.exists(destination.resolve(DafnyInstallation.executable)))
    }

    @Test fun importOfficialArchiveAndVerifyUsingBundledZ3() {
        val archive = officialArchive()
        val distribution = releaseOf(archive)
        val destination = root.resolve("SDK with spaces")
        val sdk = distribution.install(archive, destination)
        assertEquals("4.11.0", sdk.version)
        assertTrue(sdk.bundledZ3)
        val marker = destination.resolve("user-file")
        marker.writeText("keep")
        assertEquals(sdk, distribution.install(target = destination))
        assertEquals(sdk, distribution.install(archive, destination))
        assertEquals("keep", marker.readText())
        val output = root.resolve("result.txt")
        val file = root.resolve("Simple.dfy")
        file.writeText("method Verify(x: int) { assert x + 1 > x; }")
        val process = ProcessBuilder(sdk.home.resolve(DafnyInstallation.executable).toString(), "verify",
            file.toString())
            .apply { environment()["PATH"] = "" }
            .directory(root.toFile()).redirectErrorStream(true).redirectOutput(output.toFile()).start()
        try {
            assertTrue(process.waitFor(30, SECONDS))
            assertEquals(output.readText(), 0, process.exitValue())
            assertTrue(output.readText().contains("1 verified, 0 errors"))
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }
}
