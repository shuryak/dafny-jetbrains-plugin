package com.github.shuryak.dafny.execution

import com.intellij.execution.filters.Filter
import com.intellij.execution.filters.OpenFileHyperlinkInfo
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import java.nio.file.InvalidPathException
import java.nio.file.Path

internal data class SourceLink(val path: String, val line: Int, val column: Int, val range: IntRange)

private val LINK = Regex("""^(.+\.dfyi?)\((\d+),(\d+)\): """)

internal fun sourceLink(line: String): SourceLink? {
    val match = LINK.find(line) ?: return null
    val (path, row, column) = match.destructured
    return SourceLink(path, row.toIntOrNull() ?: return null, column.toIntOrNull() ?: return null,
        0..match.value.length - ": ".length - 1)
}

// Dafny prints file.dfy(line,column), with one-based lines and zero-based columns.
internal class DafnyLinkFilter(private val project: Project, private val directory: Path?) : Filter {
    override fun applyFilter(line: String, entireLength: Int): Filter.Result? {
        val link = sourceLink(line) ?: return null
        val path = try {
            directory?.resolve(link.path) ?: Path.of(link.path)
        } catch (_: InvalidPathException) {
            return null
        }
        val file = LocalFileSystem.getInstance().findFileByNioFile(path.normalize()) ?: return null
        val start = entireLength - line.length
        return Filter.Result(start + link.range.first, start + link.range.last + 1,
            OpenFileHyperlinkInfo(project, file, link.line - 1, link.column))
    }
}
