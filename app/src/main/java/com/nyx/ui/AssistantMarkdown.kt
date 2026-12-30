package com.nyx.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nyx.core.designsystem.theme.NyxMonoFont
import com.nyx.core.designsystem.theme.NyxRadius
import kotlinx.coroutines.delay

/** Block-level AST node produced by [parseMarkdownBlocks]. */
sealed interface MarkdownBlock {
  data class Heading(val level: Int, val text: String) : MarkdownBlock
  data class Paragraph(val text: String) : MarkdownBlock
  data class BulletList(val items: List<BulletItem>) : MarkdownBlock
  data class NumberedList(val items: List<NumberedItem>) : MarkdownBlock
  data class Blockquote(val text: String) : MarkdownBlock
  data class CodeBlock(val language: String?, val code: String) : MarkdownBlock
  data class Table(val headers: List<String>, val rows: List<List<String>>) : MarkdownBlock
  data object Divider : MarkdownBlock
}

/** Single item within a [MarkdownBlock.BulletList]. */
data class BulletItem(val indent: Int, val text: String)

/** Single item within a [MarkdownBlock.NumberedList]. */
data class NumberedItem(val number: String, val text: String)

private val CODE_FENCE_OPEN_REGEX = Regex("^ {0,3}(`{3,})\\s*(.*)$")
private val HEADING_REGEX = Regex("^ {0,3}(#{1,6})\\s+(.+?)(?:\\s+#+\\s*)?$")
private val DIVIDER_REGEX = Regex("^ {0,3}(?:(?:\\*\\s*){3,}|(?:-\\s*){3,}|(?:_\\s*){3,})$")
private val BLOCKQUOTE_REGEX = Regex("^ {0,3}>\\s?(.*)$")
private val BULLET_REGEX = Regex("^(\\s*)([-*•])\\s+(.*)$")
private val NUMBERED_REGEX = Regex("^(\\s*)(\\d+)[.)]\\s+(.*)$")
private val TABLE_SEPARATOR_CELL_REGEX = Regex("^:?-{1,}:?$")

/**
 * Pure-Kotlin block-level Markdown parser for Nyx AI messages.
 *
 * Supports ATX headings (H1–H6), paragraphs, bullet lists (`-`, `*`, `•`) with nested indentation,
 * numbered lists (`1.`, `2)`), blockquotes, fenced code blocks (including unclosed fences),
 * GFM pipe tables, and horizontal dividers (`---`, `***`, `___`).
 */
