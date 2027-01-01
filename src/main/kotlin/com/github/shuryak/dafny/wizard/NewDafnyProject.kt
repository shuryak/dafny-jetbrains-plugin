package com.github.shuryak.dafny.wizard

import com.github.shuryak.dafny.DAFNY_CONFIG
import com.github.shuryak.dafny.DafnyBackend
import com.github.shuryak.dafny.dafnyProjectConfig
import com.github.shuryak.dafny.sdk.DafnySdkChooser
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.bindItem
import com.intellij.ui.dsl.builder.bindSelected
import java.io.IOException

/** Choices for a new project, shared by the wizard of IntelliJ IDEA and the dialog of other IDEs. */
internal class NewDafnyProject {
    private val sdk by lazy { DafnySdkChooser() }
    private var target = DafnyBackend.PYTHON
    private var addSample = true

    fun rows(builder: Panel) {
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

    /** Writes the files that [root] lacks, and opens the first one. [configure] runs in the same write action. */
    fun create(project: Project, root: VirtualFile, configure: () -> Unit = {}) {
        val files = starterFiles(target, addSample)
        val initialFile = WriteCommandAction.writeCommandAction(project)
            .withName("Create Dafny project")
            .compute<VirtualFile?, IOException> {
                sdk.applyTo(project)
                configure()
                for ((name, text) in files) {
                    if (root.findChild(name) != null) continue
                    VfsUtil.saveText(root.createChildData(this, name), text)
                }
                root.findChild(if (addSample) "Main.dfy" else DAFNY_CONFIG)
            }
        if (initialFile != null) openWhenReady(project, initialFile)
    }
}

internal fun openWhenReady(project: Project, file: VirtualFile) {
    DumbService.getInstance(project).smartInvokeLater {
        if (!project.isDisposed && file.isValid && !file.isDirectory) OpenFileDescriptor(project, file).navigate(true)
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
