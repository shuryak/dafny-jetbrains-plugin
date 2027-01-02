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

/** A name in a file of the project. The [kind] and the [owner] around it are known for declarations. */
internal class Place(
    val file: VirtualFile, val range: TextRange, val name: String, val kind: String? = null, val owner: String? = null,
)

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

private fun Symbol.placeIn(file: VirtualFile) =
    Place(file, TextRange(start, end), name, kindName, parent?.qualifiedName?.takeIf(String::isNotEmpty))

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

/** A declaration in the gutter with names of what it implements and of what implements it. */
internal class Relation(val place: Place, val supers: List<String>, val implementations: List<String>)

/** Declarations of [file] that implement others or have implementations. Call it in a read action. */
internal fun relations(project: Project, file: VirtualFile): List<Relation> {
    val inheritance = Inheritance(names(sources(project, file)))
    return parse(file).declarations.map { symbol ->
        // What a type extends stands beside its name.
        val supers = if (symbol.kind in SCOPES) emptyList() else inheritance.supers(symbol)
        val implementations = inheritance.implementations(symbol)
        Relation(symbol.placeIn(file), supers.map { it.ownerName }, implementations.map {
            if (symbol.kind in SCOPES) it.qualifiedName else it.ownerName
        })
    }.filter { it.supers.isNotEmpty() || it.implementations.isNotEmpty() }
}

private val SCOPES = setOf(SymbolKind.MODULE, SymbolKind.TYPE)
private val Symbol.ownerName get() = parent?.qualifiedName.orEmpty()

/** What implements the name at [offset], or its declaration if nothing does. Call it in a read action. */
internal fun findImplementations(project: Project, file: VirtualFile, offset: Int): List<Place> {
    val files = sources(project, file)
    val names = names(files)
    val inheritance = Inheritance(names)
    val source = parse(file)
    return names.find(source, offset).flatMap { symbol ->
        val found = inheritance.implementations(symbol)
        val isHere = symbol.source === source && offset in symbol.start..symbol.end
        // A trait can also implement its own method.
        if (!isHere && (found.isEmpty() || symbol.kind == SymbolKind.CALLABLE && symbol.hasBody)) listOf(symbol) + found
        else found
    }.distinct().map { it.placeIn(files.getValue(it.source.id)) }
}

/** What the closest declaration around [offset] implements, extends or refines. Call it in a read action. */
internal fun findSupers(project: Project, file: VirtualFile, offset: Int): List<Place> {
    val files = sources(project, file)
    val inheritance = Inheritance(names(files))
    val source = parse(file)
    val around = source.declared[source.indexAt(offset)]?.let(::listOf).orEmpty() + source.enclosing(offset)
    return around.firstNotNullOfOrNull { symbol -> inheritance.supers(symbol).ifEmpty { null } }.orEmpty()
        .map { it.placeIn(files.getValue(it.source.id)) }
}

/** [place] can be out of date, so its declaration is found again by name. */
internal fun findImplementations(project: Project, place: Place) =
    place.declaration()?.let { findImplementations(project, place.file, it.start) }.orEmpty()

internal fun findSupers(project: Project, place: Place) =
    place.declaration()?.let { findSupers(project, place.file, it.start) }.orEmpty()

private fun Place.declaration() = if (!file.isValid) null else parse(file).declarations.firstOrNull {
    it.name == name && it.parent?.qualifiedName.orEmpty() == owner.orEmpty()
}

/**
 * Everything to change together with the name at [offset]. With a [newName], also checks that it is free.
 * Throws a [RenameProblem]. Call it in a read action.
 */
internal fun findRenamed(project: Project, file: VirtualFile, offset: Int, newName: String?): List<Place> {
    val files = sources(project, file)
    val renaming = Renaming(files.values.map(::parse), linked(file, files.values), ProgressManager::checkCanceled)
    val source = parse(file)
    val (name, found) = renaming.occurrences(source, offset)
    return (if (newName == null) found else renaming.rename(source, offset, newName)).map {
        Place(files.getValue(it.source), TextRange.from(it.start, name.length), name)
    }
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

/** URLs of [file] and of everything that `include` joins with it, in any direction. */
private fun linked(file: VirtualFile, files: Collection<VirtualFile>): Set<String> {
    val programs = files.map(::included)
    val result = included(file).toMutableSet()
    do {
        val size = result.size
        programs.filter { it.any(result::contains) }.forEach(result::addAll)
    } while (result.size > size)
    return result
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