fun parseMarkdownBlocks(markdown: String): List<MarkdownBlock> {
  if (markdown.isBlank()) return emptyList()

  val lines = markdown.replace("\r\n", "\n").replace('\r', '\n').split('\n')
  val blocks = mutableListOf<MarkdownBlock>()
  var i = 0

  while (i < lines.size) {
    val line = lines[i]
    val trimmed = line.trim()

    if (trimmed.isEmpty()) {
      i++
      continue
    }

    // Fenced code block (must be checked before other blocks so contents stay verbatim).
    val fenceMatch = CODE_FENCE_OPEN_REGEX.matchEntire(line)
    if (fenceMatch != null) {
      val fenceLen = fenceMatch.groupValues[1].length
      val language = fenceMatch.groupValues[2].trim().ifEmpty { null }
      val closingRegex = Regex("^ {0,3}`{$fenceLen,}\\s*$")
      val codeLines = mutableListOf<String>()
      i++
      while (i < lines.size && !closingRegex.matches(lines[i])) {
        codeLines += lines[i]
        i++
      }
      if (i < lines.size) {
        i++ // consume closing fence
      }
      blocks += MarkdownBlock.CodeBlock(
        language = language,
        code = codeLines.joinToString("\n")
      )
      continue
    }

    // Horizontal rule / divider (checked before bullet list so `* * *` / `- - -` match here).
    if (DIVIDER_REGEX.matches(line)) {
      blocks += MarkdownBlock.Divider
      i++
      continue
    }

    // ATX heading (H1..H6).
    val headingMatch = HEADING_REGEX.matchEntire(line)
    if (headingMatch != null) {
      blocks += MarkdownBlock.Heading(
        level = headingMatch.groupValues[1].length.coerceIn(1, 6),
        text = headingMatch.groupValues[2].trim()
      )
      i++
      continue
    }

    // Blockquote (consecutive `>` lines).
    if (BLOCKQUOTE_REGEX.matches(line)) {
      val quoteLines = mutableListOf<String>()
      while (i < lines.size) {
        val quoteMatch = BLOCKQUOTE_REGEX.matchEntire(lines[i]) ?: break
        quoteLines += quoteMatch.groupValues[1]
        i++
      }
      blocks += MarkdownBlock.Blockquote(quoteLines.joinToString("\n").trim())
      continue
    }

    // GFM pipe table.
    if (line.contains('|') && i + 1 < lines.size && isTableSeparatorLine(line, lines[i + 1])) {
      val headers = parseTableRow(line)
      val colCount = headers.size
      val rows = mutableListOf<List<String>>()
      i += 2
      while (i < lines.size) {
        val rowLine = lines[i]
        val rowTrimmed = rowLine.trim()
        if (
          rowTrimmed.isEmpty() ||
          !rowLine.contains('|') ||
          CODE_FENCE_OPEN_REGEX.matches(rowLine) ||
          DIVIDER_REGEX.matches(rowLine)
        ) {
          break
        }
        val rawCells = parseTableRow(rowLine)
        val normalizedRow = List(colCount) { idx -> rawCells.getOrElse(idx) { "" } }
        rows += normalizedRow
        i++
      }
      blocks += MarkdownBlock.Table(headers = headers, rows = rows)
      continue
    }

    // Bullet list (`- `, `* `, `• ` with nested indentation).
    if (BULLET_REGEX.matches(line)) {
      val items = mutableListOf<BulletItem>()
      while (i < lines.size) {
        val itemMatch = BULLET_REGEX.matchEntire(lines[i])
        if (itemMatch != null) {
          val indentCols = itemMatch.groupValues[1].replace("\t", "  ").length
          items += BulletItem(
            indent = indentCols / 2,
            text = itemMatch.groupValues[3].trim()
          )
          i++
          continue
        }
        val nextLine = lines[i]
        if (
          nextLine.isNotBlank() &&
          isIndentedContinuation(nextLine) &&
          !NUMBERED_REGEX.matches(nextLine) &&
          !isBlockStart(lines, i) &&
          items.isNotEmpty()
        ) {
          val last = items.removeAt(items.lastIndex)
          items += last.copy(text = "${last.text}\n${nextLine.trim()}")
          i++
          continue
        }
        break
      }
      blocks += MarkdownBlock.BulletList(items)
      continue
    }

    // Numbered list (`1. `, `2) `, etc.).
    if (NUMBERED_REGEX.matches(line)) {
      val items = mutableListOf<NumberedItem>()
      while (i < lines.size) {
        val itemMatch = NUMBERED_REGEX.matchEntire(lines[i])
        if (itemMatch != null) {
          items += NumberedItem(
            number = itemMatch.groupValues[2],
            text = itemMatch.groupValues[3].trim()
          )
          i++
          continue
        }
        val nextLine = lines[i]
        if (
          nextLine.isNotBlank() &&
          isIndentedContinuation(nextLine) &&
          !BULLET_REGEX.matches(nextLine) &&
          !isBlockStart(lines, i) &&
          items.isNotEmpty()
        ) {
          val last = items.removeAt(items.lastIndex)
          items += last.copy(text = "${last.text}\n${nextLine.trim()}")
          i++
          continue
        }
        break
      }
      blocks += MarkdownBlock.NumberedList(items)
      continue
    }

    // Paragraph (consecutive lines until blank line or next block start).
    val paragraphLines = mutableListOf<String>()
    while (i < lines.size) {
      val pLine = lines[i]
      if (pLine.isBlank()) break
      if (paragraphLines.isNotEmpty() && isBlockStart(lines, i)) break
      paragraphLines += pLine.trim()
      i++
    }
    if (paragraphLines.isNotEmpty()) {
      blocks += MarkdownBlock.Paragraph(paragraphLines.joinToString("\n"))
    }
  }

  return blocks
}

