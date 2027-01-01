package com.github.shuryak.dafny

import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.vfs.VirtualFile
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

internal const val DAFNY_CONFIG = "dfyconfig.toml"

internal fun isDafnyFile(name: String) =
    name.endsWith(".dfy") || name.endsWith(".dfyi") || name == DAFNY_CONFIG

internal val VirtualFile.isDafnySource get() = extension == "dfy" || extension == "dfyi"

internal val dafnyFileIcon get() = IconLoader.getIcon("/icons/dafnyFile.svg", DafnyBackend::class.java)

internal enum class DafnyBackend(val id: String, private val label: String) {
    CSHARP("cs", "C#"), GO("go", "Go"), JAVASCRIPT("js", "JavaScript"),
    JAVA("java", "Java"), PYTHON("py", "Python"), CPP("cpp", "C++ (experimental)");

    override fun toString() = label
}

internal fun dafnyProjectConfig(target: String): String {
    require(DafnyBackend.entries.any { it.id == target }) { "Unknown Dafny backend: $target" }
    return """
        includes = ["**/*.dfy"]
        excludes = ["bin/**/*.dfy", "build/**/*.dfy", "out/**/*.dfy"]

        [options]
        target = "$target"
    """.trimIndent() + "\n"
}

// A new configuration must be readable by the external server before it restarts.
// CREATE_NEW protects a file created while the dialog was open.
internal fun createDafnyConfig(path: Path, backend: DafnyBackend) {
    try {
        Files.writeString(path, dafnyProjectConfig(backend.id), StandardOpenOption.CREATE_NEW)
    } catch (exists: FileAlreadyExistsException) {
        if (!Files.isRegularFile(path)) throw exists
    }
}

/**
 * The project file that Dafny takes for [file], or the file itself without one. Like the language server,
 * it can be above the directory open in the IDE. Globs, inherited options and command-line precedence
 * are left to Dafny. Call it on a background thread: the commands need what is on the disk.
 */
internal fun dafnyInput(file: Path): Path {
    val source = file.toAbsolutePath().normalize()
    if (source.fileName?.toString() == DAFNY_CONFIG) return source
    return generateSequence(source.parent) { it.parent }.map { it.resolve(DAFNY_CONFIG) }
        .firstOrNull { Files.isRegularFile(it) } ?: source
}

/** Directory of the project file that [dafnyInput] finds, as the IDE sees it. */
internal val VirtualFile.dafnyProjectDirectory: VirtualFile?
    get() = generateSequence(parent) { it.parent }.firstOrNull { it.findChild(DAFNY_CONFIG)?.isDirectory == false }
