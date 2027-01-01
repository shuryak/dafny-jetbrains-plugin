package com.github.shuryak.dafny.names

import com.github.shuryak.dafny.DAFNY_CONFIG
import com.github.shuryak.dafny.isDafnySource
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.impl.LoadTextUtil
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
import java.lang.ref.SoftReference

/** A name in a file of the project. */
internal class Place(val file: VirtualFile, val range: TextRange, val name: String)

private class Parsed(val stamp: Long, val source: Source)

// Soft references let the IDE drop the sources of a large project when memory is short.
private val PARSED = Key.create<SoftReference<Parsed>>("dafny.names")

/** Declarations of [file]. The result is shared until its text changes. Call it in a read action. */
internal fun parse(file: VirtualFile): Source {
    val document = FileDocumentManager.getInstance().getCachedDocument(file)
    val stamp = document?.modificationStamp ?: file.modificationStamp
    file.getUserData(PARSED)?.get()?.takeIf { it.stamp == stamp }?.let { return it.source }
    ProgressManager.checkCanceled()
    val text = document?.immutableCharSequence ?: LoadTextUtil.loadText(file)
    return Source(file.url, text).also { file.putUserData(PARSED, SoftReference(Parsed(stamp, it))) }
}

/** Project sources by URL. Only the current file is known until the project is indexed. */
private fun sources(project: Project, file: VirtualFile): Map<String, VirtualFile> {
    val files = if (DumbService.isDumb(project)) emptyList() else GlobalSearchScope.projectScope(project).let { scope ->
        listOf("dfy", "dfyi").flatMap { FilenameIndex.getAllFilesByExt(project, it, scope) }
    }
    return (files + file).associateBy { it.url }
}

private fun names(files: Map<String, VirtualFile>) = Names(files.values.map(::parse), ProgressManager::checkCanceled)

/**
 * Where the name at [offset] leads: from a use to its declaration, from a declaration to its uses.
 * Call it in a read action.
 */
internal fun findPlaces(project: Project, file: VirtualFile, offset: Int): List<Place> {
    val files = sources(project, file)
    val current = parse(file)
    val names = names(files)
    val symbols = names.find(current, offset)
    val self = symbols.singleOrNull()?.takeIf { it.source === current && offset in it.start until it.end }
    if (self != null) return usages(names, files, self)
    return symbols.map { Place(files.getValue(it.source.id), TextRange(it.start, it.end), it.name) }
}

/** Uses of the name at [offset] in the whole project, without its declaration. Call it in a read action. */
internal fun findUsages(project: Project, file: VirtualFile, offset: Int): List<Place> {
    val files = sources(project, file)
    val names = names(files)
    return names.find(parse(file), offset).flatMap { usages(names, files, it) }
}

private fun usages(names: Names, files: Map<String, VirtualFile>, symbol: Symbol) =
    names.usages(symbol).map { (source, token) ->
        Place(files.getValue(source.id), TextRange(token.start, token.end), token.text)
    }

/** Names that fit at [offset]. Call it in a read action. */
internal fun suggest(project: Project, file: VirtualFile, offset: Int): List<Suggestion> {
    val files = sources(project, file)
    val included by lazy { included(file) }
    val directory by lazy {
        generateSequence(file.parent) { it.parent }.firstOrNull { it.findChild(DAFNY_CONFIG) != null }
    }
    return Suggestions(names(files)) { other ->
        other.id in included || directory?.let { VfsUtilCore.isAncestor(it, files.getValue(other.id), true) } == true
    }.at(parse(file), offset)
}

/** URLs of [file] and everything it includes. */
private fun included(file: VirtualFile): Set<String> {
    val visible = linkedSetOf(file.url)
    val queue = ArrayDeque(listOf(file))
    while (queue.isNotEmpty()) {
        val next = queue.removeFirst()
        for (path in parse(next).includes) {
            val included = next.parent?.findFileByRelativePath(path) ?: continue
            if (included.isDafnySource && visible.add(included.url)) queue += included
        }
    }
    return visible
}

/** Modules that [file] uses and Dafny doesn't see, because neither an `include` nor a project lists them. */
internal fun missingModules(project: Project, file: VirtualFile): List<String> =
    names(sources(project, file)).missingModules(parse(file), included(file))