private fun isIndentedContinuation(line: String): Boolean =
  line.startsWith("  ") || line.startsWith("\t")

private fun isBlockStart(lines: List<String>, index: Int): Boolean {
  val line = lines[index]
  return CODE_FENCE_OPEN_REGEX.matches(line) ||
    DIVIDER_REGEX.matches(line) ||
    HEADING_REGEX.matches(line) ||
    BLOCKQUOTE_REGEX.matches(line) ||
    BULLET_REGEX.matches(line) ||
    NUMBERED_REGEX.matches(line) ||
    (line.contains('|') && index + 1 < lines.size && isTableSeparatorLine(line, lines[index + 1]))
}

private fun isTableSeparatorLine(headerLine: String, separatorLine: String): Boolean {
  if (!separatorLine.contains('|')) return false
  val headers = parseTableRow(headerLine)
  val separators = parseTableRow(separatorLine)
  if (headers.isEmpty() || separators.size != headers.size) return false
  return separators.all { cell -> TABLE_SEPARATOR_CELL_REGEX.matches(cell) }
}

private fun parseTableRow(line: String): List<String> {
  var content = line.trim()
  if (content.startsWith('|')) {
    content = content.substring(1)
  }
  if (content.endsWith('|') && !isEscapedAt(content, content.lastIndex)) {
    content = content.substring(0, content.lastIndex)
  }

  val cells = mutableListOf<String>()
  val current = StringBuilder()
  var idx = 0
  while (idx < content.length) {
    val ch = content[idx]
    if (ch == '\\' && idx + 1 < content.length && content[idx + 1] == '|') {
      current.append('|')
      idx += 2
    } else if (ch == '|') {
      cells += current.toString().trim()
      current.clear()
      idx++
    } else {
      current.append(ch)
      idx++
    }
  }
  cells += current.toString().trim()
  return cells
}

private fun isEscapedAt(text: String, index: Int): Boolean {
  var backslashes = 0
  var cursor = index - 1
  while (cursor >= 0 && text[cursor] == '\\') {
    backslashes++
    cursor--
  }
  return backslashes % 2 == 1
}

/**
 * Pure-Kotlin inline Markdown formatter producing a Compose [AnnotatedString].
 *
 * Supports `**bold**`, `__bold__`, `*italic*`, `_italic_`, `***bold italic***`, `___bold italic___`,
 * `~~strikethrough~~`, `` `inline code` ``, and `[label](url)`. Nested and unclosed markers are
 * handled gracefully without dropping plain text or inserting phantom whitespace.
 */
fun buildInlineMarkdownAnnotatedString(
  text: String,
  codeBackground: Color,
  codeColor: Color,
  linkColor: Color
): AnnotatedString {
  if (text.isEmpty()) return AnnotatedString("")
  val builder = AnnotatedString.Builder()
  appendInlineMarkdown(
    builder = builder,
    text = text,
    start = 0,
    end = text.length,
    codeBackground = codeBackground,
    codeColor = codeColor,
    linkColor = linkColor
  )
  return builder.toAnnotatedString()
}

