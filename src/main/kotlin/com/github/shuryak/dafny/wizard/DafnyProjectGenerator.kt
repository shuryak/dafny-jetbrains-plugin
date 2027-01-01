package com.github.shuryak.dafny.wizard

import com.github.shuryak.dafny.dafnyFileIcon
import com.intellij.ide.util.projectWizard.SettingsStep
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.DirectoryProjectGeneratorBase
import com.intellij.platform.ProjectGeneratorPeer
import com.intellij.ui.dsl.builder.panel

/** New Project in GoLand, Rider and other IDEs without the wizard of IntelliJ IDEA. */
internal class DafnyProjectGenerator : DirectoryProjectGeneratorBase<NewDafnyProject>() {
    override fun getName() = "Dafny"
    override fun getLogo() = dafnyFileIcon
    override fun createPeer(): ProjectGeneratorPeer<NewDafnyProject> = DafnyProjectPeer()

    // The IDE has already created the directory and its module.
    override fun generateProject(project: Project, root: VirtualFile, settings: NewDafnyProject, module: Module) =
        settings.create(project, root)
}

private class DafnyProjectPeer : ProjectGeneratorPeer<NewDafnyProject> {
    private val choices = NewDafnyProject()
    private val form by lazy { panel { choices.rows(this) } }

    override fun getComponent(location: TextFieldWithBrowseButton, checkValid: Runnable) = form
    override fun buildUI(step: SettingsStep) = step.addSettingsComponent(form)

    override fun getSettings(): NewDafnyProject {
        form.apply()
        return choices
    }

    override fun validate(): ValidationInfo? = null
    override fun isBackgroundJobRunning() = false
}
