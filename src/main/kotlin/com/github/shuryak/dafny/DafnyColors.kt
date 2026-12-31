package com.github.shuryak.dafny

import com.intellij.lang.Language
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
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

/** What the plugin colors itself. Keywords, types and the rest follow the language defaults through TextMate. */
internal object DafnyColors {
    /** Italic by default, see colorSchemes/Dafny.xml. */
    val GHOST = TextAttributesKey.createTextAttributesKey("DAFNY_GHOST")
    val FIELD = TextAttributesKey.createTextAttributesKey("DAFNY_FIELD", DefaultLanguageHighlighterColors.INSTANCE_FIELD)
    val COUNTEREXAMPLE =
        TextAttributesKey.createTextAttributesKey("DAFNY_COUNTEREXAMPLE", DefaultLanguageHighlighterColors.INLAY_DEFAULT)
}

internal class DafnyColorPage : ColorSettingsPage, EditorHighlightingProvidingColorSettingsPage {
    // TextMate picks the grammar by the file name.
    private val demo by lazy {
        LightVirtualFile("demo.dfy", Language.findLanguageByID("textmate")?.associatedFileType ?: PlainTextFileType.INSTANCE, "")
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
    )

    override fun getColorDescriptors() = VerificationStripe.entries.map {
        ColorDescriptor("Verification stripe//${it.label}", it.key, ColorDescriptor.Kind.BACKGROUND)
    }.toTypedArray()

    override fun getAdditionalHighlightingTagToDescriptorMap() = mapOf(
        "field" to DafnyColors.FIELD, "ghost" to DafnyColors.GHOST, "value" to DafnyColors.COUNTEREXAMPLE,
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
    """.trimIndent()
}