private fun appendInlineMarkdown(
  builder: AnnotatedString.Builder,
  text: String,
  start: Int,
  end: Int,
  codeBackground: Color,
  codeColor: Color,
  linkColor: Color
) {
  var i = start
  while (i < end) {
    val ch = text[i]

    // Backslash escape for Markdown punctuation.
    if (ch == '\\' && i + 1 < end && text[i + 1] in ESCAPABLE_CHARS) {
      builder.append(text[i + 1])
      i += 2
      continue
    }

    // Inline code span (highest precedence: interior is literal).
    if (ch == '`') {
      var tickCount = 0
      while (i + tickCount < end && text[i + tickCount] == '`') tickCount++
      val contentStart = i + tickCount
      val closing = findClosingBackticks(text, contentStart, end, tickCount)
      if (closing != -1 && closing > contentStart) {
        val codeText = text.substring(contentStart, closing)
        val styleIndex = builder.pushStyle(
          SpanStyle(
            fontFamily = NyxMonoFont,
            background = codeBackground,
            color = codeColor
          )
        )
        builder.append(codeText)
        builder.pop(styleIndex)
        i = closing + tickCount
        continue
      } else {
        builder.append(text.substring(i, i + tickCount))
        i += tickCount
        continue
      }
    }

    // Markdown link: [label](url)
    if (ch == '[') {
      val link = parseInlineLink(text, i, end)
      if (link != null) {
        val isSafeUri = link.url.startsWith("https://", ignoreCase = true) ||
          link.url.startsWith("http://", ignoreCase = true) ||
          link.url.startsWith("mailto:", ignoreCase = true)
        val linkStyle = SpanStyle(
          color = linkColor,
          textDecoration = TextDecoration.Underline
        )
        val styleIndex = builder.pushStyle(linkStyle)
        val linkIndex = if (isSafeUri) {
          builder.pushLink(
            LinkAnnotation.Url(
              url = link.url,
              styles = TextLinkStyles(style = linkStyle)
            )
          )
        } else {
          -1
        }
        appendInlineMarkdown(
          builder = builder,
          text = text,
          start = link.labelStart,
          end = link.labelEnd,
          codeBackground = codeBackground,
          codeColor = codeColor,
          linkColor = linkColor
        )
        if (linkIndex != -1) builder.pop(linkIndex)
        builder.pop(styleIndex)
        i = link.afterIndex
        continue
      }
    }

    // Bold + italic (`***` or `___`).
    if ((ch == '*' || ch == '_') && i + 2 < end && text[i + 1] == ch && text[i + 2] == ch) {
      val delim = if (ch == '*') "***" else "___"
      val canOpen = canOpenDelimiter(text, i, end, delimLen = 3, isUnderscore = ch == '_')
      if (canOpen) {
        val closing = findClosingDelimiter(text, i + 3, end, delim, isUnderscore = ch == '_')
        if (closing != -1 && closing > i + 3) {
          val styleIndex = builder.pushStyle(
            SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic)
          )
          appendInlineMarkdown(builder, text, i + 3, closing, codeBackground, codeColor, linkColor)
          builder.pop(styleIndex)
          i = closing + 3
          continue
        }
      }
    }

    // Bold (`**` or `__`).
    if ((ch == '*' || ch == '_') && i + 1 < end && text[i + 1] == ch) {
      val delim = if (ch == '*') "**" else "__"
      val canOpen = canOpenDelimiter(text, i, end, delimLen = 2, isUnderscore = ch == '_')
      if (canOpen) {
        val closing = findClosingDelimiter(text, i + 2, end, delim, isUnderscore = ch == '_')
        if (closing != -1 && closing > i + 2) {
          val styleIndex = builder.pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
          appendInlineMarkdown(builder, text, i + 2, closing, codeBackground, codeColor, linkColor)
          builder.pop(styleIndex)
          i = closing + 2
          continue
        }
      }
    }

    // Strikethrough (`~~`).
    if (ch == '~' && i + 1 < end && text[i + 1] == '~') {
      val canOpen = canOpenDelimiter(text, i, end, delimLen = 2, isUnderscore = false)
      if (canOpen) {
        val closing = findClosingDelimiter(text, i + 2, end, "~~", isUnderscore = false)
        if (closing != -1 && closing > i + 2) {
          val styleIndex = builder.pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough))
          appendInlineMarkdown(builder, text, i + 2, closing, codeBackground, codeColor, linkColor)
          builder.pop(styleIndex)
          i = closing + 2
          continue
        }
      }
    }

    // Italic (`*` or `_`).
    if (ch == '*' || ch == '_') {
      val delim = ch.toString()
      val canOpen = canOpenDelimiter(text, i, end, delimLen = 1, isUnderscore = ch == '_')
      if (canOpen) {
        val closing = findClosingDelimiter(text, i + 1, end, delim, isUnderscore = ch == '_')
        if (closing != -1 && closing > i + 1) {
          val styleIndex = builder.pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
          appendInlineMarkdown(builder, text, i + 1, closing, codeBackground, codeColor, linkColor)
          builder.pop(styleIndex)
          i = closing + 1
          continue
        }
      }
    }

    builder.append(ch)
    i++
  }
}

