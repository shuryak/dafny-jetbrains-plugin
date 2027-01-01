package com.github.shuryak.dafny.editor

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

    @Test fun typesHaveOneColorWhereverTheyAreWritten() {
        val sources = listOf(
            "function After(facts: set<Fact>, step: Step): set<Fact> {", "function Go(x: int): (r: map<Fact, seq<Step>>)",
            "method Go(x: Fact) returns (y: Step, z: array<Fact>)", "const start: Fact := Known", "var last: Step;",
            "forall fact: Fact, step: Step :: true", "type Facts = set<Fact>", "type Only = Fact", "assert x is Fact;",
            "predicate Ok(f: Fact -> set<Step>)", "function Pick(): (Fact, Step) {", "newtype Small = n: Fact | n > 0",
            "datatype Both = Both(fact: Fact, steps: seq<Step>)", "class Node<Fact> extends Step {",
            "var node := new Node<Fact>(1);",
        )
        for (source in sources) {
            val tokens = tokenize(source)
            val expected = Regex("\\b(Fact|Step)\\b").findAll(source).map { it.value }.toList()
            assertEquals(source, expected, tokens.filter { it.first == "Fact" || it.first == "Step" }
                .filter { it.second == "storage.type.dafny" }.map { it.first })
            assertTrue(source, tokens.none { "comparison" in it.second && it.first in setOf("<", ">") && "n >" !in source })
            for (name in listOf("set", "seq", "map", "array", "int")) {
                assertTrue("$name in $source", tokens.filter { it.first == name }.all { it.second == "keyword.type.dafny" })
            }
        }
    }

    @Test fun modulesConstructorsAndLabelsAreNotPlainText() {
        fun colored(source: String, scope: String) =
            tokenize(source).filter { it.second == "$scope.dafny" }.map { it.first }
        assertEquals(listOf("Guarantees", "Plan"), colored("module Guarantees refines Plan {", "storage.type"))
        assertEquals(listOf("Fast", "Plan"), colored("module Fast replaces Plan {", "storage.type"))
        for (line in listOf("replaceable module Plan {", "module Fast replaces Plan {", "hide *;", "predicate P(older x: C)")) {
            val keyword = line.split(' ', '(').single { it in setOf("replaceable", "replaces", "hide", "older") }
            assertTrue(line, keyword in colored(line, "keyword.control"))
        }
        assertEquals(listOf("Facts"), colored("import opened Facts // Rules\n", "storage.type"))
        assertEquals(listOf("R", "Rules", "Deep"), colored("import R = Rules.Deep", "storage.type"))
        assertEquals(listOf("Late", "Lost", "Never"),
            colored("datatype Reason = Late | Lost(why: string) | Never\n", "constant.other.constructor"))
        assertEquals(listOf("Dot"), colored("case Dot => 0", "constant.other.constructor"))
        assertEquals(listOf("Rules"), colored("if ok then Rules.Late else x", "storage.type"))
        assertEquals(listOf("Late"), colored("if ok then Rules.Late else x", "constant.other.constructor"))
        assertTrue(tokenize("ensures small: x > 0").none { it.second == "storage.type.dafny" })
        assertEquals(listOf(">"), colored("assert big: x > Limit;", "keyword.operator.comparison"))
    }

    @Test fun declarationsKeepTheirColorsInARealFile() {
        for (file in listOf("Shapes", "Use")) {
            val source = Path.of("src/test/resources/names/$file.dfy").readText()
            val tokens = tokenize(source)
            assertEquals(source, tokens.joinToString("") { it.first })
            // One unclosed rule would swallow every declaration after it.
            val keywords = Regex("\\b(function|method|lemma|class|trait|module|datatype|type|import)\\b")
            assertEquals(keywords.findAll(source).count(), tokens.count {
                keywords.matches(it.first) && it.second == "keyword.control.dafny"
            })
        }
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
