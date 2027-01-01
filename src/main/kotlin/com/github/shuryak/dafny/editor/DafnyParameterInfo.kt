package com.github.shuryak.dafny.editor

import com.github.shuryak.dafny.isDafnySource
import com.github.shuryak.dafny.names.Call
import com.github.shuryak.dafny.names.Signature
import com.github.shuryak.dafny.names.findCall
import com.intellij.lang.parameterInfo.CreateParameterInfoContext
import com.intellij.lang.parameterInfo.ParameterInfoContext
import com.intellij.lang.parameterInfo.ParameterInfoHandler
import com.intellij.lang.parameterInfo.ParameterInfoUIContext
import com.intellij.lang.parameterInfo.UpdateParameterInfoContext
import com.intellij.openapi.project.DumbAware
import com.intellij.psi.PsiFile

/** Shows parameters and highlights the current one, which Dafny doesn't tell. It answers for the other names. */
internal class DafnyParameterInfo : ParameterInfoHandler<PsiFile, Signature>, DumbAware {
    override fun findElementForParameterInfo(context: CreateParameterInfoContext): PsiFile? {
        val call = context.call() ?: return null
        context.itemsToShow = call.signatures.toTypedArray()
        return context.file
    }

    override fun showParameterInfo(element: PsiFile, context: CreateParameterInfoContext) {
        context.call()?.let { context.showHint(element, it.start, this) }
    }

    override fun findElementForUpdatingParameterInfo(context: UpdateParameterInfoContext) =
        context.file.takeIf { context.call(context.parameterListStart) != null }

    override fun updateParameterInfo(owner: PsiFile, context: UpdateParameterInfoContext) {
        val signature = context.objectsToView.firstOrNull() as? Signature ?: return
        val call = context.call(context.parameterListStart) ?: return
        context.setCurrentParameter(call.parameter(signature, context.offset))
    }

    override fun updateUI(signature: Signature, context: ParameterInfoUIContext) {
        val parameters = signature.parameters
        val current = context.currentParameterIndex.takeIf { it in signature.names.indices }
        val start = current?.let { index -> parameters.take(index).sumOf { it.length + SEPARATOR.length } } ?: -1
        val end = current?.let { start + parameters[it].length } ?: -1
        context.setupUIComponentPresentation(
            parameters.joinToString(SEPARATOR).ifEmpty { "<no parameters>" }, start, end,
            !context.isUIComponentEnabled, false, false, context.defaultParameterColor,
        )
    }

    private fun ParameterInfoContext.call(start: Int? = null): Call? =
        file.virtualFile?.takeIf { it.isDafnySource }?.let { findCall(project, it, offset, start) }

    private companion object {
        const val SEPARATOR = ", "
    }
}
