package com.github.shuryak.dafny.ide

import com.github.shuryak.dafny.DAFNY_CONFIG
import com.github.shuryak.dafny.DafnyBackend
import com.github.shuryak.dafny.execution.DafnyConfigurationType
import com.github.shuryak.dafny.execution.DafnyRunConfiguration
import com.github.shuryak.dafny.execution.DafnyRunEditor
import com.github.shuryak.dafny.execution.start
import com.github.shuryak.dafny.execution.starts
import com.github.shuryak.dafny.sdk.DafnyInstallation
import com.github.shuryak.dafny.sdk.DafnySdkType
import com.github.shuryak.dafny.sdk.DafnySdks
import com.github.shuryak.dafny.wizard.DafnyProjectGenerator
import com.github.shuryak.dafny.wizard.DafnyProjectWizard
import com.github.shuryak.dafny.wizard.openWhenReady
import com.intellij.execution.RunManager
import com.intellij.execution.configurations.ConfigurationTypeUtil
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.runners.ProgramRunner
import com.intellij.ide.fileTemplates.FileTemplateManager
import com.intellij.ide.wizard.language.LanguageGeneratorNewProjectWizard
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.projectRoots.SdkType
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.DirectoryProjectGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jdom.Element
import java.io.IOException
import java.nio.file.Path
import javax.swing.JComboBox
import javax.swing.JComponent

/** Runs [check] while a modal dialog shows [content]. */
private suspend fun Scenario.inDialog(content: JComponent, check: suspend () -> Unit) = coroutineScope {
    val dialog = object : DialogWrapper(project) {
        init { init() }
        override fun createCenterPanel() = content
    }
    // The dialog keeps this coroutine busy until it closes.
    launch(ModalityState.any().asContextElement()) {
        try {
            check()
        } finally {
            dialog.close(DialogWrapper.OK_EXIT_CODE)
        }
    }
    dialog.show()
}

/** GoLand creates projects this way. The dialog itself needs another IDE, so this drives its parts. */
private suspend fun Scenario.checkProjectGenerator() {
    val generators = ExtensionPointName<DirectoryProjectGenerator<*>>("com.intellij.directoryProjectGenerator")
    val generator = generators.extensionList.filterIsInstance<DafnyProjectGenerator>().single()
    val peer = generator.createPeer()
    val form = peer.getComponent(TextFieldWithBrowseButton()) {}
    form.descendants().filterIsInstance<JComboBox<*>>().single { DafnyBackend.GO in List(it.itemCount, it::getItemAt) }
        .selectedItem = DafnyBackend.GO
    val root = WriteAction.compute<VirtualFile, IOException> { file("run").parent.createChildDirectory(this, "created") }
    try {
        generator.generateProject(project, root, peer.settings, ModuleManager.getInstance(project).modules.first())
        await("sample of the new project") { manager.selectedEditor?.file == root.findChild("Main.dfy") }
        val config = String(checkNotNull(root.findChild(DAFNY_CONFIG)).contentsToByteArray())
        check("target = \"go\"" in config) { "Created $config" }
    } finally {
        root.findChild("Main.dfy")?.let(manager::closeFile)
        WriteAction.run<IOException> { root.delete(this) }
    }
}

