package com.nyx

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import com.nyx.core.designsystem.theme.NyxMonoFont
import com.nyx.ui.BulletItem
import com.nyx.ui.MarkdownBlock
import com.nyx.ui.NumberedItem
import com.nyx.ui.buildInlineMarkdownAnnotatedString
import com.nyx.ui.parseMarkdownBlocks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantMarkdownParserTest {

  private val codeBg = Color(0xFF2A2A2E)
  private val codeColor = Color(0xFF7CD4FF)
  private val linkColor = Color(0xFF88A4FF)

  @Test
  fun emptyAndBlankInput_returnsEmptyList() {
    assertTrue(parseMarkdownBlocks("").isEmpty())
    assertTrue(parseMarkdownBlocks("   \n\t\n  ").isEmpty())
  }

  @Test
  fun plainTextAndMultiParagraphSeparation() {
    val input = """
      First paragraph line one.
      First paragraph line two.

      Second paragraph.


      Third paragraph.
    """.trimIndent()

    val blocks = parseMarkdownBlocks(input)
    assertEquals(
      listOf(
        MarkdownBlock.Paragraph("First paragraph line one.\nFirst paragraph line two."),
        MarkdownBlock.Paragraph("Second paragraph."),
        MarkdownBlock.Paragraph("Third paragraph.")
      ),
      blocks
    )
  }

  @Test
  fun headingsH1ThroughH6_andTrailingHashes() {
    val input = """
      # Heading 1
      ## Heading 2 ##
      ### Heading 3
      #### Heading 4
      ##### Heading 5
      ###### Heading 6
      #NotAHeading
    """.trimIndent()

    val blocks = parseMarkdownBlocks(input)
    assertEquals(
      listOf(
        MarkdownBlock.Heading(1, "Heading 1"),
        MarkdownBlock.Heading(2, "Heading 2"),
        MarkdownBlock.Heading(3, "Heading 3"),
        MarkdownBlock.Heading(4, "Heading 4"),
        MarkdownBlock.Heading(5, "Heading 5"),
        MarkdownBlock.Heading(6, "Heading 6"),
        MarkdownBlock.Paragraph("#NotAHeading")
      ),
      blocks
    )
  }

  @Test
  fun bulletLists_dashStarUnicodeAndNestedIndent() {
    val input = """
      - Top dash
        * Nested star
          • Deep bullet
      - Back to root
    """.trimIndent()

    val blocks = parseMarkdownBlocks(input)
    assertEquals(
      listOf(
        MarkdownBlock.BulletList(
          listOf(
            BulletItem(indent = 0, text = "Top dash"),
            BulletItem(indent = 1, text = "Nested star"),
            BulletItem(indent = 2, text = "Deep bullet"),
            BulletItem(indent = 0, text = "Back to root")
          )
        )
      ),
      blocks
    )
  }

  @Test
  fun bulletList_tabIndentation() {
    val input = "- Root\n\t- Child\n\t\t- Grandchild"
    val blocks = parseMarkdownBlocks(input)
    assertEquals(
      listOf(
        MarkdownBlock.BulletList(
          listOf(
            BulletItem(0, "Root"),
            BulletItem(1, "Child"),
            BulletItem(2, "Grandchild")
          )
        )
      ),
      blocks
    )
  }

  @Test
  fun numberedLists_dotAndParenDelimiters() {
    val input = """
      1. First step
      2. Second step
      3) Third step
      10. Tenth step
    """.trimIndent()

    val blocks = parseMarkdownBlocks(input)
    assertEquals(
      listOf(
        MarkdownBlock.NumberedList(
          listOf(
            NumberedItem("1", "First step"),
            NumberedItem("2", "Second step"),
            NumberedItem("3", "Third step"),
            NumberedItem("10", "Tenth step")
          )
        )
      ),
      blocks
    )
  }

  @Test
  fun blockquotes_singleAndMultiLine() {
    val input = """
      > Single line quote.

      > First quote line
      > Second quote line
      >
      > Third after blank
    """.trimIndent()

    val blocks = parseMarkdownBlocks(input)
    assertEquals(
      listOf(
        MarkdownBlock.Blockquote("Single line quote."),
        MarkdownBlock.Blockquote("First quote line\nSecond quote line\n\nThird after blank")
      ),
      blocks
    )
  }

  @Test
  fun fencedCodeBlocks_withLanguageWithoutLanguageAndUnclosed() {
    val withLang = """
      ```kotlin
      val x = 1
      // # Not a heading
      ```
    """.trimIndent()
    assertEquals(
      listOf(MarkdownBlock.CodeBlock("kotlin", "val x = 1\n// # Not a heading")),
      parseMarkdownBlocks(withLang)
    )

    val withoutLang = """
      ```
      plain code
      ```
    """.trimIndent()
    val noLangBlock = parseMarkdownBlocks(withoutLang).single() as MarkdownBlock.CodeBlock
    assertNull(noLangBlock.language)
    assertEquals("plain code", noLangBlock.code)

    val unclosed = """
      ```bash
      echo hello
      echo world
    """.trimIndent()
    assertEquals(
      listOf(MarkdownBlock.CodeBlock("bash", "echo hello\necho world")),
      parseMarkdownBlocks(unclosed)
    )
  }

  @Test
  fun gfmPipeTable_withAlignmentUnevenRowsAndEscapedPipe() {
    val input = """
      | Task | Est | Notes |
      | :--- | ---: | :---: |
      | Spec | 30m | A \| B |
      | Build | 60m |
      | Ship | 15m | Done | Extra |
    """.trimIndent()

    val blocks = parseMarkdownBlocks(input)
    assertEquals(
      listOf(
        MarkdownBlock.Table(
          headers = listOf("Task", "Est", "Notes"),
          rows = listOf(
            listOf("Spec", "30m", "A | B"),
            listOf("Build", "60m", ""),
            listOf("Ship", "15m", "Done")
          )
        )
      ),
      blocks
    )
  }

  @Test
  fun dividers_dashStarUnderscoreAndSpaced() {
    val input = """
      ---

      ***

      ___

      - - -

      * * *
    """.trimIndent()

    val blocks = parseMarkdownBlocks(input)
    assertEquals(List(5) { MarkdownBlock.Divider }, blocks)
  }

  @Test
  fun mixedFullAssistantResponse() {
    val input = """
      ## Today's Plan

      Here is your focused schedule.

      > Protect the morning block before checking chat.

      - Deep work: Draft architecture
        - Include API contract
      - Review PRs

      1. Start timer
      2. Mute notifications

      | Block | Window |
      | --- | --- |
      | Focus | 09:00-11:00 |

      ---

      ```text
      nyx focus --minutes 45
      ```
    """.trimIndent()

    val blocks = parseMarkdownBlocks(input)
    assertEquals(8, blocks.size)
    assertTrue(blocks[0] is MarkdownBlock.Heading)
    assertTrue(blocks[1] is MarkdownBlock.Paragraph)
    assertTrue(blocks[2] is MarkdownBlock.Blockquote)
    assertTrue(blocks[3] is MarkdownBlock.BulletList)
    assertTrue(blocks[4] is MarkdownBlock.NumberedList)
    assertTrue(blocks[5] is MarkdownBlock.Table)
    assertEquals(MarkdownBlock.Divider, blocks[6])
    assertTrue(blocks[7] is MarkdownBlock.CodeBlock)
  }

  @Test
  fun inline_plainTextPassthrough() {
    val result = buildInlineMarkdownAnnotatedString(
      text = "All tasks are clear for today.",
      codeBackground = codeBg,
      codeColor = codeColor,
      linkColor = linkColor
    )
    assertEquals("All tasks are clear for today.", result.text)
    assertTrue(result.spanStyles.isEmpty())
  }

  @Test
  fun inline_boldItalicBoldItalicAndStrikethrough() {
    val result = buildInlineMarkdownAnnotatedString(
      text = "**bold** __strong__ *em* _ital_ ***both*** ~~gone~~ foo_bar_baz",
      codeBackground = codeBg,
      codeColor = codeColor,
      linkColor = linkColor
    )

    assertEquals("bold strong em ital both gone foo_bar_baz", result.text)

    val boldRanges = result.spanStyles.filter { it.item.fontWeight == FontWeight.Bold }
    val italicRanges = result.spanStyles.filter { it.item.fontStyle == FontStyle.Italic }
    val strikeRanges = result.spanStyles.filter { it.item.textDecoration == TextDecoration.LineThrough }

    assertTrue(boldRanges.any { result.text.substring(it.start, it.end) == "bold" })
    assertTrue(boldRanges.any { result.text.substring(it.start, it.end) == "strong" })
    assertTrue(boldRanges.any { result.text.substring(it.start, it.end) == "both" })
    assertTrue(italicRanges.any { result.text.substring(it.start, it.end) == "em" })
    assertTrue(italicRanges.any { result.text.substring(it.start, it.end) == "ital" })
    assertTrue(italicRanges.any { result.text.substring(it.start, it.end) == "both" })
    assertTrue(strikeRanges.any { result.text.substring(it.start, it.end) == "gone" })
  }

  @Test
  fun inline_codePreservesRawMarkersAndAppliesMonoStyle() {
    val result = buildInlineMarkdownAnnotatedString(
      text = "Run `echo **raw**` now",
      codeBackground = codeBg,
      codeColor = codeColor,
      linkColor = linkColor
    )

    assertEquals("Run echo **raw** now", result.text)
    val codeSpan = result.spanStyles.single { it.item.fontFamily == NyxMonoFont }
    assertEquals("echo **raw**", result.text.substring(codeSpan.start, codeSpan.end))
    assertEquals(codeBg, codeSpan.item.background)
    assertEquals(codeColor, codeSpan.item.color)
  }

  @Test
  fun inline_linksStripSyntaxAndApplyLinkStyle() {
    val result = buildInlineMarkdownAnnotatedString(
      text = "See [Nyx docs](https://nyx.parag.tech/docs) for details.",
      codeBackground = codeBg,
      codeColor = codeColor,
      linkColor = linkColor
    )

    assertEquals("See Nyx docs for details.", result.text)
    val linkSpan = result.spanStyles.single {
      it.item.color == linkColor && it.item.textDecoration == TextDecoration.Underline
    }
    assertEquals("Nyx docs", result.text.substring(linkSpan.start, linkSpan.end))
  }

  @Test
  fun inline_nestedMarkers() {
    val result = buildInlineMarkdownAnnotatedString(
      text = "**bold *and italic* plus `code`**",
      codeBackground = codeBg,
      codeColor = codeColor,
      linkColor = linkColor
    )

    assertEquals("bold and italic plus code", result.text)
    assertTrue(result.spanStyles.any {
      it.item.fontWeight == FontWeight.Bold && result.text.substring(it.start, it.end) == "bold and italic plus code"
    })
    assertTrue(result.spanStyles.any {
      it.item.fontStyle == FontStyle.Italic && result.text.substring(it.start, it.end) == "and italic"
    })
    assertTrue(result.spanStyles.any {
      it.item.fontFamily == NyxMonoFont && result.text.substring(it.start, it.end) == "code"
    })
  }

  @Test
  fun inline_unclosedMarkersAndEscapesDoNotCrashOrEatText() {
    val unclosed = buildInlineMarkdownAnnotatedString(
      text = "**open *also `tick ~~tilde [link(url)",
      codeBackground = codeBg,
      codeColor = codeColor,
      linkColor = linkColor
    )
    assertEquals("**open *also `tick ~~tilde [link(url)", unclosed.text)

    val escaped = buildInlineMarkdownAnnotatedString(
      text = "\\*not italic\\* and \\`not code\\`",
      codeBackground = codeBg,
      codeColor = codeColor,
      linkColor = linkColor
    )
    assertEquals("*not italic* and `not code`", escaped.text)
    assertTrue(escaped.spanStyles.isEmpty())
  }
}
