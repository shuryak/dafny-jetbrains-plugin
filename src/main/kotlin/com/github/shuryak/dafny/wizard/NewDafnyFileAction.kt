package com.github.shuryak.dafny.wizard

import com.github.shuryak.dafny.dafnyFileIcon
import com.intellij.icons.AllIcons
import com.intellij.ide.actions.CreateFileFromTemplateAction
import com.intellij.ide.actions.CreateFileFromTemplateDialog
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.InputValidatorEx
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiFile

internal class NewDafnyFileAction : CreateFileFromTemplateAction(), DumbAware {
    override fun buildDialog(project: Project, directory: PsiDirectory, builder: CreateFileFromTemplateDialog.Builder) {
        builder.setTitle("New Dafny File")
            .addKind("File", dafnyFileIcon, "Dafny File")
            .addKind("Module", AllIcons.Nodes.Module, "Dafny Module", DeclarationName)
            .addKind("Class", AllIcons.Nodes.Class, "Dafny Class", DeclarationName)
            .addKind("Trait", AllIcons.Nodes.Interface, "Dafny Trait", DeclarationName)
            .addKind("Lemma", AllIcons.Nodes.Method, "Dafny Lemma", DeclarationName)
    }

    override fun getActionName(directory: PsiDirectory, newName: String, templateName: String) =
        "Create $templateName $newName"

    // Keep the optional extension out of the Velocity NAME used by declarations.
    override fun createFile(name: String, templateName: String, dir: PsiDirectory): PsiFile? =
        super.createFile(name.removeSuffix(".dfy"), templateName, dir)
}

internal object DeclarationName : InputValidatorEx {
    private val identifier = Regex("[a-zA-Z'?][a-zA-Z0-9_?']*")

    override fun getErrorText(inputString: String): String? {
        val name = inputString.removeSuffix(".dfy")
        return if (identifier.matches(name)) null else "Enter a Dafny identifier, for example Account"
    }
}
