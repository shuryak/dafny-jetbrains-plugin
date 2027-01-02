package com.github.shuryak.dafny.editor

import com.github.shuryak.dafny.dafnyFileIcon
import com.intellij.lang.Language
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.colors.ColorKey
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.highlighter.EditorHighlighter
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory
import com.intellij.openapi.fileTypes.PlainSyntaxHighlighter
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.fileTypes.SyntaxHighlighterFactory
import com.intellij.openapi.options.colors.AttributesDescriptor
import com.intellij.openapi.options.colors.ColorDescriptor
import com.intellij.openapi.options.colors.ColorSettingsPage
import com.intellij.openapi.options.colors.EditorHighlightingProvidingColorSettingsPage
import com.intellij.testFramework.LightVirtualFile
import com.intellij.ui.JBColor

/** What the plugin colors itself. Keywords, types and the rest follow the language defaults through TextMate. */
internal object DafnyColors {
    // The rest of the defaults are in the files of colorSchemes.
    val GHOST = TextAttributesKey.createTextAttributesKey("DAFNY_GHOST")
    val FIELD =
        TextAttributesKey.createTextAttributesKey("DAFNY_FIELD", DefaultLanguageHighlighterColors.INSTANCE_FIELD)
    val COUNTEREXAMPLE = TextAttributesKey.createTextAttributesKey(
        "DAFNY_COUNTEREXAMPLE", DefaultLanguageHighlighterColors.INLAY_DEFAULT
    )
    val COVERED = TextAttributesKey.createTextAttributesKey("DAFNY_COVERED")
    val PARTIALLY_COVERED = TextAttributesKey.createTextAttributesKey("DAFNY_PARTIALLY_COVERED")
    val NOT_COVERED = TextAttributesKey.createTextAttributesKey("DAFNY_NOT_COVERED")
}

/** States of the stripe beside the line numbers. */
internal enum class VerificationStripe(val label: String, val color: JBColor) {
    VERIFIED("Verified", JBColor(0x27965B, 0x59B96E)),
    CHECKING("Verification pending", JBColor(0x3574F0, 0x6AABFF)),
    CONTEXT("Failed verification context", JBColor(0xC77D00, 0xE8A342)),
    ERROR("Error", JBColor(0xD5393D, 0xF26666)),
    OUTDATED("Waiting for current results", JBColor(0xA8ADB5, 0x646973));

    /** Lets the editor color scheme replace the default [color]. */
    val key = ColorKey.createColorKey("DAFNY_STRIPE_$name", color)
}

internal class DafnyColorPage : ColorSettingsPage, EditorHighlightingProvidingColorSettingsPage {
    // TextMate picks the grammar by the file name.
    private val demo by lazy {
        val type = Language.findLanguageByID("textmate")?.associatedFileType ?: PlainTextFileType.INSTANCE
        LightVirtualFile("demo.dfy", type, "")
    }

    override fun getDisplayName() = "Dafny"
    override fun getIcon() = dafnyFileIcon

    override fun getHighlighter() =
        SyntaxHighlighterFactory.getSyntaxHighlighter(demo.fileType, null, demo) ?: PlainSyntaxHighlighter()

    // The usual preview loses the token types that TextMate creates while it reads the text.
    override fun createEditorHighlighter(scheme: EditorColorsScheme): EditorHighlighter =
        EditorHighlighterFactory.getInstance().createEditorHighlighter(demo, scheme, null)

    override fun getAttributeDescriptors() = arrayOf(
        AttributesDescriptor("Field", DafnyColors.FIELD),
        AttributesDescriptor("Ghost statement", DafnyColors.GHOST),
        AttributesDescriptor("Counterexample", DafnyColors.COUNTEREXAMPLE),
        AttributesDescriptor("Coverage//Covered", DafnyColors.COVERED),
        AttributesDescriptor("Coverage//Partially covered", DafnyColors.PARTIALLY_COVERED),
        AttributesDescriptor("Coverage//Not covered", DafnyColors.NOT_COVERED),
    )

    override fun getColorDescriptors() = VerificationStripe.entries.map {
        ColorDescriptor("Verification stripe//${it.label}", it.key, ColorDescriptor.Kind.BACKGROUND)
    }.toTypedArray()

    override fun getAdditionalHighlightingTagToDescriptorMap() = mapOf(
        "field" to DafnyColors.FIELD, "ghost" to DafnyColors.GHOST, "value" to DafnyColors.COUNTEREXAMPLE,
        "covered" to DafnyColors.COVERED, "partial" to DafnyColors.PARTIALLY_COVERED,
        "missed" to DafnyColors.NOT_COVERED,
    )

    override fun getDemoText() = """
        // Moves money between two accounts.
        class Account {
          var balance: int
        }

        method Transfer(from: Account, target: Account, amount: nat)
          requires from != target && from.<field>balance</field> >= amount
          modifies from, target
          ensures target.<field>balance</field> == old(target.<field>balance</field>) + amount
        {
          <ghost>var total := from.balance + target.balance;</ghost>
          from.<field>balance</field> := from.<field>balance</field> - amount;
          target.<field>balance</field> := target.<field>balance</field> + amount;
          <ghost>assert from.balance + target.balance == total;</ghost>
          assert amount > 0; <value>amount == 0</value>
        }

        method Half(x: int) returns (y: int)
          requires <partial>x > 0</partial>
          requires <missed>x < 100</missed>
        {
          <covered>y := 100 / x;</covered>
        }
    """.trimIndent()
}
