package com.github.shuryak.dafny.execution

import com.github.shuryak.dafny.DAFNY_CONFIG
import com.github.shuryak.dafny.DafnyBackend
import com.github.shuryak.dafny.DafnyCommand
import com.github.shuryak.dafny.DafnyOptions
import com.github.shuryak.dafny.command
import com.github.shuryak.dafny.dafnyFileIcon
import com.github.shuryak.dafny.dafnyInput
import com.intellij.execution.ExecutionException
import com.intellij.execution.Executor
import com.intellij.execution.configurations.*
import com.intellij.execution.configurations.GeneralCommandLine.ParentEnvironmentType
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.util.execution.ParametersListUtil
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

internal class DafnyConfigurationType : ConfigurationType {
    private val factory = object : ConfigurationFactory(this) {
        override fun getId() = "DafnyRunConfiguration"
        override fun getOptionsClass() = DafnyRunOptions::class.java
        override fun createTemplateConfiguration(project: Project) =
            DafnyRunConfiguration(project, this, "Dafny")
    }

    override fun getId() = "DafnyRunConfiguration"
    override fun getDisplayName() = "Dafny"
    override fun getConfigurationTypeDescription() = "Run a Dafny file or project"
    override fun getIcon() = dafnyFileIcon
    override fun getConfigurationFactories() = arrayOf<ConfigurationFactory>(factory)
}

internal class DafnyRunOptions : LocatableRunConfigurationOptions() {
    var filePath by string()
    var mainMethod by string()
    /** Runs `dafny test` instead of the program. Without a [testMethod] it runs every test. */
    var testing by property(false)
    var testMethod by string()
    var target by string()
    var dafnyArguments by string()
    var programArguments by string()
    var workingDirectory by string()
    var environment by map<String, String>()
    var inheritEnvironment by property(true)
}

internal fun DafnyRunOptions.start(path: String, method: String?, test: Boolean) {
    filePath = path
    testing = test
    if (test) testMethod = method else mainMethod = method
}

internal fun DafnyRunOptions.starts(path: String, method: String?, test: Boolean) =
    filePath == path && testing == test && (if (test) testMethod else mainMethod).orEmpty() == method.orEmpty()

internal class DafnyRunConfiguration(project: Project, factory: ConfigurationFactory, name: String) :
    LocatableConfigurationBase<DafnyRunOptions>(project, factory, name) {
    public override fun getOptions() = super.getOptions() as DafnyRunOptions
    override fun getConfigurationEditor() = DafnyRunEditor(project)

    override fun suggestedName(): String? {
        val file = options.filePath?.substringAfterLast('/')?.substringAfterLast('\\') ?: return null
        if (options.testing) return options.testMethod?.takeIf { it.isNotBlank() }?.let { "$file · $it" } ?: "Tests in $file"
        val main = options.mainMethod?.takeIf { it.isNotBlank() } ?: return file
        return "$file · $main"
    }

    override fun checkConfiguration() {
        val input = options.filePath.orEmpty()
        if (input.isBlank()) throw RuntimeConfigurationError("Choose a Dafny file or dfyconfig.toml")
        try {
            val fileName = Path.of(input).fileName?.toString()
            if (fileName != DAFNY_CONFIG && fileName?.endsWith(".dfy") != true) {
                throw RuntimeConfigurationError("Choose a .dfy file or dfyconfig.toml")
            }
            Path.of(options.workingDirectory.orEmpty())
        } catch (error: InvalidPathException) {
            throw RuntimeConfigurationError(error.message.orEmpty())
        }
        if (!options.target.isNullOrEmpty() && DafnyBackend.entries.none { it.id == options.target }) {
            throw RuntimeConfigurationError("Unknown target: ${options.target}")
        }
    }

    override fun getState(executor: Executor, environment: ExecutionEnvironment): RunProfileState {
        val snapshot = DafnyRunOptions().apply { copyFrom(this@DafnyRunConfiguration.options) }
        val root = project.basePath?.let(Path::of)
        val command = { toolchain: DafnyOptions -> snapshot.commandLine(toolchain, root) }
        if (!snapshot.testing) return DafnyCommandLineState(environment, command)
        val source = { LocalFileSystem.getInstance().findFileByNioFile(resolvePath(snapshot.filePath.orEmpty(), root)) }
        return ResultsRunState(environment, DafnyCommand.TEST, source, command)
    }
}

internal fun DafnyRunOptions.commandLine(toolchain: DafnyOptions, root: Path?): GeneralCommandLine {
    val source = resolvePath(filePath.orEmpty(), root)
    if (!Files.isRegularFile(source)) throw ExecutionException("Dafny input file not found: $source")
    val input = dafnyInput(source, root)
    val directory = workingDirectory?.takeIf { it.isNotBlank() }?.let { resolvePath(it, root) } ?: root ?: input.parent
    if (!Files.isDirectory(directory)) throw ExecutionException("Working directory not found: $directory")

    val flags = toolchain.dafnyRunArguments.lines().filter(String::isNotBlank).toMutableList()
    flags += ParametersListUtil.parse(dafnyArguments.orEmpty())
    if ("--" in flags) throw ExecutionException("Use Program arguments for values after --")
    flags.override(target, "--target", "-t")
    if (testing) flags.override(testMethod?.takeIf { it.isNotBlank() }?.let(::exactly), "--methods-to-test")
    else flags.override(mainMethod, "--main-method")
    val options = toolchain.copy(dafnyRunArguments = flags.joinToString("\n"))
    // `dafny test` has no program arguments.
    val arguments = if (testing) emptyList() else ParametersListUtil.parse(programArguments.orEmpty())
    val parent = if (inheritEnvironment) ParentEnvironmentType.CONSOLE else ParentEnvironmentType.NONE
    return GeneralCommandLine(options.command(if (testing) DafnyCommand.TEST else DafnyCommand.RUN, input.toString()))
        .apply { if (arguments.isNotEmpty()) withParameters("--").withParameters(arguments) }
        .withCharset(Charsets.UTF_8)
        .withWorkingDirectory(directory)
        .withEnvironment(environment)
        .withParentEnvironmentType(parent)
}

/** Dafny selects tests by a regular expression. A name can contain `.` and `?`. */
internal fun exactly(name: String) = "^" + name.replace(".", "\\.").replace("?", "\\?") + "$"

private fun resolvePath(value: String, root: Path?): Path {
    val path = Path.of(value)
    if (path.isAbsolute) return path.normalize()
    return root?.resolve(path)?.normalize() ?: throw ExecutionException("Specify an absolute path for $value")
}

// Dedicated fields override project defaults in either --option:value or --option value form.
private fun MutableList<String>.override(value: String?, vararg keys: String) {
    if (value.isNullOrBlank()) return
    var skipValue = false
    removeIf { flag ->
        if (skipValue) {
            skipValue = false
            true
        } else {
            skipValue = flag in keys
            flag.substringBefore(':').substringBefore('=') in keys
        }
    }
    add("${keys.first()}:$value")
}
