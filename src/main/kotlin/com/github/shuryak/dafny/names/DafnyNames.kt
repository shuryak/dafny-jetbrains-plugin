package com.github.shuryak.dafny.names

import com.github.shuryak.dafny.dafnyProjectDirectory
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

/** A name in a file of the project. The [kind] is known for declarations. */
internal class Place(val file: VirtualFile, val range: TextRange, val name: String, val kind: String? = null)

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
    val files = if (DumbService.isDumb(project)) emptyList()
        else files(project, GlobalSearchScope.projectScope(project))
    return (files + file).associateBy { it.url }
}

private fun files(project: Project, scope: GlobalSearchScope) =
    listOf("dfy", "dfyi").flatMap { FilenameIndex.getAllFilesByExt(project, it, scope) }

private fun Symbol.placeIn(file: VirtualFile) = Place(file, TextRange(start, end), name, kindName)

/** Modules, types and their members in [scope]. Call it in a read action. */
internal fun declarations(project: Project, scope: GlobalSearchScope): Sequence<Pair<Place, Symbol>> =
    files(project, scope).asSequence().flatMap { file ->
        parse(file).declarations.map { it.placeIn(file) to it }
    }

private fun names(files: Map<String, VirtualFile>) = Names(files.values.map(::parse), ProgressManager::checkCanceled)

/** Declarations of the name at [offset], which can be one of them itself. Call it in a read action. */
internal fun findPlaces(project: Project, file: VirtualFile, offset: Int): List<Place> {
    val files = sources(project, file)
    return names(files).find(parse(file), offset)
        .map { it.placeIn(files.getValue(it.source.id)) }
}

/** Uses of the name at [offset] in the whole project, without its declaration. Call it in a read action. */
internal fun findUsages(project: Project, file: VirtualFile, offset: Int): List<Place> {
    val files = sources(project, file)
    val names = names(files)
    return names.find(parse(file), offset).flatMap(names::usages).map { (source, token) ->
        Place(files.getValue(source.id), TextRange(token.start, token.end), token.text)
    }
}

/** Everything in [file] that means the same as the name at [offset], with its declaration. Call it in a read action. */
internal fun findOccurrences(project: Project, file: VirtualFile, offset: Int): List<TextRange> {
    val source = parse(file)
    if (!source.isName(source.indexAt(offset))) return emptyList()
    val names = names(sources(project, file))
    return names.find(source, offset).flatMap { symbol ->
        val declaration = TextRange(symbol.start, symbol.end).takeIf { symbol.source === source }
        listOfNotNull(declaration) + names.usages(symbol, listOf(source)).map { (_, token) ->
            TextRange(token.start, token.end)
        }
    }.distinct()
}

/** What Quick Documentation shows about a declaration. */
internal class Description(val place: Place, val header: String, val documentation: String)

/** The first declaration of the name at [offset]. Call it in a read action. */
internal fun describe(project: Project, file: VirtualFile, offset: Int): Description? {
    val files = sources(project, file)
    val symbol = names(files).find(parse(file), offset).firstOrNull() ?: return null
    return Description(symbol.placeIn(files.getValue(symbol.source.id)), symbol.header, symbol.documentation)
}

/** The call around [offset]. Call it in a read action. */
internal fun findCall(project: Project, file: VirtualFile, offset: Int, start: Int?): Call? =
    names(sources(project, file)).callAround(parse(file), offset, start)

/** Names that fit at [offset]. Call it in a read action. */
internal fun suggest(project: Project, file: VirtualFile, offset: Int): List<Suggestion> {
    val files = sources(project, file)
    val included by lazy { included(file) }
    val directory by lazy { file.dafnyProjectDirectory }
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
