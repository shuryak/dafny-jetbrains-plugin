package com.github.shuryak.dafny.sdk

import com.github.shuryak.dafny.DafnyOptions
import com.github.shuryak.dafny.DafnyServerControl
import com.github.shuryak.dafny.DafnySettings
import com.github.shuryak.dafny.dafnyFileIcon
import com.github.shuryak.dafny.isDafnyFile
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.AdditionalDataConfigurable
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.projectRoots.SdkAdditionalData
import com.intellij.openapi.projectRoots.SdkModel
import com.intellij.openapi.projectRoots.SdkModificator
import com.intellij.openapi.projectRoots.SdkType
import com.intellij.openapi.roots.ModuleRootEvent
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.vfs.VirtualFile
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.jdom.Element

internal class DafnySdkType : SdkType("Dafny") {
    override fun getPresentableName() = "Dafny SDK"
    override fun getIcon() = dafnyFileIcon
    override fun isRelevantForFile(project: Project, file: VirtualFile) = isDafnyFile(file.name)

    // SDK discovery runs in the platform's background SDK collector.
    @Deprecated("Use suggestHomePaths(project)")
    override fun suggestHomePath(): String? = null
    override fun suggestHomePaths(project: Project?): Collection<String> =
        DafnyInstallation.detect().map { it.home.toString() }

    private fun sdkHome(home: String) = try {
        DafnyInstallation.home(Path.of(home))
    } catch (_: InvalidPathException) {
        null
    }

    private fun installation(home: String) = sdkHome(home)?.let(DafnyInstallation::inspect)

    override fun adjustSelectedSdkHome(homePath: String) = sdkHome(homePath)?.toString() ?: homePath
    override fun isValidSdkHome(path: String) = sdkHome(path) != null
    override fun getVersionString(sdkHome: String): String? = installation(sdkHome)?.version
    override fun suggestSdkName(currentSdkName: String?, sdkHome: String) =
        installation(sdkHome)?.label ?: "Dafny"
    override fun getDownloadSdkUrl() = "https://github.com/dafny-lang/dafny/releases"
    override fun saveAdditionalData(additionalData: SdkAdditionalData, additional: Element) = Unit
    override fun createAdditionalDataConfigurable(
        model: SdkModel,
        modificator: SdkModificator,
    ): AdditionalDataConfigurable? = null
}

internal object DafnySdks {
    fun current(project: Project): Sdk? =
        ProjectRootManager.getInstance(project).projectSdk?.takeIf { it.sdkType is DafnySdkType }

    fun options(project: Project, options: DafnyOptions = project.service<DafnySettings>().state): DafnyOptions {
        val path = runReadActionBlocking {
            val home = current(project)?.homePath
            project.service<SdkSelection>().remember(home)
            home
        }
        val home = when {
            path != null -> Path.of(path)
            options.cliPath.isNotBlank() || ApplicationManager.getApplication().isDispatchThread -> return options
            else -> DafnyInstallation.automaticHome() ?: return options
        }
        return options.copy(cliPath = home.resolve(DafnyInstallation.executable).toString())
    }

    fun select(project: Project, sdk: Sdk?) {
        require(sdk == null || sdk.sdkType is DafnySdkType)
        // Preserve a Java or other project SDK when the user leaves Dafny on automatic.
        if (current(project) == sdk) return
        WriteAction.run<RuntimeException> { ProjectRootManager.getInstance(project).projectSdk = sdk }
    }

    fun register(installation: DafnyInstallation): Sdk {
        val table = ProjectJdkTable.getInstance()
        val type = SdkType.findInstance(DafnySdkType::class.java)
        val home = installation.home.invariantSeparatorsPathString
        table.getSdksOfType(type).firstOrNull { it.homePath == home }?.let { return it }
        val base = installation.label
        var name = base
        var index = 2
        while (table.findJdk(name) != null) name = "$base (${index++})"
        val sdk = table.createSdk(name, type)
        val model = sdk.sdkModificator
        model.homePath = home
        model.versionString = installation.version
        WriteAction.run<RuntimeException> {
            model.commitChanges()
            table.addJdk(sdk)
        }
        return sdk
    }
}

internal class DafnySdkListener(private val project: Project) : ModuleRootListener {
    override fun rootsChanged(event: ModuleRootEvent) {
        // Most root changes have nothing to do with Dafny. Only watch projects that use it.
        project.getServiceIfCreated(SdkSelection::class.java)?.changed()
    }
}

@Service(Service.Level.PROJECT)
internal class SdkSelection(private val project: Project, private val scope: CoroutineScope) {
    @Volatile private var home: String? = null

    fun remember(value: String?) {
        home = value
    }

    fun changed() {
        val next = DafnySdks.current(project)?.homePath
        if (home == next) return
        home = next
        scope.launch(Dispatchers.EDT) {
            if (!project.isDisposed) project.messageBus.syncPublisher(DafnyServerControl.TOPIC).restart()
        }
    }
}
