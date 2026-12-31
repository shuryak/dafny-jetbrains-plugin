package com.github.shuryak.dafny

import com.github.shuryak.dafny.sdk.DafnySdkChooser
import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.options.BoundConfigurable
import com.intellij.openapi.project.Project
import com.intellij.util.messages.Topic
import com.intellij.ui.dsl.builder.*

internal interface DafnyServerControl {
    fun restart()

    companion object {
        val TOPIC = Topic(DafnyServerControl::class.java, Topic.BroadcastDirection.NONE)
    }
}

@Service(Service.Level.PROJECT)
@State(name = "ShuryakDafny", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
internal class DafnySettings : SerializablePersistentStateComponent<DafnyOptions>(DafnyOptions()) {
    fun replace(options: DafnyOptions) {
        updateState { options }
    }
}

internal class DafnyConfigurable(private val project: Project) : BoundConfigurable("Dafny") {
    private val settings get() = project.service<DafnySettings>()
    private var options = settings.state
    private var chooser: DafnySdkChooser? = null

    override fun createPanel() = panel {
        val sdk = DafnySdkChooser(project).also { chooser = it }
        group("Toolchain") {
            row("Project SDK") {
                cell(sdk.component).align(AlignX.FILL)
                    .comment(
                        "Selecting a Dafny SDK replaces the IDE project SDK. " +
                            "For mixed projects, keep Automatic and set a fallback path."
                    )
            }
            row("Fallback executable or DLL") {
                textField().align(AlignX.FILL)
                    .bindText({ options.cliPath }, { options = options.copy(cliPath = it) })
                    .comment("Used when no Dafny SDK is selected. Leave blank to detect Dafny automatically.")
            }
            row(".NET executable") {
                textField().align(AlignX.FILL)
                    .bindText({ options.dotnetExecutablePath }, { options = options.copy(dotnetExecutablePath = it) })
                    .comment("Only used for a DLL. Defaults to dotnet from PATH.")
            }
        }
        group("Build and execution") {
            row("Build output directory") {
                textField().align(AlignX.FILL)
                    .bindText({ options.compilerOutputDir }, { options = options.copy(compilerOutputDir = it) })
                    .comment("Absolute path or relative to the project root.")
            }
            row("Build, run and test arguments") {
                textArea().rows(2).align(AlignX.FILL)
                    .bindText({ options.dafnyRunArguments }, { options = options.copy(dafnyRunArguments = it) })
                    .comment("One argument per line, for example --target:py. Run and Test skip verification.")
            }
        }
        group("Language server") {
            row("Verify automatically") {
                comboBox(VerifyOn.entries).bindItem(
                    { options.automaticVerification },
                    { options = options.copy(automaticVerification = requireNotNull(it)) }
                )
            }
            row("Time limit in seconds") {
                intTextField(0..Int.MAX_VALUE).bindIntText(
                    { options.verificationTimeLimit }, { options = options.copy(verificationTimeLimit = it) }
                ).comment("0 means unlimited.")
            }
            row("Virtual cores") {
                intTextField(0..Int.MAX_VALUE).bindIntText(
                    { options.verificationVirtualCores }, { options = options.copy(verificationVirtualCores = it) }
                ).comment("0 chooses automatically.")
            }
            row("Caching") {
                comboBox(Caching.entries).bindItem(
                    { options.verificationCachingPolicy },
                    { options = options.copy(verificationCachingPolicy = requireNotNull(it)) }
                )
            }
            row {
                checkBox("Warn about unused and contradictory parts of proofs").bindSelected(
                    { options.analyzeProofs }, { options = options.copy(analyzeProofs = it) }
                ).comment("Applies to Verify commands too. Needs Dafny 4.10 or later and can slow verification down.")
            }
            row {
                checkBox("Mark ghost statements in italics").bindSelected(
                    { options.markGhostStatements }, { options = options.copy(markGhostStatements = it) }
                )
            }
            row {
                checkBox("Show a verification stripe in the gutter").bindSelected(
                    { options.displayVerificationStripe }, { options = options.copy(displayVerificationStripe = it) }
                )
            }
            row {
                checkBox("Show verification icons next to declarations").bindSelected(
                    { options.displayGutterStatus }, { options = options.copy(displayGutterStatus = it) }
                )
            }
        }
        row("Server arguments") {
            textArea().rows(3).align(AlignX.FILL)
                .bindText({ options.dafnyServerArguments }, { options = options.copy(dafnyServerArguments = it) })
                .comment("One argument per line. Changes restart the language server.")
        }
    }

    override fun isModified() = super.isModified() || chooser?.isModified() == true

    override fun apply() {
        super.apply()
        val sdkChanged = chooser?.isModified() == true
        if (sdkChanged) chooser?.applyTo(project)
        val previous = settings.state
        if (previous == options) return
        settings.replace(options)
        val restart = previous.serverCommand() != options.serverCommand() ||
            previous.displayGutterStatus != options.displayGutterStatus
        if (restart && !sdkChanged) {
            project.messageBus.syncPublisher(DafnyServerControl.TOPIC).restart()
        }
    }

    override fun reset() {
        options = settings.state
        chooser?.reset()
        super.reset()
    }

    override fun disposeUIResources() {
        chooser = null
        super.disposeUIResources()
    }
}