private val ESCAPABLE_CHARS = setOf('\\', '`', '*', '_', '{', '}', '[', ']', '(', ')', '#', '+', '-', '.', '!', '~', '|')

private data class ParsedLink(
  val labelStart: Int,
  val labelEnd: Int,
  val url: String,
  val afterIndex: Int
)

private fun parseInlineLink(text: String, start: Int, end: Int): ParsedLink? {
  var depth = 1
  var idx = start + 1
  var closeBracket = -1
  while (idx < end) {
    val ch = text[idx]
    if (ch == '\\' && idx + 1 < end) {
      idx += 2
      continue
    }
    if (ch == '`') {
      var ticks = 0
      while (idx + ticks < end && text[idx + ticks] == '`') ticks++
      val closeTicks = findClosingBackticks(text, idx + ticks, end, ticks)
      idx = if (closeTicks != -1) closeTicks + ticks else idx + ticks
      continue
    }
    if (ch == '[') {
      depth++
    } else if (ch == ']') {
      depth--
      if (depth == 0) {
        closeBracket = idx
        break
      }
    }
    idx++
  }
  if (closeBracket == -1 || closeBracket == start + 1) return null
  if (closeBracket + 1 >= end || text[closeBracket + 1] != '(') return null

  var parenDepth = 1
  var urlIdx = closeBracket + 2
  while (urlIdx < end) {
    val ch = text[urlIdx]
    if (ch == '\\' && urlIdx + 1 < end) {
      urlIdx += 2
      continue
    }
    if (ch == '(') {
      parenDepth++
    } else if (ch == ')') {
      parenDepth--
      if (parenDepth == 0) {
        val url = text.substring(closeBracket + 2, urlIdx).trim()
        if (url.isEmpty()) return null
        return ParsedLink(
          labelStart = start + 1,
          labelEnd = closeBracket,
          url = url,
          afterIndex = urlIdx + 1
        )
      }
    }
    urlIdx++
  }
  return null
}

private fun findClosingBackticks(text: String, start: Int, end: Int, tickCount: Int): Int {
  var i = start
  while (i < end) {
    if (text[i] == '`') {
      var run = 0
      while (i + run < end && text[i + run] == '`') run++
      if (run == tickCount) return i
      i += run
    } else {
      i++
    }
  }
  return -1
}

private fun canOpenDelimiter(
  text: String,
  index: Int,
  end: Int,
  delimLen: Int,
  isUnderscore: Boolean
): Boolean {
  val after = index + delimLen
  if (after >= end || text[after].isWhitespace()) return false
  if (isUnderscore && index > 0 && text[index - 1].isLetterOrDigit()) return false
  return true
}

private fun canCloseDelimiter(
  text: String,
  index: Int,
  end: Int,
  delimLen: Int,
  isUnderscore: Boolean
): Boolean {
  if (index <= 0 || text[index - 1].isWhitespace()) return false
  val after = index + delimLen
  if (isUnderscore && after < end && text[after].isLetterOrDigit()) return false
  return true
}

private fun findClosingDelimiter(
  text: String,
  start: Int,
  end: Int,
  delim: String,
  isUnderscore: Boolean
): Int {
  val len = delim.length
  val delimChar = delim[0]
  var i = start
  while (i <= end - len) {
    val ch = text[i]
    if (ch == '\\' && i + 1 < end) {
      i += 2
      continue
    }
    // Skip inline code spans so delimiters inside backticks cannot close an outer span.
    if (ch == '`') {
      var ticks = 0
      while (i + ticks < end && text[i + ticks] == '`') ticks++
      val closeTicks = findClosingBackticks(text, i + ticks, end, ticks)
      i = if (closeTicks != -1) closeTicks + ticks else i + ticks
      continue
    }
    if (text.regionMatches(i, delim, 0, len)) {
      // Avoid matching a 2-char `**` against the first two chars of a 3-char `***` when there's a
      // nested bold+italic or when looking for single `*` inside `**bold**`.
      val prevSame = i > start && text[i - 1] == delimChar
      val nextSame = i + len < end && text[i + len] == delimChar
      if (len == 1 && (prevSame || nextSame)) {
        var runEnd = i
        while (runEnd < end && text[runEnd] == delimChar) runEnd++
        i = runEnd
        continue
      }
      if (canCloseDelimiter(text, i, end, len, isUnderscore)) {
        return i
      }
    }
    i++
  }
  return -1
}

