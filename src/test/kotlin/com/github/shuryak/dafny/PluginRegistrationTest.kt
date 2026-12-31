package com.github.shuryak.dafny

import com.github.shuryak.dafny.editor.DafnyBundleProvider
import com.github.shuryak.dafny.editor.DafnyColorPage
import com.github.shuryak.dafny.editor.DafnyCompletion
import com.github.shuryak.dafny.editor.DafnyFieldAnnotator
import com.github.shuryak.dafny.editor.DafnyFileIconProvider
import com.github.shuryak.dafny.editor.DafnyTemplateContext
import com.github.shuryak.dafny.editor.ProjectOptionCharFilter
import com.github.shuryak.dafny.editor.ProjectOptionCompletion
import com.github.shuryak.dafny.execution.AnalyzeDafnyAction
import com.github.shuryak.dafny.execution.AuditDafnyAction
import com.github.shuryak.dafny.execution.BuildDafnyAction
import com.github.shuryak.dafny.execution.CustomBuildDafnyAction
import com.github.shuryak.dafny.execution.DafnyConfigurationProducer
import com.github.shuryak.dafny.execution.DafnyConfigurationType
import com.github.shuryak.dafny.execution.MeasureDafnyAction
import com.github.shuryak.dafny.execution.RunAnnotator
import com.github.shuryak.dafny.execution.RunDafnyAction
import com.github.shuryak.dafny.execution.TestDafnyAction
import com.github.shuryak.dafny.execution.VerifyDafnyAction
import com.github.shuryak.dafny.execution.VerifyDafnyProjectAction
import com.github.shuryak.dafny.lsp.CopyCounterexampleAction
import com.github.shuryak.dafny.lsp.DafnyLspProvider
import com.github.shuryak.dafny.lsp.DafnyProjectBanner
import com.github.shuryak.dafny.lsp.DafnyResultsFactory
import com.github.shuryak.dafny.lsp.DafnyServerBanner
import com.github.shuryak.dafny.lsp.DafnyServerController
import com.github.shuryak.dafny.lsp.RESULTS_WINDOW
import com.github.shuryak.dafny.lsp.RestartDafnyServerAction
import com.github.shuryak.dafny.lsp.ShowCounterexampleAction
import com.github.shuryak.dafny.lsp.VerifyDeclarationAction
import com.github.shuryak.dafny.sdk.DafnySdkListener
import com.github.shuryak.dafny.sdk.DafnySdkType
import com.github.shuryak.dafny.settings.DafnyConfigurable
import com.github.shuryak.dafny.settings.DafnyManageSdkAction
import com.github.shuryak.dafny.wizard.DafnyProjectFileAction
import com.github.shuryak.dafny.wizard.DafnyProjectWizard
import com.github.shuryak.dafny.wizard.NewDafnyFileAction
import com.intellij.openapi.roots.ModuleRootListener
import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Element
import java.util.Properties
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.io.path.Path
import kotlin.io.path.inputStream

