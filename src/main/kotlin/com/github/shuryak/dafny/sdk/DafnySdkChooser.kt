package com.github.shuryak.dafny.sdk

import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.util.BaseListPopupStep
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.io.IOException
import java.nio.file.Files
import javax.swing.DefaultComboBoxModel
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel

/** Shared by the new-project wizard and project settings. Only Apply changes the project SDK. */
internal class DafnySdkChooser(private val project: Project? = null) {
    private data class Entry(val sdk: Sdk?) {
        override fun toString(): String {
            val sdk = sdk ?: return "Automatic"
            val version = sdk.versionString
            return if (version.isNullOrBlank() || version in sdk.name) sdk.name else "${sdk.name} ($version)"
        }
    }

    private val choices = ComboBox<Entry>()
    val selectedSdk: Sdk? get() = choices.item?.sdk
    private val release = DafnyDistribution.current()

    val component: JComponent = JPanel(BorderLayout(JBUI.scale(4), 0)).apply {
        add(choices, BorderLayout.CENTER)
        add(JPanel(FlowLayout(FlowLayout.LEADING, JBUI.scale(4), 0)).apply {
            add(JButton("Detect").apply { addActionListener { detect() } })
            add(JButton("Add…").apply {
                toolTipText = release?.let { "Choose a Dafny SDK directory or ${it.archiveName}" }
                    ?: "Choose a Dafny SDK directory"
                addActionListener { addLocal() }
            })
            add(JButton("Download…").apply {
                isEnabled = release != null
                toolTipText = release?.archiveName ?: "No official archive for this platform. Use Add for a local SDK."
                addActionListener { if (release != null) download(release) }
            })
        }, BorderLayout.EAST)
    }

    init {
        choices.addActionListener {
            choices.toolTipText = selectedSdk?.homePath ?: "CLI override, DAFNY_HOME, PATH or local SDKs"
        }
        reset()
    }

    fun reset() {
        val sdks = ProjectJdkTable.getInstance().allJdks.filter { it.sdkType is DafnySdkType }
        choices.model = DefaultComboBoxModel((listOf(Entry(null)) + sdks.map(::Entry)).toTypedArray())
        choices.selectedItem = Entry(if (project == null) sdks.firstOrNull() else DafnySdks.current(project))
    }

    fun isModified() = project != null && selectedSdk != DafnySdks.current(project)

    fun applyTo(project: Project) = DafnySdks.select(project, selectedSdk)

    private fun detect() {
        val found = background("Detect Dafny SDKs") { DafnyInstallation.detect() } ?: return
        if (found.isEmpty()) {
            Messages.showInfoMessage(component, "No Dafny installation found. Choose Add or Download.", "Dafny SDK")
            return
        }
        val step = object : BaseListPopupStep<DafnyInstallation>("Select a local Dafny SDK", found) {
            override fun getTextFor(value: DafnyInstallation) = "${value.label} — ${value.home}"
            override fun onChosen(selectedValue: DafnyInstallation, finalChoice: Boolean) =
                doFinalStep { use(selectedValue) }
        }
        JBPopupFactory.getInstance().createListPopup(step).showUnderneathOf(component)
    }

    private fun addLocal() {
        val descriptor = FileChooserDescriptorFactory.singleFileOrDir()
            .withTitle("Choose Dafny SDK Directory, Executable or ZIP")
        val path = FileChooser.chooseFile(descriptor, component, project, null)?.toNioPath() ?: return
        val installation = background("Check Dafny SDK") { checkCanceled ->
            val name = path.fileName?.toString().orEmpty()
            val isFile = Files.isRegularFile(path)
            if (isFile && name.endsWith(".zip", true)) {
                val official = release ?: throw IOException("No official archive for this platform.")
                official.install(path, checkCanceled = checkCanceled)
            } else {
                val home = if (isFile && name.equals(DafnyInstallation.executable, true)) path.parent else path
                DafnyInstallation.inspect(home)
                    ?: throw IOException("Choose a directory containing ${DafnyInstallation.executable}.")
            }
        }
        if (installation != null) use(installation)
    }

    private fun download(release: DafnyDistribution) {
        val answer = Messages.showYesNoDialog(
            project, "Install ${release.archiveName} from github.com/dafny-lang/dafny " +
                "with its bundled Z3 solver?\n\n${release.destination}",
            "Download Dafny SDK", "Install", "Cancel", Messages.getQuestionIcon()
        )
        if (answer != Messages.YES) return
        val installation = background("Install Dafny ${DafnyDistribution.VERSION} and Z3") { checkCanceled ->
            release.install(checkCanceled = checkCanceled)
        }
        if (installation != null) use(installation)
    }

    private fun use(installation: DafnyInstallation) {
        val sdk = DafnySdks.register(installation)
        reset()
        choices.selectedItem = Entry(sdk)
    }

    private fun <T> background(title: String, action: (() -> Unit) -> T): T? = try {
        runWithModalProgressBlocking(ModalTaskOwner.component(component), title) {
            withContext(Dispatchers.IO) { action { ensureActive() } }
        }
    } catch (error: IOException) {
        Messages.showErrorDialog(component, error.message ?: "Unable to prepare the Dafny SDK.", "Dafny SDK")
        null
    }
}
