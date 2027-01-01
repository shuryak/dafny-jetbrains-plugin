package com.github.shuryak.dafny.editor

import com.github.shuryak.dafny.names.Place
import com.github.shuryak.dafny.names.Symbol
import com.github.shuryak.dafny.names.SymbolKind
import com.github.shuryak.dafny.names.declarations
import com.intellij.icons.AllIcons
import com.intellij.navigation.ChooseByNameContributorEx
import com.intellij.navigation.ItemPresentation
import com.intellij.navigation.NavigationItem
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.util.Processor
import com.intellij.util.indexing.FindSymbolParameters
import com.intellij.util.indexing.IdFilter
import javax.swing.Icon

/** Go to Symbol in the whole project. The server would find only what it checks together with the open files. */
internal open class DafnySymbols(private val fits: (Symbol) -> Boolean = { true }) : ChooseByNameContributorEx {
    override fun processNames(processor: Processor<in String>, scope: GlobalSearchScope, filter: IdFilter?) {
        val project = scope.project ?: return
        declarations(project, scope).filter { (_, symbol) -> fits(symbol) }.map { (_, symbol) -> symbol.name }
            .distinct().all(processor::process)
    }

    override fun processElementsWithName(
        name: String, processor: Processor<in NavigationItem>, parameters: FindSymbolParameters,
    ) {
        declarations(parameters.project, parameters.searchScope)
            .filter { (_, symbol) -> symbol.name == name && fits(symbol) }
            .map { (place, symbol) -> DafnySymbol(parameters.project, place, symbol) }
            .all(processor::process)
    }
}

/** Go to Class. */
internal class DafnyTypes : DafnySymbols({ it.kind == SymbolKind.TYPE || it.kind == SymbolKind.MODULE })

private class DafnySymbol(
    private val project: Project, private val place: Place, symbol: Symbol,
) : NavigationItem, ItemPresentation {
    private val icon = symbol.icon
    private val container = symbol.parent?.qualifiedName.orEmpty()

    override fun getName() = place.name
    override fun getPresentation() = this
    override fun getPresentableText() = place.name
    override fun getLocationString() = listOf(container, place.file.name).filter(String::isNotEmpty).joinToString(" · ")
    override fun getIcon(unused: Boolean) = icon
    override fun canNavigate() = place.file.isValid
    override fun canNavigateToSource() = canNavigate()
    override fun navigate(requestFocus: Boolean) =
        OpenFileDescriptor(project, place.file, place.range.startOffset).navigate(requestFocus)

    // Search Everywhere joins equal results of Go to Class and Go to Symbol.
    override fun equals(other: Any?) =
        other is DafnySymbol && other.place.file == place.file && other.place.range == place.range
    override fun hashCode() = 31 * place.file.hashCode() + place.range.hashCode()
}

internal val Symbol.icon: Icon
    get() = when (kind) {
        SymbolKind.MODULE, SymbolKind.IMPORT, SymbolKind.EXPORT -> AllIcons.Nodes.Package
        SymbolKind.TYPE -> if (keyword == "trait") AllIcons.Nodes.Interface else AllIcons.Nodes.Class
        SymbolKind.CONSTRUCTOR -> AllIcons.Nodes.Enum
        SymbolKind.FIELD -> AllIcons.Nodes.Field
        SymbolKind.CALLABLE ->
            if (keyword == "function" || keyword == "predicate") AllIcons.Nodes.Function else AllIcons.Nodes.Method
        SymbolKind.LOCAL, SymbolKind.LABEL -> AllIcons.Nodes.Variable
    }
