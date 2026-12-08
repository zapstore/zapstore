package dev.zapstore.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import dev.zapstore.iolite.Kinds
import dev.zapstore.iolite.decodeNaddr
import dev.zapstore.iolite.decodeNevent
import dev.zapstore.iolite.decodeNote
import dev.zapstore.iolite.decodeNpub
import dev.zapstore.iolite.decodeNprofile
import org.commonmark.ext.autolink.AutolinkExtension
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableHead
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.ext.task.list.items.TaskListItemMarker
import org.commonmark.ext.task.list.items.TaskListItemsExtension
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.ThematicBreak
import org.commonmark.parser.Parser
import org.commonmark.node.Text as TextNode

/** One rendered piece of a Markdown document. */
sealed interface MdBlock {
    /** Paragraph, heading (level 1–6), or list item (with [marker]). [indent] counts list nesting; [quote] counts blockquote depth. */
    data class Prose(
        val text: AnnotatedString,
        val heading: Int = 0,
        val marker: String? = null,
        val indent: Int = 0,
        val quote: Int = 0,
    ) : MdBlock

    data class CodeBlock(val code: String, val quote: Int = 0) : MdBlock

    data class Table(val header: List<AnnotatedString>, val rows: List<List<AnnotatedString>>, val align: List<TextAlign>) : MdBlock

    data class Picture(val url: String, val alt: String, val quote: Int = 0) : MdBlock

    data object Rule : MdBlock
}

/**
 * GitHub-flavored Markdown: CommonMark plus tables, strikethrough, task lists and bare-URL
 * autolinks, with `:shortcode:` emoji. Http and https links open. A `npub`, `nprofile`, `naddr`,
 * `nevent`, `note` (with an optional `nostr:` prefix), or a hashtag becomes a link too. Raw HTML
 * is reduced to its text, `<br>` and `<img>`.
 */
object ZapMarkdown {
    private val parser: Parser = Parser.builder()
        .extensions(
            listOf(
                TablesExtension.create(),
                StrikethroughExtension.create(),
                TaskListItemsExtension.create(),
                AutolinkExtension.create(),
            ),
        )
        .build()

    private data class CacheKey(val value: String, val codeBackground: Color, val linkColor: Color)

