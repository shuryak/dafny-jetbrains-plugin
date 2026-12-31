package com.github.shuryak.dafny.ide

import com.github.shuryak.dafny.editor.DafnyColorPage
import com.github.shuryak.dafny.editor.DafnyColors
import com.github.shuryak.dafny.editor.VerificationStripe
import com.github.shuryak.dafny.lsp.Verification
import com.intellij.application.options.colors.ColorAndFontOptions
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.options.colors.ColorSettingsPage
import java.awt.Color
import java.awt.Dimension
import java.awt.Font
import java.awt.Rectangle
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import javax.swing.JComponent

internal suspend fun Scenario.checkColors() {
    for (scheme in EditorColorsManager.getInstance().allSchemes) {
        val ghost = scheme.getAttributes(DafnyColors.GHOST)
        check(ghost?.fontType == Font.ITALIC) { "No italic ghosts in ${scheme.name}" }
        // Ghost code keeps the colors of its keywords and numbers.
        check(ghost.foregroundColor == null) { "Ghosts lose their colors in ${scheme.name}" }
    }
    val page = ColorSettingsPage.EP_NAME.extensionList.filterIsInstance<DafnyColorPage>().single()
    val scheme = EditorColorsManager.getInstance().globalScheme
    val preview = page.createEditorHighlighter(scheme).apply { setText(page.demoText) }
    val keyword = preview.createIterator(page.demoText.indexOf("class ")).textAttributes.foregroundColor
    check(keyword == scheme.getAttributes(DefaultLanguageHighlighterColors.KEYWORD).foregroundColor) {
        "The preview has no Dafny highlighting: $keyword"
    }

    val editor = open("Manual.dfy")
    editor.awaitProof(6, Verification.VERIFIED)
    await("verified stripe") { editor.stripe(8)?.range?.stripe == VerificationStripe.VERIFIED }
    fun painted(): Color {
        val image = BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        checkNotNull(editor.stripe(8)).paint(editor, graphics, Rectangle(0, 0, 10, 10))
        graphics.dispose()
        return Color(image.getRGB(5, 5))
    }
    check(painted().rgb == VerificationStripe.VERIFIED.color.rgb) { "Unexpected default ${painted()}" }
    snapshot("ghosts")
    // An editor keeps its own changes to the scheme, so they disappear with it.
    editor.colorsScheme.setColor(VerificationStripe.VERIFIED.key, Color.MAGENTA)
    check(painted() == Color.MAGENTA) { "The stripe ignores the scheme: ${painted()}" }
    val ghost = TextAttributes().apply { foregroundColor = Color.ORANGE }
    editor.colorsScheme.setAttributes(DafnyColors.GHOST, ghost)
    val marker = editor.markupModel.allHighlighters.first { it.textAttributesKey == DafnyColors.GHOST }
    check(marker.getTextAttributes(editor.colorsScheme)?.foregroundColor == Color.ORANGE) { "Ghosts ignore the scheme" }

    val options = ColorAndFontOptions()
    try {
        options.reset()
        val settings = checkNotNull(options.findSubConfigurable(DafnyColorPage::class.java)) { "No Dafny page in Color Scheme" }
        val component = checkNotNull(settings.createComponent())
        settings.reset()
        System.getProperty("dafny.test.shots")?.let { save(component, Path.of(it)) }
    } finally {
        options.disposeUIResources()
    }
}

private fun save(component: JComponent, directory: Path) {
    component.size = Dimension(900, 700)
    repeat(3) { component.descendants().forEach { it.doLayout() } }
    val image = BufferedImage(1800, 1400, BufferedImage.TYPE_INT_RGB)
    image.createGraphics().apply { scale(2.0, 2.0) }.also(component::paint).dispose()
    ImageIO.write(image, "png", Files.createDirectories(directory).resolve("color-page.png").toFile())
}
