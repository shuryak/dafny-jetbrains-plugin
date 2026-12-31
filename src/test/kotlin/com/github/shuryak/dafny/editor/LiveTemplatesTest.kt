package com.github.shuryak.dafny.editor

import com.github.shuryak.dafny.output
import com.github.shuryak.dafny.realDafny
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.io.path.writeText

class LiveTemplatesTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun Element.nodes(tag: String) = getElementsByTagName(tag).let { found -> List(found.length) { found.item(it) as Element } }

    /** Every template by name, with the default values filled in. */
    private val templates = checkNotNull(javaClass.getResourceAsStream("/liveTemplates/Dafny.xml")).use {
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it).documentElement
    }.nodes("template").associate { template ->
        val option = template.nodes("option").single()
        assertEquals("DAFNY" to "true", option.getAttribute("name") to option.getAttribute("value"))
        val text = template.nodes("variable").fold(template.getAttribute("value")) { text, variable ->
            val name = "\$${variable.getAttribute("name")}\$"
            assertTrue("Unused $name", name in text)
            text.replace(name, variable.getAttribute("defaultValue").removeSurrounding("\""))
        }
        assertEquals(text, 2, text.split("\$END\$").size)
        template.getAttribute("name") to text.replace("\$END\$", "").also { assertFalse(it, '$' in it) }
    }

    @Test fun templatesExpandOnlyInCode() {
        fun at(text: String) = text.indexOf('|').let { isCode(text.removeRange(it, it + 1), it) }
        assertTrue(at("method|"))
        assertTrue(at("method A() { assert| }"))
        assertTrue(at("const s := \"a\"|"))
        assertFalse(at("// a method|"))
        assertFalse(at("/* a method| */"))
        assertFalse(at("const s := \"a method| b\""))
    }

    @Test fun realDafnyAcceptsEveryTemplate() {
        val cli = realDafny()
        val source = temporary.root.toPath().resolve("templates.dfy")
        source.writeText(templates.entries.joinToString("\n") { (name, text) ->
            val code = when (name) {
                "method", "lemma", "function", "predicate", "datatype" -> text
                "forall", "exists" -> "lemma Uses() { assert $text; }"
                "while" -> "method Uses() { $text }"
                else -> "lemma Uses() { $text }"
            }
            "module Check_$name {\n$code\n}"
        })
        // Quantifiers over placeholders have no trigger, which is only a warning.
        ProcessBuilder(cli, "resolve", "--allow-warnings", source.toString()).output().success()
    }
}
