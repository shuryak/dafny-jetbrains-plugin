package com.github.shuryak.dafny.editor

import org.junit.Assert.assertEquals
import org.junit.Test

class DafnyEnterTest {
    /** `|` is the caret. A null [expected] leaves the line break to the IDE. */
    private fun check(before: String, expected: String?, unit: String = "  ") {
        val offset = before.indexOf('|')
        val text = before.removeRange(offset, offset + 1)
        val added = lineBreak(text, offset, unit)
        assertEquals(expected, added?.let { text.take(offset) + it.before + "|" + it.after + text.drop(it.end) })
    }

    @Test fun blocksGetAnIndentAndKeepTheirEndOnItsOwnLine() {
        check("method M() {|}", "method M() {\n  |\n}")
        check("method M() {|\n}", "method M() {\n  |\n}")
        check("  if ready { | }", "  if ready { \n    |\n  }")
        check("method M() {|}", "method M() {\n\t|\n}", unit = "\t")
        check("  Pay(|)", "  Pay(\n    |\n  )")
        check("  case 0 =>|\n", "  case 0 =>\n    |\n")
        check("method M() { // note|\n}", "method M() { // note\n  |\n}")
        check("  while true {\n    x := 1;|}", "  while true {\n    x := 1;\n  |}")
    }

    @Test fun commentsContinue() {
        check("  /**|\n  method M()", "  /**\n   * |\n   */\n  method M()")
        check("/**| */", "/**\n * |\n */")
        check("/** One|. */", "/** One\n * |. */")
        check("/**\n * One|\n */", "/**\n * One\n * |\n */")
        check("/**\n * One\n * | */", "/**\n * One\n * \n |*/")
        check("  /**\n   * One\n   */|\n", "  /**\n   * One\n   */\n  |\n")
        check("  // one| two", "  // one\n  // |two")
        check("x := 1; /// one| two", "x := 1; /// one\n/// |two")
    }

    @Test fun theIndentComesFromTheFile() {
        assertEquals("    ", indentUnit("/*\n  text */\n/**\n * Doc\n */\nmethod M(x: int,\n         y: int) {\n    return;\n  }"))
        assertEquals("  ", indentUnit("module M { // all\n\n  method N() {\n    return;"))
        assertEquals("\t", indentUnit("module M {\n\tmethod N() {\n\t\treturn;"))
        assertEquals(null, indentUnit("method M()\n\n"))
    }

    @Test fun otherLinesKeepTheirIndent() {
        for (line in listOf("  x := 1;|", "  requires x > 0|\n{", "// done|", "/* plain\n  text| here */", "print \"{|\";",
            "|", "module M|")) check(line, null)
    }
}
