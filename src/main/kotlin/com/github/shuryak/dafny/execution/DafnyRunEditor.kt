package com.github.shuryak.dafny.execution

import com.github.shuryak.dafny.DafnyBackend
import com.intellij.execution.configuration.EnvironmentVariablesTextFieldWithBrowseButton
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import kotlinx.coroutines.*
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
    private var lookup: Job? = null
    private val backend = ComboBox(arrayOf("Project default") + DafnyBackend.entries.map { it.toString() })
    private val dafnyArgs = JBTextField()
    private val args = JBTextField()
    private val environment = EnvironmentVariablesTextFieldWithBrowseButton(project)

    init {
        command.addActionListener {
            args.isEnabled = !testing
            suggestEntries(source.text.trim())
        }
        source.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) = suggestEntries(source.text.trim())
        })
    }

    private fun suggestEntries(input: String) {
        lookup?.cancel()
        val tests = testing
        lookup = project.service<DafnyExecution>().scope.launch {
            delay(150)
            val text = readAction { sourceText(input) }
            val methods = text?.let { entryMethods(it) { ensureActive() } }.orEmpty()
            val names = methods.filter { it.test || !tests }.map { it.name }.distinct()
            withContext(Dispatchers.EDT) {
                val typed = entry.editor.item
                entry.model = DefaultComboBoxModel((listOf("") + names).toTypedArray())
                entry.selectedItem = typed
            }
        }
    }

    private fun sourceText(input: String): CharSequence? {
        if (!input.endsWith(".dfy")) return null
        val selected = try {
            Path.of(input)
        } catch (_: InvalidPathException) {
            return null
        }
        val path = if (selected.isAbsolute) selected else Path.of(project.basePath ?: return null).resolve(selected)
        val file = LocalFileSystem.getInstance().findFileByNioFile(path.normalize()) ?: return null
        return FileDocumentManager.getInstance().getDocument(file)?.immutableCharSequence
    }

    override fun disposeEditor() {
        lookup?.cancel()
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

@Service(Service.Level.PROJECT)
internal class DafnyExecution(val scope: CoroutineScope)