/**
 * Renders an inline-formatted Markdown string inside a real Compose [Text] node.
 *
 * Designed to be reused by assistant chat paragraphs, list items, table cells, and artifact
 * callouts.
 */
@Composable
internal fun InlineMarkdownText(
  text: String,
  style: TextStyle,
  color: Color,
  modifier: Modifier = Modifier,
  maxLines: Int = Int.MAX_VALUE
) {
  val codeBackground = MaterialTheme.colorScheme.surfaceContainerHighest
  val codeColor = MaterialTheme.colorScheme.primary
  val linkColor = MaterialTheme.colorScheme.primary
  val annotated = remember(text, codeBackground, codeColor, linkColor) {
    buildInlineMarkdownAnnotatedString(
      text = text,
      codeBackground = codeBackground,
      codeColor = codeColor,
      linkColor = linkColor
    )
  }
  Text(
    text = annotated,
    style = style,
    color = color,
    modifier = modifier,
    maxLines = maxLines,
    overflow = if (maxLines < Int.MAX_VALUE) TextOverflow.Ellipsis else TextOverflow.Clip
  )
}

/** Renders a full Nyx AI assistant message with structured Markdown blocks. */
@Composable
internal fun AssistantMarkdownContent(
  markdown: String,
  modifier: Modifier = Modifier,
  textColor: Color = MaterialTheme.colorScheme.onSurface
) {
  val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
  if (blocks.isEmpty()) return

  // Long-press to copy: the reply is text the user routinely wants to take elsewhere, and until
  // it was wrapped in a SelectionContainer nothing inside the bubble could be selected.
  SelectionContainer {
    Column(
      modifier = modifier,
      verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
      blocks.forEachIndexed { index, block ->
        when (block) {
          is MarkdownBlock.Heading -> HeadingBlock(
            block = block,
            textColor = textColor,
            isFirst = index == 0
          )

          is MarkdownBlock.Paragraph -> InlineMarkdownText(
            text = block.text,
            style = MaterialTheme.typography.bodyMedium,
            color = textColor
          )

          is MarkdownBlock.BulletList -> BulletListBlock(
            block = block,
            textColor = textColor
          )

          is MarkdownBlock.NumberedList -> NumberedListBlock(
            block = block,
            textColor = textColor
          )

          is MarkdownBlock.Blockquote -> BlockquoteBlock(block = block)

          is MarkdownBlock.CodeBlock -> CodeBlockCard(block = block)

          is MarkdownBlock.Table -> TableCard(
            block = block,
            textColor = textColor
          )

          MarkdownBlock.Divider -> HorizontalDivider(
            modifier = Modifier.padding(vertical = 2.dp),
            thickness = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
          )
        }
      }
    }
  }
}

@Composable
private fun HeadingBlock(
  block: MarkdownBlock.Heading,
  textColor: Color,
  isFirst: Boolean
) {
  val style = when (block.level) {
    1 -> MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
    2 -> MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
    else -> MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
  }
  val headingColor = if (block.level <= 3) {
    textColor
  } else {
    // Deep headings used to be the body colour at 88% alpha, which only cost contrast. The
    // quieter tone token says "sub-heading" without eroding legibility.
    MaterialTheme.colorScheme.onSurfaceVariant
  }
  InlineMarkdownText(
    text = block.text,
    style = style,
    color = headingColor,
    modifier = Modifier.padding(top = if (isFirst) 0.dp else 4.dp)
  )
}

