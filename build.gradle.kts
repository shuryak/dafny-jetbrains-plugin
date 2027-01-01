import java.nio.file.Files
import java.time.Duration
import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.models.ProductRelease
import org.jetbrains.intellij.platform.gradle.tasks.PrepareSandboxTask
import org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask.FailureLevel

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.intellij.platform")
}

kotlin {
    jvmToolchain(25)
    // Inherit SDK interface defaults instead of emitting bridges to their entire API.
    compilerOptions.jvmDefault.set(org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode.NO_COMPATIBILITY)
}

val platformLocalPath = providers.gradleProperty("platformLocalPath")

dependencies {
    testImplementation("junit:junit:4.13.2")
    intellijPlatform {
        if (platformLocalPath.isPresent) {
            local(platformLocalPath)
        } else {
            intellijIdea(providers.gradleProperty("platformVersion"))
        }
        bundledPlugin("org.jetbrains.plugins.textmate")
        bundledModule("intellij.platform.lsp")
        bundledModule("intellij.platform.testRunner")
        bundledModule("intellij.platform.smRunner")
    }
}

intellijPlatform {
    instrumentCode = !platformLocalPath.isPresent
    buildSearchableOptions = false
    pluginConfiguration {
        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
            untilBuild = provider { null }
        }
        // The release workflow passes the file with its notes. Other builds have nothing to announce.
        val notes = providers.gradleProperty("releaseNotes").map(layout.projectDirectory::file)
        changeNotes = providers.fileContents(notes).asText.map { text ->
            val items = text.lines().filter(String::isNotBlank).map {
                it.removePrefix("- ").replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            }
            items.joinToString("\n", "<ul>\n", "\n</ul>") { "<li>$it</li>" }
        }
    }
    pluginVerification {
        failureLevel = listOf(
            FailureLevel.COMPATIBILITY_PROBLEMS,
            FailureLevel.INTERNAL_API_USAGES,
            FailureLevel.EXPERIMENTAL_API_USAGES,
            FailureLevel.OVERRIDE_ONLY_API_USAGES,
            FailureLevel.NON_EXTENDABLE_API_USAGES,
            FailureLevel.INVALID_PLUGIN,
            FailureLevel.MISSING_DEPENDENCIES,
        )
        providers.gradleProperty("verifierCli").orNull?.let { cliPath.set(file(it)) }
        ides {
            current()
            if (!platformLocalPath.isPresent) {
                latest {
                    types = listOf(IntelliJPlatformType.IntellijIdea, IntelliJPlatformType.GoLand)
                    channels = listOf(ProductRelease.Channel.RELEASE)
                    sinceBuild = "263"
                }
            }
        }
    }
}

tasks.verifyPlugin {
    // 2026.2 still requires this override, and 2026.3 already schedules it for removal.
    val accepted = "SdkType.suggestHomePath()"
    val reports = verificationReportsDirectory
    doLast {
        val removals = reports.get().asFile.walk().filter { it.name == "deprecated-usages.txt" }
            .flatMap { it.readLines() }.filter { "will be removed" in it && accepted !in it }.toSet()
        check(removals.isEmpty()) { "API scheduled for removal:\n${removals.joinToString("\n")}" }
    }
}

tasks.withType<PrepareSandboxTask>().configureEach {
    from("src/main/textmate") { into("${rootProject.name}/textmate") }
}

tasks.runIde {
    composeHotReloadAgentConfiguration.setFrom(emptyList<File>())
}

tasks.test {
    // Most of the time goes to waiting for Dafny.
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1)
    systemProperty("java.awt.headless", "true")
    inputs.file("gradle.properties")
    inputs.dir("examples")
    inputs.dir("src/main/textmate")
    val cli = providers.environmentVariable("DAFNY_TEST_CLI")
    inputs.property("dafnyCli", cli.orElse(""))
    // The executable or solver at the same path can change between invocations.
    val archive = providers.environmentVariable("DAFNY_TEST_ARCHIVE")
    inputs.property("dafnyArchive", archive.orElse(""))
    if (cli.isPresent || archive.isPresent) {
        outputs.upToDateWhen { false }
        outputs.doNotCacheIf("Runs an external Dafny toolchain") { true }
    }
}

val ideTestPlugin = tasks.register<Jar>("ideTestPlugin") {
    archiveFileName = "ide-tests.jar"
    destinationDirectory = layout.buildDirectory.dir("ideTest")
    from(sourceSets.test.get().output.classesDirs) { include("**/dafny/ide/**") }
    from("src/ideTest/META-INF") { into("META-INF") }
}

val fixture = layout.buildDirectory.dir("ideTest/fixture")
val prepareFixture = tasks.register<Sync>("prepareFixture") {
    into(fixture)
    from("src/ideTest/fixture") { exclude("modules.xml") }
    from("src/ideTest/fixture/modules.xml") { into(".idea") }
    from("examples/Absolute.dfy", "examples/Usages.dfy", "examples/Contracts.dfy")
    from("examples/Absolute.dfy") { rename { "Interface.dfyi" } }
    from("examples/Absolute.dfy") { rename { "Manual.dfy" } }
    from("examples/Hello.dfy") { into("run") }
    outputs.upToDateWhen { false }
}

intellijPlatformTesting.runIde.register("ideTest") {
    sandboxDirectory = layout.buildDirectory.dir("ideTest/sandbox")
    prepareSandboxTask {
        from(ideTestPlugin) { into("ide-tests/lib") }
    }
    task {
        dependsOn(prepareFixture)
        composeHotReloadAgentConfiguration.setFrom(emptyList<File>())
        val root = fixture.get().asFile.canonicalFile
        args(root.path)
        systemProperty("dafny.test.project", root.path)
        for ((option, property) in mapOf("ideScenario" to "scenario", "ideRepeat" to "repeat", "ideShots" to "shots")) {
            providers.gradleProperty(option).orNull?.let { systemProperty("dafny.test.$property", it) }
        }
        systemProperty("idea.is.internal", "false")
        systemProperty("idea.log.debug.categories", "com.github.shuryak.dafny")
        // Only this disposable IDE skips the trust prompt, which nobody can answer in CI.
        systemProperty("idea.trust.all.projects", "true")
        systemProperty("ide.experimental.ui.onboarding", "false")
        systemProperty("jb.privacy.policy.text", "<!--999.999-->")
        systemProperty("jb.consents.confirmation.enabled", "false")
        timeout = Duration.ofMinutes(10)
        val passed = root.parentFile.resolve("passed")
        val failed = root.parentFile.resolve("failed.txt")
        doFirst {
            Files.deleteIfExists(passed.toPath())
            Files.deleteIfExists(failed.toPath())
        }
        doLast {
            check(passed.isFile && passed.readText() == "OK" && !failed.exists()) {
                if (failed.isFile) failed.readText() else "IDE exited before the Dafny scenarios finished"
            }
        }
    }
}