    private val cache = object : LinkedHashMap<CacheKey, List<MdBlock>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, List<MdBlock>>?): Boolean = size > 64
    }
    private val htmlTag = Regex("<[^>]+>")
    private val htmlBreak = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
    private val htmlImage = Regex("<img\\b[^>]*\\bsrc\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>", RegexOption.IGNORE_CASE)
    private val htmlAlt = Regex("\\balt\\s*=\\s*[\"']([^\"']*)[\"']", RegexOption.IGNORE_CASE)
    /** A web URL whose path ends in a known image extension. */
    private val imageUrl = Regex("""^https?://[^\s?#]+\.(?:jpe?g|png|gif|webp|avif)(?:[?#]\S*)?$""", RegexOption.IGNORE_CASE)

    /**
     * A NIP-19 token, optionally prefixed with `nostr:`, or a hashtag. The token is group 1 and the
     * hashtag text, without `#`, is group 2. Neither matches inside a word or a code span.
     */
    private val inlineEntity = Regex(
        """(?<![A-Za-z0-9])(?:nostr:)?((?:npub|nprofile|naddr|nevent|note)1[02-9ac-hj-np-z]+)|(?<![A-Za-z0-9_])#([A-Za-z0-9_]+)""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Blocks for [value]. Link taps go to [onOpenUrl]. A `npub` or `nprofile` reads as `@name` (profile
     * names by hex pubkey in [mentions]), or `@npub1abc…wxyz` until the name is known; a note, app, stack
     * or other address reads as that word, so a raw token never shows. Results with neither a callback nor
     * [mentions] are cached.
     */
    fun blocks(
        value: String,
        onOpenUrl: ((String) -> Unit)? = null,
        mentions: Map<String, String>? = null,
        codeBackground: Color = ZapSurface2,
        linkColor: Color = ZapActionText,
    ): List<MdBlock> {
        val cacheable = onOpenUrl == null && mentions == null
        val key = if (cacheable) CacheKey(value, codeBackground, linkColor) else null
        if (key != null) synchronized(cache) { cache[key] }?.let { return it }
        val out = mutableListOf<MdBlock>()
        Walker(onOpenUrl, mentions, codeBackground, linkColor, out).blocks(parser.parse(value), indent = 0, quote = 0)
        if (key != null) synchronized(cache) { cache[key] = out }
        return out
    }

    /** Hex pubkeys of every `npub` and `nprofile` in [value], for loading the profiles that name them. */
    fun mentionedPubkeys(value: String): Set<String> = inlineEntity.findAll(value)
        .mapNotNull { match -> match.groups[1]?.value?.lowercase()?.let { it.decodeNpub() ?: it.decodeNprofile() } }
        .toSet()

    /** [value] as plain text on one string, for a preview line: links read as their label, nothing opens. */
    fun plain(value: String, mentions: Map<String, String>? = null): String = parse(value, mentions = mentions).text

    /** The whole document as one string: blocks separated by a blank line, list items by a line break. */
    fun parse(
        value: String,
        onOpenUrl: ((String) -> Unit)? = null,
        mentions: Map<String, String>? = null,
        codeBackground: Color = ZapSurface2,
        linkColor: Color = ZapActionText,
    ): AnnotatedString = buildAnnotatedString {
        var previous: MdBlock? = null
        for (block in blocks(value, onOpenUrl, mentions, codeBackground, linkColor)) {
            if (block is MdBlock.Picture && block.alt.isBlank()) continue
            if (previous != null) {
                val bothItems = block is MdBlock.Prose && block.marker != null && previous is MdBlock.Prose && previous.marker != null
                append(if (bothItems) "\n" else "\n\n")
            }
            when (block) {
                is MdBlock.Prose -> {
                    block.marker?.let { append(it); append("  ") }
                    if (block.heading > 0) withStyle(headingStyle(block.heading)) { append(block.text) } else append(block.text)
                }
                is MdBlock.CodeBlock -> append(block.code)
                is MdBlock.Table -> append((listOf(block.header) + block.rows).joinToString("\n") { row -> row.joinToString(" · ") })
                is MdBlock.Picture -> append(block.alt)
                MdBlock.Rule -> append("—")
            }
            previous = block
        }
    }

    internal fun headingStyle(level: Int) = SpanStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = headingSize(level),
        letterSpacing = (-0.016).em,
    )

    private fun headingSize(level: Int): TextUnit = when (level) {
        1 -> 25.5.sp
        2 -> 22.25.sp
        3 -> 19.sp
        4 -> 17.sp
        else -> 14.75.sp
    }

    private class Walker(
        val onOpenUrl: ((String) -> Unit)?,
        val mentions: Map<String, String>?,
        val codeBackground: Color,
        val linkColor: Color,
        val out: MutableList<MdBlock>,
    ) {
        fun blocks(parent: Node, indent: Int, quote: Int) {
            var node = parent.firstChild
            while (node != null) {
                block(node, indent, quote)
                node = node.next
            }
        }

        fun block(node: Node, indent: Int, quote: Int) {
            when (node) {
                is Heading -> out += MdBlock.Prose(inline(node), heading = node.level, indent = indent, quote = quote)
                is Paragraph -> paragraph(node, indent, quote)
                is BlockQuote -> blocks(node, indent, quote + 1)
                is BulletList -> items(node, indent, quote) { _, item -> taskMarker(item) ?: "•" }
                is OrderedList -> {
                    val start = node.markerStartNumber ?: 1
                    items(node, indent, quote) { index, item -> taskMarker(item) ?: "${start + index}." }
                }
                is FencedCodeBlock -> out += MdBlock.CodeBlock(node.literal.trimEnd('\n'), quote)
                is IndentedCodeBlock -> out += MdBlock.CodeBlock(node.literal.trimEnd('\n'), quote)
                is ThematicBreak -> out += MdBlock.Rule
                is TableBlock -> table(node)
                is HtmlBlock -> html(node.literal, indent, quote)
                else -> blocks(node, indent, quote)
            }
        }

        fun paragraph(node: Paragraph, indent: Int, quote: Int, marker: String? = null) {
            val children = generateSequence(node.firstChild) { it.next }.toList()
            if (children.none { pictureOf(it, quote) != null }) {
                out += MdBlock.Prose(inline(node), marker = marker, indent = indent, quote = quote)
                return
            }
            var nextMarker = marker
            val segment = mutableListOf<Node>()
            fun flush() {
                if (segment.isEmpty()) return
                val text = buildAnnotatedString { segment.forEach { appendInline(it, linkify = true) } }.trimWhitespace()
                segment.clear()
                if (text.isNotEmpty()) {
                    out += MdBlock.Prose(text, marker = nextMarker, indent = indent, quote = quote)
                    nextMarker = null
                }
            }
            children.forEach { child ->
                val picture = pictureOf(child, quote)
                if (picture != null) {
                    flush()
                    out += picture
                } else {
                    segment += child
                }
            }
            flush()
        }

        private fun pictureOf(node: Node, quote: Int): MdBlock.Picture? = when (node) {
            is Image -> node.destination.trim().takeIf(::isHttpUrl)?.let { MdBlock.Picture(it, plainText(node), quote) }
            is Link -> {
                val url = node.destination.trim()
                if (isHttpUrl(url) && imageUrl.matches(url) && plainText(node).trim() == url) {
                    MdBlock.Picture(url, "", quote)
                } else {
                    null
                }
            }
            else -> null
        }

        fun items(list: Node, indent: Int, quote: Int, marker: (Int, ListItem) -> String) {
            var item = list.firstChild
            var index = 0
            while (item != null) {
                if (item is ListItem) {
                    val label = marker(index, item)
                    var child = item.firstChild
                    var first = true
                    while (child != null) {
                        if (child is TaskListItemMarker) {
                            child = child.next
                            continue
                        }
                        when {
                            first && child is Paragraph -> paragraph(child, indent, quote, label)
                            first -> {
                                out += MdBlock.Prose(AnnotatedString(""), marker = label, indent = indent, quote = quote)
                                block(child, indent + 1, quote)
                            }
                            else -> block(child, indent + 1, quote)
                        }
                        first = false
                        child = child.next
                    }
                    if (first) out += MdBlock.Prose(AnnotatedString(""), marker = label, indent = indent, quote = quote)
                    index++
                }
                item = item.next
            }
        }

        fun taskMarker(item: ListItem): String? {
            val marker = item.firstChild?.firstChild as? TaskListItemMarker ?: item.firstChild as? TaskListItemMarker ?: return null
            return if (marker.isChecked) "☑" else "☐"
        }

        fun table(node: TableBlock) {
            val header = mutableListOf<AnnotatedString>()
            val rows = mutableListOf<List<AnnotatedString>>()
            val align = mutableListOf<TextAlign>()
            var section = node.firstChild
            while (section != null) {
                var row = section.firstChild
                while (row != null) {
                    if (row is TableRow) {
                        val cells = generateSequence(row.firstChild) { it.next }.filterIsInstance<TableCell>().toList()
                        if (section is TableHead) {
                            header += cells.map { inline(it) }
                            align += cells.map {
                                when (it.alignment) {
                                    TableCell.Alignment.CENTER -> TextAlign.Center
                                    TableCell.Alignment.RIGHT -> TextAlign.End
                                    else -> TextAlign.Start
                                }
                            }
                        } else {
                            rows += cells.map { inline(it) }
                        }
                    }
                    row = row.next
                }
                section = section.next
            }
            out += MdBlock.Table(header, rows, align)
        }

        fun html(literal: String, indent: Int, quote: Int) {
            htmlImage.findAll(literal).forEach { match ->
                val url = match.groupValues[1]
                val alt = htmlAlt.find(match.value)?.groupValues?.get(1).orEmpty()
                if (isHttpUrl(url)) out += MdBlock.Picture(url, alt, quote)
            }
            val text = htmlBreak.replace(literal, "\n").replace(htmlTag, "").let(::decodeEntities).trim()
            if (text.isNotEmpty()) out += MdBlock.Prose(AnnotatedString(Emoji.replace(text)), indent = indent, quote = quote)
        }

        fun inline(parent: Node): AnnotatedString = buildAnnotatedString { appendChildren(parent, linkify = true) }

        fun AnnotatedString.Builder.appendChildren(parent: Node, linkify: Boolean) {
            var node = parent.firstChild
            while (node != null) {
                appendInline(node, linkify)
                node = node.next
            }
        }

        fun AnnotatedString.Builder.appendInline(node: Node, linkify: Boolean) {
            when (node) {
                is TextNode -> appendPlain(node.literal, linkify)
                is TaskListItemMarker -> Unit
                is SoftLineBreak -> append(' ')
                is HardLineBreak -> append('\n')
                is Code -> withStyle(SpanStyle(background = codeBackground, fontFeatureSettings = "tnum")) { append(node.literal) }
                is Emphasis -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { appendChildren(node, linkify) }
                is StrongEmphasis -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { appendChildren(node, linkify) }
                is Strikethrough -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { appendChildren(node, linkify) }
                is Link -> link(node.destination) { appendChildren(node, linkify = false) }
                is Image -> link(node.destination) { append(plainText(node).ifBlank { node.destination }) }
                is HtmlInline -> if (htmlBreak.matches(node.literal)) append('\n')
                else -> appendChildren(node, linkify)
            }
        }

        /** Text, with NIP-19 tokens and hashtags turned into links when [linkify] is set. */
        fun AnnotatedString.Builder.appendPlain(literal: String, linkify: Boolean) {
            if (!linkify) {
                append(Emoji.replace(literal))
                return
            }
            var cursor = 0
            inlineEntity.findAll(literal).forEach { match ->
                val token = match.groups[1]?.value
                val tag = match.groups[2]?.value
                val href = token?.let(DeepLink::nip19Href) ?: tag?.let(DeepLink::hashtagHref)
                if (href == null) return@forEach
                append(Emoji.replace(literal.substring(cursor, match.range.first)))
                link(href) { append(token?.let(::mentionLabel) ?: match.value) }
                cursor = match.range.last + 1
            }
            if (cursor < literal.length) append(Emoji.replace(literal.substring(cursor)))
        }

        /**
         * What a NIP-19 token reads as: `@name` for a profile (`@npub1abc…wxyz` until the name is known),
         * and a plain word for a note, an app, a stack or any other address. Never the raw token.
         */
        fun mentionLabel(token: String): String? {
            val lower = token.lowercase()
            val pubkey = lower.decodeNpub() ?: lower.decodeNprofile()
            if (pubkey != null) {
                val name = mentions?.get(pubkey)?.trim()?.takeIf { it.isNotEmpty() }
                return "@" + (name ?: "${lower.take(12)}…${lower.takeLast(4)}")
            }
            lower.decodeNaddr()?.let { addr ->
                return when (addr.kind) {
                    Kinds.App -> "app"
                    Kinds.AppStack -> "stack"
                    else -> "post"
                }
            }
            return if (lower.decodeNote() != null || lower.decodeNevent() != null) "note" else null
        }

        fun AnnotatedString.Builder.link(url: String, content: AnnotatedString.Builder.() -> Unit) {
            if (!isHttpUrl(url)) {
                content()
                return
            }
            withLink(
                LinkAnnotation.Url(
                    url = url,
                    styles = TextLinkStyles(style = SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)),
                    linkInteractionListener = onOpenUrl?.let { callback ->
                        LinkInteractionListener { link -> (link as? LinkAnnotation.Url)?.url?.takeIf(::isHttpUrl)?.let(callback) }
                    },
                ),
            ) { content() }
        }

        fun plainText(node: Node): String = buildString {
            fun walk(n: Node) {
                if (n is TextNode) append(n.literal)
                var child = n.firstChild
                while (child != null) {
                    walk(child)
                    child = child.next
                }
            }
            walk(node)
        }
    }

    private fun AnnotatedString.trimWhitespace(): AnnotatedString {
        var start = 0
        var end = length
        while (start < end && this[start].isWhitespace()) start++
        while (end > start && this[end - 1].isWhitespace()) end--
        return if (start == 0 && end == length) this else subSequence(start, end)
    }

    private fun decodeEntities(text: String): String = text
        .replace("&nbsp;", " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&amp;", "&")
}

@Composable
fun MarkdownText(
    value: String,
    color: Color = MaterialTheme.colorScheme.onSurface,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    onOpenUrl: ((String) -> Unit)? = null,
    /** Profile names by hex pubkey; when given, a `npub` or `nprofile` reads as `@name`. */
    mentions: Map<String, String>? = null,
    collapsible: Boolean = false,
    collapsedMaxHeight: Dp = 140.dp,
    fadeColor: Color = ZapTheme.colors.canvas,
    modifier: Modifier = Modifier,
) {
    val colors = ZapTheme.colors
    if (maxLines != Int.MAX_VALUE) {
        val annotated = remember(value, onOpenUrl, mentions, colors.surface2, colors.actionText) {
            ZapMarkdown.parse(value, onOpenUrl, mentions, colors.surface2, colors.actionText)
        }
        Text(annotated, color = color, style = style, maxLines = maxLines, overflow = overflow, modifier = modifier)
        return
    }
    val blocks = remember(value, onOpenUrl, mentions, colors.surface2, colors.actionText) {
        ZapMarkdown.blocks(value, onOpenUrl, mentions, colors.surface2, colors.actionText)
    }
    if (!collapsible) {
        MarkdownBlocks(blocks, color, style, onOpenUrl, modifier)
        return
    }

    var expanded by remember(value) { mutableStateOf(false) }
    var overflows by remember(value) { mutableStateOf(false) }
    val limitPx = with(LocalDensity.current) { collapsedMaxHeight.roundToPx() }

    Box(modifier = modifier.fillMaxWidth()) {
        Box(
            Modifier
                .fillMaxWidth()
                .then(if (expanded) Modifier else Modifier.heightIn(max = collapsedMaxHeight))
                .clipToBounds(),
        ) {
            MarkdownBlocks(
                blocks,
                color,
                style,
                onOpenUrl,
                Modifier
                    .wrapContentHeight(Alignment.Top, unbounded = true)
                    .onSizeChanged { if (!expanded) overflows = it.height > limitPx },
            )
        }

        if (!expanded && overflows) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(56.dp)
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0f to fadeColor.copy(alpha = 0f),
                                0.45f to fadeColor.copy(alpha = 0.85f),
                                1f to fadeColor,
                            ),
                        ),
                    ),
                contentAlignment = Alignment.BottomCenter,
            ) {
                Text(
                    text = stringResource(R.string.read_more),
                    color = colors.text,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier
                        .clip(RoundedCornerShape(ZapRadius.full))
                        .background(colors.surface2)
                        .clickable { expanded = true }
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                )
            }
        }
    }
}

@Composable
private fun MarkdownBlocks(
    blocks: List<MdBlock>,
    color: Color,
    style: TextStyle,
    onOpenUrl: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = ZapTheme.colors
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ZapSpacing.space2)) {
        blocks.forEach { block ->
            when (block) {
                is MdBlock.Prose -> Quoted(block.quote) { ProseBlock(block, color, style) }
                is MdBlock.CodeBlock -> Quoted(block.quote) {
                    Text(
                        block.code,
                        color = colors.text,
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        softWrap = false,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(ZapRadius.sm))
                            .background(colors.surface2)
                            .horizontalScroll(rememberScrollState())
                            .padding(ZapSpacing.space3),
                    )
                }
                is MdBlock.Table -> TableBlockView(block, color, style)
                is MdBlock.Picture -> Quoted(block.quote) {
                    AsyncImage(
                        model = block.url,
                        contentDescription = block.alt.ifBlank { null },
                        contentScale = ContentScale.Fit,
                        alignment = Alignment.CenterStart,
                        modifier = Modifier
                            .heightIn(max = 240.dp)
                            .clip(RoundedCornerShape(ZapRadius.sm))
                            .then(if (onOpenUrl != null) Modifier.clickable { onOpenUrl(block.url) } else Modifier),
                    )
                }
                MdBlock.Rule -> HorizontalDivider(color = colors.line, modifier = Modifier.padding(vertical = ZapSpacing.space1))
            }
        }
    }
}

@Composable
private fun Quoted(depth: Int, content: @Composable () -> Unit) {
    if (depth == 0) {
        content()
        return
    }
    val barColor = ZapTheme.colors.lineStrong
    Row(Modifier.height(IntrinsicSize.Min)) {
        repeat(depth) {
            Box(Modifier.width(3.dp).fillMaxHeight().background(barColor, RoundedCornerShape(ZapRadius.bar)))
            Box(Modifier.width(ZapSpacing.space3))
        }
        Box(Modifier.weight(1f)) { content() }
    }
}

@Composable
private fun ProseBlock(block: MdBlock.Prose, color: Color, style: TextStyle) {
    val textColor = if (block.heading > 0) ZapTheme.colors.text else color
    val textStyle = if (block.heading > 0) style.merge(TextStyle(fontWeight = FontWeight.SemiBold, fontSize = ZapMarkdown.headingStyle(block.heading).fontSize)) else style
    val marker = block.marker
    if (marker == null) {
        Text(block.text, color = textColor, style = textStyle, modifier = Modifier.padding(start = 20.dp * block.indent))
        return
    }
    Row(Modifier.padding(start = 20.dp * block.indent)) {
        Text(marker, color = textColor, style = textStyle, modifier = Modifier.widthIn(min = 20.dp))
        Text(block.text, color = textColor, style = textStyle, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun TableBlockView(block: MdBlock.Table, color: Color, style: TextStyle) {
    val colors = ZapTheme.colors
    val columns = block.header.size
    val widths = remember(block) {
        (0 until columns).map { col ->
            val longest = (listOf(block.header) + block.rows).maxOf { row -> row.getOrNull(col)?.length ?: 0 }
            (longest * 8 + 24).coerceIn(64, 240).dp
        }
    }
    Column(
        Modifier
            .clip(RoundedCornerShape(ZapRadius.sm))
            .background(colors.surface1)
            .horizontalScroll(rememberScrollState()),
    ) {
        (listOf(block.header) + block.rows).forEachIndexed { rowIndex, row ->
            if (rowIndex > 0) HorizontalDivider(color = colors.line, modifier = Modifier.width(widths.fold(0.dp) { a, b -> a + b }))
            Row {
                (0 until columns).forEach { col ->
                    Text(
                        row.getOrNull(col) ?: AnnotatedString(""),
                        color = if (rowIndex == 0) colors.text else color,
                        style = if (rowIndex == 0) style.merge(TextStyle(fontWeight = FontWeight.SemiBold)) else style,
                        textAlign = block.align.getOrNull(col) ?: TextAlign.Start,
                        modifier = Modifier.width(widths[col]).padding(horizontal = ZapSpacing.space3, vertical = ZapSpacing.space2),
                    )
                }
            }
        }
    }
}
