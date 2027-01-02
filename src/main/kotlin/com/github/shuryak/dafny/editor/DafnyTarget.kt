package com.github.shuryak.dafny.editor

import com.github.shuryak.dafny.names.Place
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.impl.FakePsiElement

/** A name inside a TextMate file, which has no syntax tree of its own. */
internal open class DafnyTarget(private val file: PsiFile, val place: Place) : FakePsiElement() {
    private val line = file.viewProvider.document?.let { document ->
        val number = document.getLineNumber(place.range.startOffset)
        val range = TextRange(document.getLineStartOffset(number), document.getLineEndOffset(number))
        number + 1 to document.getText(range)
    }

    override fun getParent(): PsiElement = file
    override fun getContainingFile(): PsiFile = file
    override fun getName() = place.name
    override fun getTextOffset() = place.range.startOffset
    override fun getTextRange(): TextRange = place.range
    // Several targets are shown in a list, where the source line and the type around it tell them apart.
    override fun getPresentableText() = line?.second?.trim() ?: place.name
    override fun getLocationString() =
        listOfNotNull(place.owner, place.file.name + line?.let { ":${it.first}" }.orEmpty()).joinToString(" · ")
    override fun canNavigate() = place.file.isValid
    override fun canNavigateToSource() = canNavigate()
    override fun navigate(requestFocus: Boolean) =
        OpenFileDescriptor(project, place.file, place.range.startOffset).navigate(requestFocus)
    override fun equals(other: Any?) =
        other is DafnyTarget && other.place.file == place.file && other.place.range == place.range
    override fun hashCode() = 31 * place.file.hashCode() + place.range.hashCode()
}

/** Call it in a read action. */
internal fun List<Place>.targets(project: Project): List<DafnyTarget> {
    val manager = PsiManager.getInstance(project)
    return mapNotNull { place -> manager.findFile(place.file)?.let { DafnyTarget(it, place) } }
}
