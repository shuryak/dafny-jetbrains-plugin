package com.github.shuryak.dafny.wizard

import com.github.shuryak.dafny.DAFNY_CONFIG
import com.github.shuryak.dafny.DafnyBackend
import com.github.shuryak.dafny.dafnyFileIcon
import com.github.shuryak.dafny.dafnyProjectConfig
import com.github.shuryak.dafny.sdk.DafnySdkChooser
import com.intellij.ide.util.projectWizard.WizardContext
import com.intellij.ide.wizard.AbstractNewProjectWizardStep
import com.intellij.ide.wizard.NewProjectWizardBaseData.Companion.baseData
import com.intellij.ide.wizard.NewProjectWizardStep
import com.intellij.ide.wizard.language.LanguageGeneratorNewProjectWizard
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.module.GeneralModuleType
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.bindItem
import com.intellij.ui.dsl.builder.bindSelected
import java.io.IOException

internal class DafnyProjectWizard : LanguageGeneratorNewProjectWizard {
    override val name = "Dafny"
    override val icon get() = dafnyFileIcon
    override fun isEnabled(context: WizardContext) = context.isCreatingNewProject
    override fun createStep(parent: NewProjectWizardStep): NewProjectWizardStep = DafnyProjectStep(parent)
}

private class DafnyProjectStep(parent: NewProjectWizardStep) : AbstractNewProjectWizardStep(parent) {
    private val sdk by lazy { DafnySdkChooser() }
    private var target = DafnyBackend.PYTHON
    private var addSample = true

    override fun setupUI(builder: Panel) {
        builder.row("Dafny SDK") {
            cell(sdk.component).align(AlignX.FILL)
        }
        builder.row("Target language") {
            comboBox(DafnyBackend.entries).bindItem({ target }, { target = requireNotNull(it) })
                .comment("Stored in dfyconfig.toml. Running code also requires the selected language's toolchain.")
        }
        builder.row {
            checkBox("Add sample code").bindSelected(::addSample)
        }
    }

    override fun setupProject(project: Project) {
        val rootPath = requireNotNull(baseData).contentEntryPath
        val files = starterFiles(target, addSample)
        val initialFile = WriteCommandAction.writeCommandAction(project)
            .withName("Create Dafny project")
            .compute<VirtualFile?, IOException> {
                val root = VfsUtil.createDirectories(rootPath)
                sdk.applyTo(project)
                configureModule(project, root)
                for ((name, text) in files) {
                    if (root.findChild(name) != null) continue
                    VfsUtil.saveText(root.createChildData(this, name), text)
                }
                root.findChild(if (addSample) "Main.dfy" else DAFNY_CONFIG)
            }
        if (initialFile != null) {
            DumbService.getInstance(project).smartInvokeLater {
                if (!project.isDisposed && initialFile.isValid && !initialFile.isDirectory) {
                    FileEditorManager.getInstance(project).openFile(initialFile, true)
                }
            }
        }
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

internal fun starterFiles(target: DafnyBackend, addSample: Boolean): Map<String, String> = buildMap {
    put(DAFNY_CONFIG, dafnyProjectConfig(target.id))
    if (addSample) {
        put("Main.dfy", """
            function Double(n: nat): nat
              ensures Double(n) >= n
            {
              n * 2
            }

            method Main() {
              assert Double(21) == 42;
              print "Hello, Dafny!\n";
            }
        """.trimIndent() + "\n")
    }
}
