package com.github.shuryak.dafny.execution

import com.github.shuryak.dafny.DafnyBackend
import com.github.shuryak.dafny.names.parse
import com.intellij.execution.configuration.EnvironmentVariablesTextFieldWithBrowseButton
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.concurrency.AppExecutorUtil
import java.nio.file.InvalidPathException
import java.nio.file.Path
import javax.swing.DefaultComboBoxModel
import javax.swing.event.DocumentEvent

internal class DafnyRunEditor(private val project: Project) : SettingsEditor<DafnyRunConfiguration>() {
    private val source = TextFieldWithBrowseButton().apply {
        addBrowseFolderListener(
            project, FileChooserDescriptorFactory.singleFile().withTitle("Select Dafny File or dfyconfig.toml")
        )
    }
    private val directory = TextFieldWithBrowseButton().apply {
        addBrowseFolderListener(project, FileChooserDescriptorFactory.singleDir().withTitle("Select Working Directory"))
    }
    private val command = ComboBox(arrayOf("Run program", "Run tests"))
    private val testing get() = command.selectedIndex == 1
    private val entry = ComboBox<String>().apply { isEditable = true }
    private val backend = ComboBox(arrayOf("Project default") + DafnyBackend.entries.map { it.toString() })
    private val dafnyArgs = JBTextField()
    private val args = JBTextField()
    private val environment = EnvironmentVariablesTextFieldWithBrowseButton(project)

    init {
        command.addActionListener {
            args.isEnabled = !testing
            suggestEntries()
        }
        source.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) = suggestEntries()
        })
    }

    /** Lists the methods of the file, also while a modal dialog shows this form. */
    private fun suggestEntries() {
        val input = source.text.trim()
        val tests = testing
        ReadAction.nonBlocking<List<String>> {
            val methods = file(input)?.let { parse(it).entryMethods }.orEmpty()
            methods.filter { it.test || !tests }.map { it.name }.distinct()
        }.expireWith(this).coalesceBy(this).finishOnUiThread(ModalityState.any()) { names ->
            val typed = entry.editor.item
            entry.model = DefaultComboBoxModel((listOf("") + names).toTypedArray())
            entry.selectedItem = typed
        }.submit(AppExecutorUtil.getAppExecutorService())
    }

    private fun file(input: String): VirtualFile? {
        if (!input.endsWith(".dfy")) return null
        val selected = try {
            Path.of(input)
        } catch (_: InvalidPathException) {
            return null
        }
        val path = if (selected.isAbsolute) selected else Path.of(project.basePath ?: return null).resolve(selected)
        return LocalFileSystem.getInstance().findFileByNioFile(path.normalize())?.takeUnless { it.isDirectory }
    }

    override fun createEditor() = panel {
        row("Dafny file or project") { cell(source).align(AlignX.FILL) }
        row("Command") { cell(command) }
        row("Method") {
            cell(entry).align(AlignX.FILL).comment(
                "Choose a method or enter a qualified name such as App.Main. " +
                    "Leave blank to run every test or let Dafny find Main."
            )
        }
        row("Target") { cell(backend) }
        row("Dafny options") { cell(dafnyArgs).align(AlignX.FILL).comment("Additional options for dafny run or dafny test") }
        row("Program arguments") {
            cell(args).align(AlignX.FILL).comment("Use double quotes around arguments containing spaces. Tests take no arguments.")
        }
        row("Working directory") { cell(directory).align(AlignX.FILL).comment("Defaults to the project directory.") }
        row("Environment variables") { cell(environment).align(AlignX.FILL) }
    }

    override fun resetEditorFrom(configuration: DafnyRunConfiguration) {
        val options = configuration.options
        source.text = options.filePath.orEmpty()
        command.selectedIndex = if (options.testing) 1 else 0
        entry.selectedItem = (if (options.testing) options.testMethod else options.mainMethod).orEmpty()
        backend.selectedIndex = DafnyBackend.entries.indexOfFirst { it.id == options.target } + 1
        dafnyArgs.text = options.dafnyArguments.orEmpty()
        args.text = options.programArguments.orEmpty()
        directory.text = options.workingDirectory.orEmpty()
        environment.envs = options.environment
        environment.isPassParentEnvs = options.inheritEnvironment
    }

    override fun applyEditorTo(configuration: DafnyRunConfiguration) {
        val options = configuration.options
        options.filePath = source.text.trim()
        options.testing = testing
        val method = entry.editor.item?.toString()?.trim()
        options.mainMethod = method.takeIf { !testing }
        options.testMethod = method.takeIf { testing }
        options.target = DafnyBackend.entries.getOrNull(backend.selectedIndex - 1)?.id
        options.dafnyArguments = dafnyArgs.text
        options.programArguments = args.text
        options.workingDirectory = directory.text.trim()
        options.environment = environment.envs.toMutableMap()
        options.inheritEnvironment = environment.isPassParentEnvs
    }
}
