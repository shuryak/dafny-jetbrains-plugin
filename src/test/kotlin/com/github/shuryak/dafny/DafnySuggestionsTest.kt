package com.github.shuryak.dafny

import com.github.shuryak.dafny.names.Names
import com.github.shuryak.dafny.names.Source
import com.github.shuryak.dafny.names.Suggestion
import com.github.shuryak.dafny.names.Suggestion.Role
import com.github.shuryak.dafny.names.Suggestions
import com.github.shuryak.dafny.names.SymbolKind
import com.github.shuryak.dafny.names.parameters
import com.github.shuryak.dafny.names.typeText
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText

class DafnySuggestionsTest {
    /** Suggestions at `<caret>` in the last file, without keywords. */
    private fun suggest(vararg files: String, visible: (Source) -> Boolean = { true }): List<Suggestion> {
        val offset = files.last().indexOf("<caret>")
        val sources = files.mapIndexed { index, text -> Source("file$index", text.replace("<caret>", "")) }
        return Suggestions(Names(sources), visible).at(sources.last(), offset).filter { it.role != Role.KEYWORD }
    }

    private fun check(expected: String, vararg files: String) =
        assertEquals(files.last(), expected.split(' ').filter(String::isNotEmpty), suggest(*files).map { it.text }.sorted())

    private val types = """
        datatype Shape = Circle(radius: int) | Dot { predicate Big() { true } static const Unit := 1 }
        class Node { var value: int constructor Make() { } method Touch() { } static method Count() { } }
        trait Named { var name: string }
        class Person extends Named { var age: int }
        type Shapes = seq<Shape>
        type Index = map<int, Shape>
    """

    @Test fun membersFollowTheTypeBeforeTheDot() {
        val inShape = "Big Circle? Dot? Unit radius"
        check(inShape, "$types method M(s: Shape) { s.<caret> }")
        check(inShape, "$types method M(s: Shape) { print s.ra<caret>; }")
        check(inShape, "$types method M(s: Shapes) { var one := s[0]; one.<caret>\n var next := 1; }")
        check(inShape, "$types method M(i: Index) { i[1].<caret> }")
        check("Count Touch value", "$types method M(n: Node) { n.<caret> }")
        check("age name", "$types method M(p: Person) { p.<caret> }")
        check("Items Keys Values", "$types method M(i: Index) { i.<caret> }")
        check("Length", "method M(a: array<int>) { a.<caret> }")
        check("Length0 Length1", "method M(a: array2<int>) { a.<caret> }")
        // An unfinished expression must not swallow the next declaration.
        check(inShape, "const s: Shape := Dot const x := s.<caret>\n$types")
        check("", "method M() { unknown().<caret> }")
    }

    @Test fun qualifiedNamesOfferWhatTheQualifierContains() {
        check("Circle Dot Unit", "$types const x := Shape.<caret>")
        check("Count Make", "$types method M() { var n := new Node.<caret> }")
        val facts = "module Facts { datatype Fact = Known | Lost function Weight(): int }"
        check("Fact Known Lost Weight", facts, "module Core { import F = Facts const x := F.<caret> }")
        check("Fact Known Lost Weight", facts, "module Core { import Facts const x := Facts.W<caret> }")
    }

    @Test fun plainNamesComeFromScopesAndImports() {
        val facts = "module Facts { datatype Fact = Known function Weight(): int }"
        check("Core Fact Facts Known Run T Weight first x",
            facts, "module Core { import opened Facts method Run<T>(x: int) { var first := 1; { var hidden := 2; } var again := fi<caret>; var later := 3; } }")
        // A nearer declaration hides the others.
        val nearest = suggest("const x := 1 method M(x: bool) { var x := 'a'; print <caret>; }").single { it.text == "x" }
        assertEquals(Role.LOCAL, nearest.role)
        assertEquals("x := 'a'", nearest.symbol!!.let { it.source.text(it.at..it.at + 2) })
    }

    @Test fun filesWithoutModulesAreSharedOnlyWhenDafnySeesThem() {
        val files = arrayOf("function Helper(): int", "method M() { print <caret>; }")
        assertEquals(listOf("Helper", "M"), suggest(*files).map { it.text }.sorted())
        assertEquals(listOf("M"), suggest(*files, visible = { false }).map { it.text })
    }