@Composable
private fun BulletListBlock(
  block: MarkdownBlock.BulletList,
  textColor: Color
) {
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    block.items.forEach { item ->
      val visualIndent = (item.indent.coerceAtMost(4) * 14).dp
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(start = visualIndent),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        val bulletModifier = if (item.indent == 0) {
          Modifier
            .padding(top = 8.dp)
            .size(5.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary)
        } else {
          Modifier
            .padding(top = 8.dp)
            .size(5.dp)
            .border(
              width = 1.2.dp,
              color = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
              shape = CircleShape
            )
        }
        Box(modifier = bulletModifier)
        InlineMarkdownText(
          text = item.text,
          style = MaterialTheme.typography.bodyMedium,
          color = textColor,
          modifier = Modifier.weight(1f)
        )
      }
    }
  }
}

@Composable
private fun NumberedListBlock(
  block: MarkdownBlock.NumberedList,
  textColor: Color
) {
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    block.items.forEach { item ->
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
      ) {
        Text(
          text = "${item.number}.",
          style = MaterialTheme.typography.bodyMedium.copy(
            fontFamily = NyxMonoFont,
            fontWeight = FontWeight.Medium
          ),
          color = MaterialTheme.colorScheme.primary,
          // The prefix used to be a fixed dp width derived from the digit count, so at 200% font
          // scale "10." wrapped inside its own column. Letting the glyphs size the prefix keeps
          // the number whole at any scale.
          softWrap = false,
          maxLines = 1
        )
        InlineMarkdownText(
          text = item.text,
          style = MaterialTheme.typography.bodyMedium,
          color = textColor,
          modifier = Modifier.weight(1f)
        )
      }
    }
  }
}

@Composable
private fun BlockquoteBlock(block: MarkdownBlock.Blockquote) {
  val railColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
  Surface(
    modifier = Modifier.fillMaxWidth(),
    shape = RoundedCornerShape(
      topStart = 2.dp,
      bottomStart = 2.dp,
      topEnd = NyxRadius.chip,
      bottomEnd = NyxRadius.chip
    ),
    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.06f)
  ) {
    InlineMarkdownText(
      text = block.text,
      style = MaterialTheme.typography.bodyMedium,
      // Was the body colour at 90% alpha: the quote lost contrast for nothing, since the rail
      // and the tinted surface already say "this is a quote".
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier
        .fillMaxWidth()
        // The rail used to be a Row with IntrinsicSize.Min and a fillMaxHeight Box, which paid an
        // intrinsic measurement pass on every quote in the chat LazyColumn. Drawing it behind the
        // text costs nothing extra.
        .drawBehind {
          drawRect(
            color = railColor,
            size = Size(3.dp.toPx(), size.height)
          )
        }
        .padding(start = 13.dp, end = 10.dp, top = 8.dp, bottom = 8.dp)
    )
  }
}

@Composable
private fun CodeBlockCard(block: MarkdownBlock.CodeBlock) {
  val clipboardManager = LocalClipboardManager.current
  var copied by remember(block.code) { mutableStateOf(false) }

  LaunchedEffect(copied) {
    if (copied) {
      delay(1500)
      copied = false
    }
  }

  Surface(
    modifier = Modifier.fillMaxWidth(),
    shape = RoundedCornerShape(NyxRadius.control),
    color = MaterialTheme.colorScheme.surfaceContainerHighest,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
  ) {
    Column(modifier = Modifier.fillMaxWidth()) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.7f))
          .padding(start = 10.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
      ) {
        if (!block.language.isNullOrBlank()) {
          Surface(
            shape = RoundedCornerShape(NyxRadius.cell),
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
          ) {
            Text(
              text = block.language,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
            )
          }
        }
        Spacer(Modifier.weight(1f))
        IconButton(
          onClick = {
            clipboardManager.setText(AnnotatedString(block.code))
            copied = true
          },
        ) {
          Icon(
            imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
            contentDescription = if (copied) "Copied" else "Copy code",
            tint = if (copied) {
              MaterialTheme.colorScheme.primary
            } else {
              MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.size(15.dp)
          )
        }
      }
      HorizontalDivider(
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
      )
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState())
          .padding(horizontal = 12.dp, vertical = 10.dp)
      ) {
        Text(
          text = block.code,
          // No inline lineHeight here: the 18.sp literal was tighter than bodySmall's own 19.sp
          // token, so scaled-up code overlapped its own ascenders and descenders.
          style = MaterialTheme.typography.bodySmall.copy(fontFamily = NyxMonoFont),
          color = MaterialTheme.colorScheme.onSurface,
          softWrap = false
        )
      }
    }
  }
}

