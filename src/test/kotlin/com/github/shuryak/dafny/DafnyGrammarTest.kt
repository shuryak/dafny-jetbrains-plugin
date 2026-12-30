package com.github.shuryak.dafny

import com.intellij.textmate.joni.JoniRegexFactory
import java.nio.file.Path
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import org.jetbrains.plugins.textmate.bundles.TextMateFileNameMatcher.Extension
import org.jetbrains.plugins.textmate.bundles.TextMateNioResourceReader
import org.jetbrains.plugins.textmate.bundles.readVSCBundle
import org.jetbrains.plugins.textmate.language.TextMateConcurrentMapInterner
import org.jetbrains.plugins.textmate.language.syntax.TextMateSyntaxTableBuilder
import org.jetbrains.plugins.textmate.language.syntax.lexer.TextMateLexerCore
import org.jetbrains.plugins.textmate.language.syntax.lexer.TextMateSyntaxMatcherImpl
import org.jetbrains.plugins.textmate.language.syntax.selector.TextMateSelectorWeigherImpl
import org.jetbrains.plugins.textmate.plist.XmlPlistReader
import org.jetbrains.plugins.textmate.regex.DefaultRegexProvider
import org.junit.Assert.*
import org.junit.Test

class DafnyGrammarTest {
    private fun tokenize(text: String): List<Pair<String, String>> {
        val plist = XmlPlistReader().read(Path.of("src/main/textmate/syntaxes/Dafny.tmLanguage").readBytes())
        val builder = TextMateSyntaxTableBuilder(TextMateConcurrentMapInterner())
        val root = requireNotNull(builder.addSyntax(plist))
        val language = requireNotNull(builder.build().getLanguageDescriptor(root))
        val matcher = TextMateSyntaxMatcherImpl(DefaultRegexProvider(JoniRegexFactory()), TextMateSelectorWeigherImpl())
        val lexer = TextMateLexerCore(language, matcher, 20_000, false)
        lexer.init(text, 0)
        return buildList {
            while (lexer.getCurrentOffset() < text.length) {
                val previous = lexer.getCurrentOffset()
                for (token in lexer.advanceLine(null)) {
                    add(text.substring(token.startOffset, token.endOffset) to token.scope.scopeName.toString())
                }
                check(lexer.getCurrentOffset() > previous)
            }
        }
    }

    @Test fun contractsKeepOperatorsFieldsAndCallsDistinct() {
        val source = Path.of("examples/Contracts.dfy").readText()
        val tokens = tokenize(source.substringAfter("returns (feed: bool, matched: bool)"))
        fun names(scope: String) = tokens.filter { it.second == "$scope.dafny" }.map { it.first }.toSet()
        assertEquals(setOf("<==>", "==>"), names("keyword.control.implication"))
        assertEquals(setOf("Fresh", "Block"), names("constant.other.constructor"))
        assertEquals(setOf("0", "30", "18"), names("constant.numeric"))
        assertEquals(setOf("Discoverable"), names("entity.name.function"))
        assertEquals(setOf("actor", "peer", "mine", "theirs", "prefs", "hidden", "age", "lo", "hi"),
            names("variable.other.property"))
    }

    @Test fun numbersAndRangesDoNotStartATypeOrProperty() {
        val tokens = tokenize("assert count<30 && a<b;\nassert f(x[0..n], 0xCA_FE, 1_000, 2.5, -7, 'x');")
        assertEquals(listOf("30", "0", "0xCA_FE", "1_000", "2.5", "7"),
            tokens.filter { it.second == "constant.numeric.dafny" }.map { it.first })
        assertFalse(tokens.any { it.second == "variable.other.property.dafny" })
        assertTrue("'x'" to "string.quoted.single.dafny" in tokens)
    }

    @Test fun qualifiedCallsCommentsAndStringsKeepTheirOwnScopes() {
        val tokens = tokenize("""
            assert p.Accept(p.state, q.Convert<int>(42)) == Known();
            // hidden.field == Fresh && 98
            print "hidden.field != Block 99";
            /* hidden.field ==> 100 */
        """.trimIndent())
        assertEquals(listOf("state"), tokens.filter { it.second == "variable.other.property.dafny" }.map { it.first })
        assertEquals(listOf("Accept", "Convert", "Known"),
            tokens.filter { it.second == "entity.name.function.dafny" }.map { it.first })
        assertFalse(tokens.any { it.second == "constant.other.constructor.dafny" })
        assertEquals(listOf("42"), tokens.filter { it.second == "constant.numeric.dafny" }.map { it.first })
    }

    @Test fun officialGrammarLoadsInTextMate() {
        val bundle = requireNotNull(
            readVSCBundle(XmlPlistReader(), TextMateNioResourceReader(Path.of("src/main/textmate")))
        )
        val grammar = bundle.readGrammars().single()
        assertEquals(setOf(Extension("dfy"), Extension("dfyi")), grammar.fileNameMatchers.toSet())
        assertEquals("text.dfy.dafny", grammar.plist.value.getPlistValue("scopeName")?.string)
        assertTrue(bundle.readPreferences().any { !it.highlightingPairs.isNullOrEmpty() })
    }
}
