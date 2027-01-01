package com.github.shuryak.dafny.wizard

import com.github.shuryak.dafny.dafnyFileIcon
import com.intellij.ide.util.projectWizard.WizardContext
import com.intellij.ide.wizard.AbstractNewProjectWizardStep
import com.intellij.ide.wizard.NewProjectWizardBaseData.Companion.baseData
import com.intellij.ide.wizard.NewProjectWizardStep
import com.intellij.ide.wizard.language.LanguageGeneratorNewProjectWizard
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.module.GeneralModuleType
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.dsl.builder.Panel
import java.io.IOException

internal class DafnyProjectWizard : LanguageGeneratorNewProjectWizard {
    override val name = "Dafny"
    override val icon get() = dafnyFileIcon
    override fun isEnabled(context: WizardContext) = context.isCreatingNewProject
    override fun createStep(parent: NewProjectWizardStep): NewProjectWizardStep = DafnyProjectStep(parent)
}

private class DafnyProjectStep(parent: NewProjectWizardStep) : AbstractNewProjectWizardStep(parent) {
    private val choices = NewDafnyProject()

    override fun setupUI(builder: Panel) = choices.rows(builder)

    override fun setupProject(project: Project) {
        val path = requireNotNull(baseData).contentEntryPath
        val root = WriteAction.compute<VirtualFile?, IOException> { VfsUtil.createDirectories(path) } ?: return
        choices.create(project, root) { configureModule(project, root) }
    }

    private fun configureModule(project: Project, root: VirtualFile) {
        val modules = ModuleManager.getInstance(project)
        if (modules.modules.isNotEmpty()) return
        val path = ".idea/${root.name}.iml"
        if (root.findFileByRelativePath(path) != null) return
        val module = modules.newModule(root.toNioPath().resolve(path), GeneralModuleType.TYPE_ID)
        ModuleRootModificationUtil.modifyModel(module) {
            it.addContentEntry(root)
            it.inheritSdk()
            true
        }
    }
}