/**
 * Width of one Markdown table column, in dp, for [chars] characters of content at the current
 * [fontScale]. Shared with the assistant artifact table so both size their columns the same way.
 *
 * The width used to come from the character count alone (`chars * 7.5f + 24f`), so at 200% font
 * scale every cell needed twice the room it had been given and wrapped into a tower of single
 * words. Dividing by the font scale keeps roughly the same number of characters per line at any
 * scale, and the 120dp floor stops a short cell from collapsing to a per-character column.
 */
internal fun markdownColumnWidthDp(chars: Int, fontScale: Float): Dp =
  ((chars * 7.5f + 24f) / fontScale.coerceAtLeast(1f)).dp.coerceIn(120.dp, 200.dp)

@Composable
private fun TableCard(
  block: MarkdownBlock.Table,
  textColor: Color
) {
  if (block.headers.isEmpty()) return

  val fontScale = LocalDensity.current.fontScale
  val columnWidths = remember(block.headers, block.rows, fontScale) {
    block.headers.indices.map { col ->
      val maxChars = maxOf(
        block.headers[col].length,
        block.rows.maxOfOrNull { it.getOrElse(col) { "" }.length } ?: 0
      )
      markdownColumnWidthDp(maxChars, fontScale)
    }
  }
  // Hoisted so the affordance below the table can say whether there is anything left to scroll to.
  val scrollState = rememberScrollState()

  Surface(
    modifier = Modifier.fillMaxWidth(),
    shape = RoundedCornerShape(NyxRadius.control),
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
  ) {
    Column(modifier = Modifier.fillMaxWidth()) {
      BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val viewportWidth = maxWidth
        // `width(IntrinsicSize.Max)` sized this column — and every child inside it — with an
        // intrinsic measurement pass. Taking the widest of the columns and the card gives the rows
        // and dividers one concrete width to fill, so a narrow table no longer leaves a gap.
        val tableWidth = maxOf(
          columnWidths.fold(0.dp) { total, width -> total + width },
          viewportWidth
        )
        Column(
          modifier = Modifier
            .horizontalScroll(scrollState)
            .widthIn(min = viewportWidth)
            .width(tableWidth)
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            verticalAlignment = Alignment.CenterVertically
          ) {
            block.headers.forEachIndexed { col, header ->
              InlineMarkdownText(
                text = header,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = textColor,
                modifier = Modifier
                  .width(columnWidths[col])
                  .padding(horizontal = 10.dp, vertical = 8.dp)
              )
            }
          }

          block.rows.forEachIndexed { rowIndex, row ->
            HorizontalDivider(
              thickness = 0.5.dp,
              color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
            )
            val rowBg = if (rowIndex % 2 == 1) {
              MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.55f)
            } else {
              Color.Transparent
            }
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .background(rowBg),
              verticalAlignment = Alignment.CenterVertically
            ) {
              block.headers.indices.forEach { col ->
                InlineMarkdownText(
                  text = row.getOrElse(col) { "" },
                  style = MaterialTheme.typography.bodySmall,
                  color = textColor,
                  modifier = Modifier
                    .width(columnWidths[col])
                    .padding(horizontal = 10.dp, vertical = 7.dp)
                )
              }
            }
          }
        }
      }
      // The table scrolled sideways with no sign that it could: this only appears when there is
      // actually more table off-screen.
      if (scrollState.maxValue > 0) {
        Text(
          text = "Swipe sideways for more columns →",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
      }
    }
  }
}