    @Test fun thePlaceLimitsWhatFits() {
        check("Facts Inner", "module Facts { }", "module Core { import opened <caret> module Inner { } }")
        check("Facts Inner", "module Facts { }", "module Core { import F = <caret> module Inner { } }")
        check("Shape", "datatype Shape = Dot function F(): int method M(s: Sh<caret>) { }")
        check("Shape", "datatype Shape = Dot function F(): S<caret>")
        check("Make next", "module M { export provides Node.<caret> class Node { var next: int constructor Make() { } } }")
        check("outer", "method M() { label outer: while true { break <caret>; } }")
        assertEquals(Role.CASE, suggest("$types function F(s: Shape): int { match s case C<caret> }").single { it.text == "Circle" }.role)
        assertEquals(listOf("radius" to Role.ARGUMENT),
            suggest("$types method M(s: Shape) { var t := s.(r<caret>); }").map { it.text to it.role })
        assertEquals(listOf("limit"), suggest("method Go(limit: int) returns (r: int) { } method M() { Go(<caret>); }")
            .filter { it.role == Role.ARGUMENT }.map { it.text })
    }

    @Test fun staysQuietInTextAndNewNames() {
        for (text in listOf(
            "// s<caret>", "/* s<caret> */", "/* s<caret>", "method M() { print \"s<caret>\"; }", "method M() { x := 12<caret>; }",
            "method M<caret>", "method <caret>", "method M(a<caret>", "method M(a: int, b<caret>)", "method M() returns (r<caret>)",
            "method M() { var x<caret> }", "datatype T = A(x<caret>)", "function {:<caret>} F(): int", "@<caret>\nmethod M() { }",
        )) assertEquals(text, emptyList<String>(), suggest(text).map { it.text })
        assertFalse(suggest("const x := 1 /* note */<caret>").isEmpty())
    }

    @Test fun describesDeclarations() {
        fun describe(text: String, name: String) = suggest("$text method Caret() { print <caret>; }").single { it.text == name }
            .symbol!!.let { it.parameters to it.typeText }
        assertEquals("(x: int, all: seq<int>)" to "int", describe("function F(x: int, // note\n   all: seq<int>): int", "F"))
        assertEquals("(x: int)" to "(r: int)", describe("method Go<T>(x: int) returns (r: int) { }", "Go"))
        assertEquals("()" to "lemma", describe("lemma Fact() { }", "Fact"))
        assertEquals("(r: int)" to "Shape", describe("datatype Shape = Circle(r: int)", "Circle"))
        assertEquals(null to "datatype", describe("datatype Shape = Dot", "Shape"))
    }

    private fun corpus(): List<Pair<String, String>> {
        val directory = Path.of(System.getenv("NAMES_CORPUS") ?: "src/test/resources/names")
        return Files.walk(directory).use { files -> files.filter { it.toString().endsWith(".dfy") }.toList() }
            .map { it.toString() to it.readText() }
    }

    // Dafny confirms where these names lead, so each of them must also be offered after its first letter.
    @Test fun offersEveryNameThatTheSourcesUse() {
        val files = corpus()
        val sources = files.map { (id, text) -> Source(id, text) }
        val names = Names(sources)
        val missing = mutableListOf<String>()
        var checked = 0
        for ((source, file) in sources.zip(files)) {
            for ((index, token) in source.tokens.withIndex()) {
                if (!token.isName || source.text(index - 1) == "{:") continue
                val targets = names.find(source, token.start)
                if (targets.isEmpty() || targets.any { it.source === source && it.at == index }) continue
                // An unknown type gives several members, and Tab would have nothing certain to offer.
                if (targets.size > 1) continue
                checked++
                val edited = Source(source.id, file.second.removeRange(token.start + 1, token.end))
                val offered = Suggestions(Names(sources.map { if (it === source) edited else it }))
                    .at(edited, token.start + 1)
                if (offered.none { it.text == token.text || it.text + "?" == token.text }) {
                    missing += "${source.id}:${file.second.take(token.start).count { it == '\n' } + 1} $token"
                }
            }
        }
        println("SUGGESTIONS checked=$checked missing=${missing.size}")
        assertTrue(missing.joinToString("\n"), missing.isEmpty() && checked > 0)
    }

    @Test fun everySuggestionLeadsToItsDeclaration() {
        val files = corpus()
        val sources = files.map { (id, text) -> Source(id, text) }
        for ((source, file) in sources.zip(files)) {
            for (token in source.tokens.filter { it.isName }.filterIndexed { index, _ -> index % 9 == 0 }) {
                for (item in Suggestions(Names(sources)).at(source, token.end)) {
                    val symbol = item.symbol ?: continue
                    // A pattern can bind any name, so a type in it is a new variable.
                    if (item.role == Role.ARGUMENT || symbol.source === source || symbol.kind == SymbolKind.IMPORT) continue
                    val edited = Source(source.id, file.second.replaceRange(token.start, token.end, item.text))
                    val found = Names(sources.map { if (it === source) edited else it }).find(edited, token.start)
                    if (found.any { it.source === edited && it.start == token.start }) continue
                    assertTrue("${source.id} $token -> ${item.text}: ${found.map { it.name }}",
                        found.any { it.source.id == symbol.source.id && it.name == symbol.name })
                }
            }
        }
    }
}
