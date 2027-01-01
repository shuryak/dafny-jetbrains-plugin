package com.github.shuryak.dafny.execution

import com.github.shuryak.dafny.DAFNY_CONFIG
import com.github.shuryak.dafny.names.parse
import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.actions.LazyRunConfigurationProducer
import com.intellij.execution.configurations.ConfigurationTypeUtil
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.Ref
import com.intellij.psi.PsiElement

internal class DafnyConfigurationProducer : LazyRunConfigurationProducer<DafnyRunConfiguration>() {
    override fun getConfigurationFactory() =
        ConfigurationTypeUtil.findConfigurationType(DafnyConfigurationType::class.java).configurationFactories.single()

    private fun file(context: ConfigurationContext) = context.location?.virtualFile?.takeIf {
        it.isValid && it.isInLocalFileSystem && !it.isDirectory &&
            (it.extension == "dfy" || it.name == DAFNY_CONFIG)
    }

    /** Inside a test the context means that test, as in other languages. Anywhere else it means the program. */
    private fun test(context: ConfigurationContext): String? {
        val editor = CommonDataKeys.EDITOR.getData(context.dataContext) ?: return null
        val file = FileDocumentManager.getInstance().getFile(editor.document) ?: return null
        if (file != file(context)) return null
        return parse(file).testAt(editor.caretModel.offset)?.name
    }

    override fun setupConfigurationFromContext(
        configuration: DafnyRunConfiguration,
        context: ConfigurationContext,
        sourceElement: Ref<PsiElement>,
    ): Boolean {
        val file = file(context) ?: return false
        val test = test(context)
        configuration.options.start(file.path, test, test != null)
        configuration.setGeneratedName()
        return true
    }

    override fun isConfigurationFromContext(
        configuration: DafnyRunConfiguration,
        context: ConfigurationContext,
    ): Boolean {
        val file = file(context) ?: return false
        val test = test(context)
        return configuration.options.starts(file.path, test, test != null)
    }
}
