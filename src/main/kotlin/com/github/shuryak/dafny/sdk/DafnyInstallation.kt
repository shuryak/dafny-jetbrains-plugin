package com.github.shuryak.dafny.sdk

import com.github.shuryak.dafny.DafnyOptions
import com.intellij.util.EnvironmentUtil
import com.intellij.util.text.VersionComparatorUtil
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/** SDK home is the directory that contains the executable, including for Homebrew. */
internal data class DafnyInstallation(val home: Path, val version: String?, val bundledZ3: Boolean) {
    val label get() = listOfNotNull("Dafny", version, if (bundledZ3) "with Z3" else null).joinToString(" ")

    companion object {
        val executable get() = if (File.separatorChar == '\\') "dafny.exe" else "dafny"
        private val userHome: Path get() = Path.of(System.getProperty("user.home"))
        val managedRoot: Path get() = userHome.resolve(".dafny/sdks")

        fun isHome(home: Path): Boolean {
            val file = home.resolve(executable)
            return home.isAbsolute && Files.isRegularFile(file) && Files.isExecutable(file)
        }

        fun home(path: Path): Path? =
            sequenceOf(path, path.resolve("bin"), path.resolve("dafny")).firstOrNull(::isHome)?.normalize()

        fun inspect(path: Path): DafnyInstallation? {
            val home = home(path) ?: return null
            val actual = try {
                home.resolve(executable).toRealPath().parent
            } catch (_: IOException) {
                home
            }
            val version = readVersion(actual) ?: actual.parent?.resolve("libexec")?.let(::readVersion)
                ?: toolVersion(actual)
            val solvers = actual.resolve("z3/bin")
            val bundled = try {
                Files.isDirectory(solvers) && Files.newDirectoryStream(solvers, "z3-*").use { files ->
                    files.any { Files.isRegularFile(it) && Files.isExecutable(it) }
                }
            } catch (_: IOException) {
                false
            }
            return DafnyInstallation(home, version, bundled)
        }

        // `verify --progress:Batch` appeared in 4.10. Do not send it to a version that would reject it.
        fun reportsProofs(options: DafnyOptions): Boolean {
            val version = path(options.cliPath.trim())?.parent?.let(::inspect)?.version ?: return false
            return VersionComparatorUtil.compare(version, "4.10.0") >= 0
        }

        /** Drops options that an older or unknown Dafny could reject. */
        fun supported(options: DafnyOptions): DafnyOptions =
            if (options.analyzeProofs && !reportsProofs(options)) options.copy(analyzeProofs = false) else options

        // Read package metadata instead of executing every binary found on PATH.
        private fun readVersion(home: Path): String? = try {
            Files.newBufferedReader(home.resolve("Dafny.deps.json")).use { reader ->
                val prefix = CharArray(4096)
                val count = reader.read(prefix)
                if (count <= 0) null else Regex("\"Dafny/([0-9]+[.][0-9]+[.][0-9]+[A-Za-z0-9.+-]*)\"")
                    .find(String(prefix, 0, count))?.groupValues?.get(1)
            }
        } catch (_: IOException) {
            null
        }

        // `dotnet tool install` keeps a launcher here and the package in .store/dafny/<version>.
        private fun toolVersion(home: Path): String? = try {
            Files.newDirectoryStream(home.resolve(".store/dafny")).use { versions ->
                versions.map { it.fileName.toString() }.singleOrNull { it.first().isDigit() }
            }
        } catch (_: IOException) {
            null
        }

        fun detect(
            environment: Map<String, String> = EnvironmentUtil.getEnvironmentMap(),
            managed: Path = managedRoot,
            user: Path = userHome,
        ): List<DafnyInstallation> = candidates(environment, managed, user)
            .distinctBy { try { it.resolve(executable).toRealPath() } catch (_: IOException) { it } }
            .mapNotNull(::inspect).toList()

        fun automaticHome(): Path? =
            candidates(EnvironmentUtil.getEnvironmentMap(), managedRoot, userHome).firstOrNull()

        private fun path(value: String?): Path? = try {
            value?.takeIf(String::isNotBlank)?.let(Path::of)?.takeIf(Path::isAbsolute)
        } catch (_: InvalidPathException) {
            null
        }

        internal fun candidates(
            environment: Map<String, String>,
            managed: Path,
            user: Path,
        ): Sequence<Path> = sequence {
            path(environment["DAFNY_HOME"])?.let(::home)?.let { yield(it) }
            // PATH entries are executable directories, not arbitrary parent directories.
            environment["PATH"]?.split(File.pathSeparatorChar)?.mapNotNull(::path)?.forEach { yield(it) }
            if (Files.isDirectory(managed)) {
                val entries = try {
                    val current = DafnyDistribution.current()
                    Files.newDirectoryStream(managed).use { entries ->
                        entries.filter { directory ->
                            val name = directory.fileName.toString()
                            // A shared home may contain several platform builds. Keep untagged local SDKs.
                            !name.startsWith('.') && DafnyDistribution.entries.none {
                                it != current && name.endsWith("-${it.platform}")
                            }
                        }.sortedDescending()
                    }
                } catch (_: IOException) {
                    emptyList()
                }
                yieldAll(entries)
            }
            yield(user.resolve(".dotnet/tools"))
            yield(user.resolve(".local/bin"))
            yield(user.resolve("dafny"))
            yield(Path.of("/opt/homebrew/bin"))
            yield(Path.of("/usr/local/bin"))
            yield(Path.of("/opt/dafny"))
        }.filter(::isHome)
    }
}