// The test project contains one independently runnable subproject with a Python target.
internal suspend fun Scenario.checkProjectTools() {
    // The project wizard shows the first file this way.
    openWhenReady(project, file("Usages.dfy"))
    await("first file of a new project") {
        manager.selectedEditor?.file == file("Usages.dfy") && focus === manager.selectedTextEditor?.contentComponent
    }
    check(LanguageGeneratorNewProjectWizard.EP_NAME.extensionList.any { it is DafnyProjectWizard })
    checkProjectGenerator()
    check(SdkType.findInstance(DafnySdkType::class.java).presentableName == "Dafny SDK")
    val installation = withContext(Dispatchers.IO) {
        val cli = System.getenv("DAFNY_TEST_CLI")?.let(Path::of)?.takeIf(Path::isAbsolute)
        val home = cli?.parent ?: DafnyInstallation.automaticHome()
        checkNotNull(home?.let(DafnyInstallation::inspect)) { "A local Dafny installation is required for ideTest" }
    }
    val registered = DafnySdks.register(installation)
    check(DafnySdks.register(installation) == registered) { "Duplicate SDK registration" }
    DafnySdks.select(project, registered)
    check(DafnySdks.current(project) == registered)
    val templates = FileTemplateManager.getInstance(project)
    for (kind in listOf("File", "Module", "Class", "Trait", "Lemma")) {
        check(templates.findInternalTemplate("Dafny $kind")?.extension == "dfy") { "Missing template for $kind" }
    }
    val type = ConfigurationTypeUtil.findConfigurationType(DafnyConfigurationType::class.java)
    val runs = RunManager.getInstance(project)
    val settings = runs.createConfiguration("Example", type.configurationFactories.single())
    val run = settings.configuration as DafnyRunConfiguration
    val file = file("run/Hello.dfy")
    run.options.filePath = file.path
    run.options.mainMethod = "Main"
    run.options.programArguments = "one two"
    run.options.environment = mutableMapOf("DAFNY_DEMO" to "yes")
    run.checkConfiguration()
    val xml = Element("configuration")
    run.writeExternal(xml)
    val restored = runs.createConfiguration("Restored", type.configurationFactories.single())
        .configuration as DafnyRunConfiguration
    restored.readExternal(xml)
    check(restored.options.mainMethod == "Main" && restored.options.filePath == file.path)
    check(restored.options.programArguments == "one two" && restored.options.environment["DAFNY_DEMO"] == "yes")
    checkNotNull(ProgramRunner.getRunner(DefaultRunExecutor.EXECUTOR_ID, run))
    val form = DafnyRunEditor(project)
    try {
        form.component
        form.resetFrom(run)
        form.applyTo(restored)
        check(!restored.options.testing && restored.options.mainMethod == "Main" && restored.options.testMethod == null)
        inDialog(form.component) {
            val methods = form.component.descendants().filterIsInstance<JComboBox<*>>().single { it.isEditable }
            await("methods to choose from") { List(methods.itemCount, methods::getItemAt) == listOf("", "CheckAnswer", "Main") }
        }
        run.options.start(file.path, "CheckAnswer", true)
        form.resetFrom(run)
        form.applyTo(restored)
        check(restored.options.starts(file.path, "CheckAnswer", true) && restored.options.programArguments == "one two")
        check(restored.suggestedName() == "Hello.dfy · CheckAnswer")
        val saved = Element("configuration").also(restored::writeExternal)
        run.options.start(file.path, "Main", false)
        run.readExternal(saved)
        check(run.options.starts(file.path, "CheckAnswer", true)) { "A saved test turned into a program" }
    } finally {
        Disposer.dispose(form)
    }

    val editor = open("run/Hello.dfy")
    fun mainIcons() = editor.runIcons().filter { !it.test }
    await("Run Dafny gutter action") { mainIcons().singleOrNull()?.method == "Main" }
    val offset = editor.document.text.indexOf("Main()")
    edit { editor.document.insertString(offset, "Not") }
    await("remove obsolete Main action") { mainIcons().isEmpty() }
    edit { editor.document.deleteString(offset, offset + 3) }
    await("restore a single Main action") { mainIcons().singleOrNull()?.method == "Main" }
    repeat(2) { attempt ->
        val code = execute("Main attempt ${attempt + 1}", {
            it is DafnyRunConfiguration && it.options.filePath == file.path && it.options.mainMethod == "Main"
        }) {
            val icon = mainIcons().single()
            check(icon.isNavigateAction && icon.tooltipText == "Run Dafny 'Main'")
            perform(checkNotNull(icon.clickAction), editor)
        }
        check(code == 0) { "Dafny Main exited with $code" }
        val matching = runs.getConfigurationSettingsList(type).filter {
            val options = (it.configuration as DafnyRunConfiguration).options
            options.filePath == file.path && options.mainMethod == "Main"
        }
        check(matching.single() == runs.selectedConfiguration) { "Run must reuse the selected Main configuration" }
    }
}
