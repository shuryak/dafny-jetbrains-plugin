package com.github.shuryak.dafny.execution

import com.github.shuryak.dafny.DAFNY_CONFIG
import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.actions.LazyRunConfigurationProducer
import com.intellij.execution.configurations.ConfigurationTypeUtil
import com.intellij.openapi.util.Ref
import com.intellij.psi.PsiElement

internal class DafnyConfigurationProducer : LazyRunConfigurationProducer<DafnyRunConfiguration>() {
    override fun getConfigurationFactory() =
        ConfigurationTypeUtil.findConfigurationType(DafnyConfigurationType::class.java).configurationFactories.single()

    private fun file(context: ConfigurationContext) = context.location?.virtualFile?.takeIf {
        it.isValid && it.isInLocalFileSystem && !it.isDirectory &&
            (it.extension == "dfy" || it.name == DAFNY_CONFIG)
    }

    override fun setupConfigurationFromContext(
        configuration: DafnyRunConfiguration,
        context: ConfigurationContext,
        sourceElement: Ref<PsiElement>,
    ): Boolean {
        val file = file(context) ?: return false
        configuration.options.filePath = file.path
        configuration.setGeneratedName()
        return true
    }

    override fun isConfigurationFromContext(
        configuration: DafnyRunConfiguration,
        context: ConfigurationContext,
    ): Boolean {
        val file = file(context) ?: return false
        return configuration.options.filePath == file.path && configuration.options.mainMethod.isNullOrEmpty()
    }
}