class PluginRegistrationTest {
    private fun resource(path: String) = checkNotNull(javaClass.getResourceAsStream("/$path")) { "Missing $path" }
    private fun xml(path: String) = resource(path).use {
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it).documentElement
    }
    private fun Element.nodes(tag: String): List<Element> {
        val nodes = getElementsByTagName(tag)
        return List(nodes.length) { nodes.item(it) as Element }
    }

    private val plugin = xml("META-INF/plugin.xml")
    private val lsp = xml("META-INF/dafny-lsp.xml")

    @Test fun processedDescriptorMatchesReleaseAndMinimumSdk() {
        val properties = Properties().apply { Path("gradle.properties").inputStream().use { load(it) } }
        assertEquals("com.github.shuryak.dafny", plugin.nodes("id").single().textContent)
        assertEquals("Dafny Language", plugin.nodes("name").single().textContent)
        assertEquals(properties.getProperty("version"), plugin.nodes("version").single().textContent)
        val range = plugin.nodes("idea-version").single()
        assertEquals("262.10968.63", range.getAttribute("since-build"))
        assertFalse(range.hasAttribute("until-build"))
    }

    // TextMate reads bundles only at startup. Installed on the fly, the plugin works without highlighting.
    @Test fun installationRequiresRestart() {
        assertEquals("true", plugin.getAttribute("require-restart"))
    }

    @Test fun languageServicesAreOptionalAndTextMateIsRequired() {
        val dependencies = plugin.nodes("depends")
        assertEquals(setOf("com.intellij.modules.platform", "com.intellij.modules.lang",
            "org.jetbrains.plugins.textmate"),
            dependencies.filterNot { it.getAttribute("optional") == "true" }.map { it.textContent }.toSet())
        // The test tree is a separate platform module since 2026.2.
        assertEquals(listOf("intellij.platform.smRunner"),
            plugin.nodes("dependencies").single().nodes("module").map { it.getAttribute("name") })
        val optional = dependencies.single { it.getAttribute("optional") == "true" }
        assertEquals("com.intellij.modules.lsp", optional.textContent)
        assertEquals("dafny-lsp.xml", optional.getAttribute("config-file"))
        assertEquals(DafnyLspProvider::class.java.name,
            lsp.nodes("platform.lsp.integrationProvider").single().getAttribute("implementation"))
        val window = lsp.nodes("toolWindow").single()
        assertEquals(RESULTS_WINDOW, window.getAttribute("id"))
        assertEquals("bottom", window.getAttribute("anchor"))
        assertEquals(DafnyResultsFactory::class.java.name, window.getAttribute("factoryClass"))
        assertTrue(plugin.nodes("platform.lsp.integrationProvider").isEmpty())
        assertTrue(plugin.nodes("toolWindow").isEmpty())
        assertEquals(listOf(DafnyProjectBanner::class.java.name, DafnyServerBanner::class.java.name),
            lsp.nodes("editorNotificationProvider").map { it.getAttribute("implementation") })
    }

    @Test fun projectScopedListenersUseTheMatchingBus() {
        for ((xml, topic, listener) in listOf(
            Triple(plugin, ModuleRootListener::class.java, DafnySdkListener::class.java),
            Triple(lsp, DafnyServerControl::class.java, DafnyServerController::class.java),
        )) {
            assertTrue(xml.nodes("applicationListeners").isEmpty())
            val entry = xml.nodes("projectListeners").single().nodes("listener").single()
            assertEquals(topic.name, entry.getAttribute("topic"))
            assertEquals(listener.name, entry.getAttribute("class"))
            assertTrue(topic.isAssignableFrom(listener))
        }
    }

    @Test fun nativeExtensionsAndTextMateUsePublicRegistrationPoints() {
        val extensions = plugin.nodes("extensions").single()
        assertEquals("com.intellij", extensions.getAttribute("defaultExtensionNs"))
        for ((point, type) in mapOf(
            "sdkType" to DafnySdkType::class.java,
            "newProjectWizard.languageGenerator" to DafnyProjectWizard::class.java,
            "configurationType" to DafnyConfigurationType::class.java,
            "runConfigurationProducer" to DafnyConfigurationProducer::class.java,
            "fileIconProvider" to DafnyFileIconProvider::class.java,
            "colorSettingsPage" to DafnyColorPage::class.java,
            "textmate.bundleProvider" to DafnyBundleProvider::class.java,
        )) assertEquals(point, type.name, extensions.nodes(point).single().getAttribute("implementation"))
        assertEquals(listOf(DafnyFieldAnnotator::class.java, RunAnnotator::class.java).map { "textmate" to it.name },
            extensions.nodes("annotator").map { it.getAttribute("language") to it.getAttribute("implementationClass") })
        // IDEs without a TOML plugin give dfyconfig.toml some other language.
        assertEquals(mapOf("textmate" to DafnyCompletion::class.java.name, "any" to ProjectOptionCompletion::class.java.name),
            extensions.nodes("completion.contributor")
                .associate { it.getAttribute("language") to it.getAttribute("implementationClass") })
        assertEquals(ProjectOptionCharFilter::class.java.name,
            extensions.nodes("lookup.charFilter").single().getAttribute("implementation"))
        val schemes = extensions.nodes("additionalTextAttributes")
        assertEquals(setOf("Default", "Darcula"), schemes.map { it.getAttribute("scheme") }.toSet())
        schemes.forEach { resource(it.getAttribute("file")).close() }
        assertEquals("/liveTemplates/Dafny.xml", extensions.nodes("defaultLiveTemplates").single().getAttribute("file"))
        val context = extensions.nodes("liveTemplateContext").single()
        assertEquals("DAFNY", context.getAttribute("contextId"))
        assertEquals(DafnyTemplateContext::class.java.name, context.getAttribute("implementation"))
        assertEquals(DafnyConfigurable::class.java.name,
            extensions.nodes("projectConfigurable").single().getAttribute("instance"))
        assertTrue(extensions.nodes("programRunner").isEmpty())
        assertTrue(lsp.nodes("psi.implicitReferenceProvider").isEmpty())
        assertTrue(lsp.nodes("searcher").isEmpty())
    }

    @Test fun editorAndToolsMenusExposeTheSameCommandsWithoutOverridingShortcuts() {
        val group = plugin.nodes("group").single { it.getAttribute("id") == "Dafny.Menu" }
        assertEquals(setOf("EditorPopupMenu", "ToolsMenu"),
            group.nodes("add-to-group").map { it.getAttribute("group-id") }.toSet())
        val expected = mapOf(
            "Verify" to VerifyDafnyAction::class.java, "VerifyProject" to VerifyDafnyProjectAction::class.java,
            "Analyze" to AnalyzeDafnyAction::class.java, "Measure" to MeasureDafnyAction::class.java,
            "Build" to BuildDafnyAction::class.java, "BuildCustom" to CustomBuildDafnyAction::class.java,
            "Run" to RunDafnyAction::class.java, "Test" to TestDafnyAction::class.java,
            "Audit" to AuditDafnyAction::class.java,
            "ProjectFile" to DafnyProjectFileAction::class.java, "ManageSdk" to DafnyManageSdkAction::class.java,
        )
        val actions = group.nodes("action")
        assertEquals(expected.keys.map { "Dafny.$it" }, actions.map { it.getAttribute("id") })
        actions.zip(expected.values).forEach { (node, type) -> assertEquals(type.name, node.getAttribute("class")) }
        // These commands need a running language server.
        val live = mapOf(
            "VerifyDeclaration" to VerifyDeclarationAction::class.java,
            "Counterexample" to ShowCounterexampleAction::class.java,
            "CopyCounterexample" to CopyCounterexampleAction::class.java,
            "RestartServer" to RestartDafnyServerAction::class.java,
        )
        assertEquals(live.map { (id, type) -> "Dafny.$id" to type.name },
            lsp.nodes("action").map { it.getAttribute("id") to it.getAttribute("class") })
        for (action in lsp.nodes("action")) {
            assertEquals("Dafny.Menu", action.nodes("add-to-group").single().getAttribute("group-id"))
        }
        for (descriptor in listOf(plugin, lsp)) {
            assertTrue(descriptor.nodes("keyboard-shortcut").isEmpty())
            assertTrue(descriptor.nodes("mouse-shortcut").isEmpty())
        }
    }

    @Test fun newFileMenuAndTemplateNamesMatchPackagedResources() {
        val action = plugin.nodes("action").single { it.getAttribute("id") == "Dafny.NewFile" }
        assertEquals(NewDafnyFileAction::class.java.name, action.getAttribute("class"))
        assertEquals("NewGroup", action.nodes("add-to-group").single().getAttribute("group-id"))
        val templates = plugin.nodes("internalFileTemplate").map { it.getAttribute("name") }
        assertEquals(listOf("File", "Module", "Class", "Trait", "Lemma").map { "Dafny $it" }, templates)
        templates.forEach { resource("fileTemplates/internal/$it.dfy.ft").close() }
    }

    @Test fun fileAndPluginIconsHaveTheRightSizeAndThemeVariants() {
        for (suffix in listOf("", "_dark")) {
            val small = xml("icons/dafnyFile$suffix.svg")
            val large = xml("META-INF/pluginIcon$suffix.svg")
            assertEquals("16", small.getAttribute("width"))
            assertEquals("40", large.getAttribute("width"))
            assertEquals("40", large.getAttribute("height"))
            val frame = small.nodes("rect").single()
            assertEquals("11", frame.getAttribute("width"))
            assertEquals(if (suffix.isEmpty()) "#3574F0" else "#548AF7", frame.getAttribute("stroke"))
            assertEquals("1.23", small.nodes("path").last().getAttribute("stroke-width"))
            // Both themes show the same artwork.
            val light = xml("META-INF/pluginIcon.svg")
            assertEquals(light.nodes("path").map { it.getAttribute("d") }, large.nodes("path").map { it.getAttribute("d") })
        }
    }
}
