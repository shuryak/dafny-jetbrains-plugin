package com.github.shuryak.dafny.sdk

import com.intellij.util.io.HttpRequests
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipInputStream

// Pin each platform archive to the digest published at
// https://github.com/dafny-lang/dafny/releases/expanded_assets/v4.11.0
internal enum class DafnyDistribution(val platform: String, internal val sha256: String) {
    MAC_ARM("arm64-macos-13", "c90c75e7d5db9c6ccbb7127840dfe43f0ac938b039a7ebed146d8ead383a572f"),
    MAC_X64("x64-macos-13", "5fc0de946c5b2fad33f16bd22a5b06f4fd0dfa7f6d770284237e3f1f3ca9f73d"),
    LINUX_X64("x64-ubuntu-22.04", "a46a9ff7cdd720f7955854c78e95df13f4cfe6b80691b05f8654fe19e8267179"),
    WINDOWS_X64("x64-windows-2022", "3653f05a111ca21e234709ea7b25ce96083fd6c6f10484256ba54110dbc0654d");

    val archiveName get() = "dafny-$VERSION-$platform.zip"
    val destination get() = DafnyInstallation.managedRoot.resolve("$VERSION-$platform")

    // Network and offline imports both use the exact same verification and extraction path.
    fun install(
        archive: Path? = null,
        target: Path = destination,
        checkCanceled: () -> Unit = {},
    ): DafnyInstallation {
        if (Files.exists(target)) {
            val installed = DafnyInstallation.inspect(target)
            if (installed?.version == VERSION && installed.bundledZ3) {
                // A local import must validate the selected file even on a cache hit.
                if (archive != null) verifyArchive(archive, OutputStream.nullOutputStream(), checkCanceled)
                return installed
            }
            throw IOException("A different installation exists at $target. Choose an SDK directory with Add instead.")
        }
        Files.createDirectories(target.parent)
        val stage = Files.createTempDirectory(target.parent, ".install-")
        try {
            val zip = stage.resolve("release.zip")
            verifyArchive(archive, Files.newOutputStream(zip), checkCanceled)
            extract(zip, stage, checkCanceled)
            val unpacked = stage.resolve("dafny")
            val sdk = DafnyInstallation.inspect(unpacked)
            if (sdk == null || sdk.version != VERSION || !sdk.bundledZ3) {
                throw IOException("The SDK archive does not contain Dafny $VERSION and its bundled Z3 solver.")
            }
            checkCanceled()
            Files.move(unpacked, target)
            return sdk.copy(home = target)
        } finally {
            // Only remove this operation's private staging directory. Never delete an existing SDK.
            stage.toFile().deleteRecursively()
        }
    }

    private fun verifyArchive(archive: Path?, destination: OutputStream, checkCanceled: () -> Unit) {
        val digest = MessageDigest.getInstance("SHA-256")
        DigestOutputStream(destination, digest).use { output ->
            fun copy(input: InputStream) = copyBounded(input, output, 256L shl 20, checkCanceled)
            if (archive != null) {
                Files.newInputStream(archive).use(::copy)
            } else {
                HttpRequests.request("https://github.com/dafny-lang/dafny/releases/download/v$VERSION/$archiveName")
                    .productNameAsUserAgent().connectTimeout(15_000).readTimeout(30_000)
                    .connect { copy(it.inputStream) }
            }
        }
        if (HexFormat.of().formatHex(digest.digest()) != sha256) {
            throw IOException("SHA-256 mismatch. Expected the official $archiveName archive.")
        }
    }

    companion object {
        const val VERSION = "4.11.0"

        fun current(
            os: String = System.getProperty("os.name"),
            arch: String = System.getProperty("os.arch"),
        ): DafnyDistribution? {
            val x64 = arch.lowercase() in setOf("amd64", "x86_64", "x64")
            return when {
                os.startsWith("Mac", true) && arch.lowercase() in setOf("aarch64", "arm64") -> MAC_ARM
                os.startsWith("Mac", true) && x64 -> MAC_X64
                os.startsWith("Linux", true) && x64 -> LINUX_X64
                os.startsWith("Windows", true) && x64 -> WINDOWS_X64
                else -> null
            }
        }

        private fun copyBounded(
            input: InputStream,
            output: OutputStream,
            limit: Long,
            checkCanceled: () -> Unit,
        ): Long {
            val buffer = ByteArray(64 * 1024)
            var count = 0L
            while (true) {
                checkCanceled()
                val bytes = input.read(buffer)
                if (bytes < 0) break
                count += bytes
                if (count > limit) throw IOException("The SDK exceeds the expected size limit.")
                output.write(buffer, 0, bytes)
            }
            return count
        }

        private fun extract(archive: Path, stage: Path, checkCanceled: () -> Unit) {
            val home = stage.resolve("dafny")
            var remaining = 1L shl 30
            ZipInputStream(Files.newInputStream(archive).buffered()).use { zip ->
                while (true) {
                    checkCanceled()
                    val entry = zip.nextEntry ?: break
                    val file = stage.resolve(entry.name).normalize()
                    if (!file.startsWith(home)) throw IOException("Invalid SDK archive entry.")
                    if (entry.isDirectory) {
                        Files.createDirectories(file)
                        continue
                    }
                    Files.createDirectories(file.parent)
                    Files.newOutputStream(file, StandardOpenOption.CREATE_NEW).use { output ->
                        remaining -= copyBounded(zip, output, remaining, checkCanceled)
                    }
                    if (file == home.resolve(DafnyInstallation.executable) || entry.name.startsWith("dafny/z3/bin/")) {
                        if (!Files.isExecutable(file) && !file.toFile().setExecutable(true, true)) {
                            throw IOException("Cannot mark ${file.fileName} executable.")
                        }
                    }
                }
            }
        }
    }
}
