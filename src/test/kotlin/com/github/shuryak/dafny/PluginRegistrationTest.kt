package com.github.shuryak.dafny

import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Element
import java.util.Properties
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.io.path.Path
import kotlin.io.path.inputStream

/** Checks what the IDE scenarios can't notice, because their IDE has every module and loads the plugin at startup. */
class PluginRegistrationTest {
    private fun resource(path: String) = checkNotNull(javaClass.getResourceAsStream("/$path")) { "Missing $path" }
    private fun xml(path: String) = resource(path).use {
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it).documentElement
    }
    private fun Element.nodes(tag: String): List<Element> {
        val nodes = getElementsByTagName(tag)
        return List(nodes.length) { nodes.item(it) as Element }
    }
    private fun Element.classes(): List<String> {
        val attributes = listOf("implementation", "implementationClass", "instance", "class", "factoryClass", "topic")
        return nodes("*").flatMap { attributes.map(it::getAttribute) }.filter { it.startsWith("com.github.shuryak.") }
    }

    private val plugin = xml("META-INF/plugin.xml")
    private val lsp = xml("META-INF/dafny-lsp.xml")

    @Test fun releaseFitsTheMinimumIdeAndEveryLaterOne() {
        val properties = Properties().apply { Path("gradle.properties").inputStream().use { load(it) } }
        assertEquals(properties.getProperty("version"), plugin.nodes("version").single().textContent)
        val range = plugin.nodes("idea-version").single()
        assertEquals(properties.getProperty("pluginSinceBuild"), range.getAttribute("since-build"))
        assertFalse(range.hasAttribute("until-build"))
    }

    // Marketplace finds the plugin by its id and takes the public name from every upload.
    @Test fun publicIdentityStaysTheSame() {
        assertEquals("com.github.shuryak.dafny", plugin.nodes("id").single().textContent)
        assertEquals("Dafny Language", plugin.nodes("name").single().textContent)
    }

    // TextMate reads bundles only at startup. Installed on the fly, the plugin works without highlighting.
    @Test fun installationRequiresRestart() {
        assertEquals("true", plugin.getAttribute("require-restart"))
    }

    @Test fun onlyTheLanguageServerIsOptional() {
        val (optional, required) = plugin.nodes("depends").partition { it.getAttribute("optional") == "true" }
        assertEquals(setOf("com.intellij.modules.platform", "com.intellij.modules.lang", "org.jetbrains.plugins.textmate"),
            required.map { it.textContent }.toSet())
        // The test tree is a separate platform module since 2026.2.
        assertEquals(listOf("intellij.platform.smRunner"),
            plugin.nodes("dependencies").single().nodes("module").map { it.getAttribute("name") })
        assertEquals("com.intellij.modules.lsp" to "dafny-lsp.xml",
            optional.single().let { it.textContent to it.getAttribute("config-file") })
        assertEquals(emptyList<String>(), plugin.classes().filter { ".lsp." in it })
    }

    @Test fun registeredClassesAndFilesExist() {
        for (descriptor in listOf(plugin, lsp)) {
            assertTrue(descriptor.classes().isNotEmpty())
            descriptor.classes().forEach { Class.forName(it, false, javaClass.classLoader) }
            for (listener in descriptor.nodes("listener")) {
                val (topic, type) = listOf("topic", "class").map {
                    Class.forName(listener.getAttribute(it), false, javaClass.classLoader)
                }
                assertTrue("$type doesn't listen to $topic", topic.isAssignableFrom(type))
            }
        }
        val templates = plugin.nodes("internalFileTemplate").map { it.getAttribute("name") }
        assertEquals(listOf("File", "Module", "Class", "Trait", "Lemma").map { "Dafny $it" }, templates)
        templates.forEach { resource("fileTemplates/internal/$it.dfy.ft").close() }
        for (tag in listOf("additionalTextAttributes", "defaultLiveTemplates")) {
            plugin.nodes(tag).forEach { resource(it.getAttribute("file").removePrefix("/")).close() }
        }
    }

    @Test fun commandsTakeNoShortcutsFromTheIde() {
        for (descriptor in listOf(plugin, lsp)) for (tag in listOf("keyboard-shortcut", "mouse-shortcut")) {
            assertEquals(emptyList<Element>(), descriptor.nodes(tag))
        }
    }

    @Test fun iconsHaveTheRightSizeInBothThemes() {
        for (theme in listOf("", "_dark")) {
            assertEquals("16", xml("icons/dafnyFile$theme.svg").getAttribute("width"))
            assertEquals("40", xml("META-INF/pluginIcon$theme.svg").getAttribute("width"))
        }
    }
}
