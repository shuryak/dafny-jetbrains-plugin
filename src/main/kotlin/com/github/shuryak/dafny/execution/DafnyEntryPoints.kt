package com.github.shuryak.dafny.execution

import com.github.shuryak.dafny.names.Source
import com.github.shuryak.dafny.names.Symbol
import com.github.shuryak.dafny.names.enclosing

/** A method that Dafny can start. Dafny itself checks the parameters. */
internal data class EntryMethod(val name: String, val offset: Int, val test: Boolean = false)

private val Symbol.entry: EntryMethod?
    get() = if (keyword != "method" || isGhost || source.text(at + 1) != "(") null
        else EntryMethod(qualifiedName, start, hasAttribute("test"))

internal val Source.entryMethods get() = declarations.mapNotNull { it.entry }

/** Methods with a gutter icon: tests and everything that can start a program. */
internal val Source.runnableMethods get() = entryMethods.filter { it.test || it.name.substringAfterLast('.') == "Main" }

/** The test around [offset]. */
internal fun Source.testAt(offset: Int) = enclosing(offset).firstNotNullOfOrNull { it.entry }?.takeIf { it.test }
