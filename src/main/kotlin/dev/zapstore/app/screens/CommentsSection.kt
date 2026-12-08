package dev.zapstore.app.screens

import dev.zapstore.app.components.rememberSharer
import dev.zapstore.app.components.resolvedName
import dev.zapstore.app.components.rememberCopier
import dev.zapstore.iolite.neventOf
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.zapstore.app.MarkdownText
import dev.zapstore.app.R
import dev.zapstore.app.ZapRadius
import dev.zapstore.app.ZapSize
import dev.zapstore.app.ZapSpacing
import dev.zapstore.app.ZapTheme
import dev.zapstore.app.components.ProfileImage
import dev.zapstore.app.components.StatusText
import dev.zapstore.app.components.VersionPill
import dev.zapstore.app.components.ZapButton
import dev.zapstore.app.components.ZapButtonStyle
import dev.zapstore.app.components.ZapIconButton
import dev.zapstore.app.components.shortDisplayName
import dev.zapstore.iolite.CommentRecord
import dev.zapstore.iolite.ProfileRecord
import dev.zapstore.iolite.ZapRecord

/*
 * The comments of an app or a stack, laid out as the Flutter app (master) lays them out: one wide
 * "Add Comment" button that opens a sheet, a card per comment with its replies indented under it on a
 * coloured line, and a Reply link on each card while signed in. A zap that carries a note is listed
 * among them; the rest stay in the zap row.
 */

/** The line and tint of a reply, by depth. Same hues as the Flutter app. */
private val ThreadColors = listOf(0xFF6366F1, 0xFF8B5CF6, 0xFFA855F7, 0xFFD946EF, 0xFFEC4899).map(::Color)

private val CardShape = RoundedCornerShape(ZapRadius.md)

/** What a sheet is writing: a new comment on the page's subject, or a reply to [parent]. */
internal data class CommentDraft(val parent: CommentRecord? = null, val parentAuthor: ProfileRecord? = null)

/** The wide button under the header that opens the comment sheet. */
@Composable
internal fun AddCommentButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    ZapButton(
        text = stringResource(R.string.add_comment),
        onClick = onClick,
        style = ZapButtonStyle.Tonal,
        icon = R.drawable.ic_add_comment,
        modifier = modifier.fillMaxWidth().testTag("addComment"),
    )
}

/** A root comment with its replies under it, or one zap with a note: what the list holds per item. */
@Composable
internal fun FeedBlock(
    block: List<FeedEntry>,
    profiles: Map<String, ProfileRecord>,
    replyable: Boolean,
    onReply: (CommentRecord) -> Unit,
    onOpenUrl: (String) -> Unit,
    onAuthorClick: (String) -> Unit,
    modifier: Modifier = Modifier,
    /** The event id of a comment to bring into view when it is in this block; [onFocused] follows. */
    focusComment: String? = null,
    onFocused: () -> Unit = {},
) {
    val mentions = remember(profiles) { profiles.mapNotNull { (key, record) -> resolvedName(record)?.let { key to it } }.toMap() }
    // Comments whose replies are folded away; the thread stays as the person left it through scrolling and rotation.
    var folded by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    // A comment to bring into view is never left under a fold.
    if (focusComment != null && block.any { it is FeedEntry.Comment && it.comment.eventId == focusComment }) {
        LaunchedEffect(focusComment) { folded = emptyList() }
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        var hiddenBelow: Int? = null
        block.forEachIndexed { index, entry ->
            // Everything deeper than a folded comment, up to the next one level with it or above, is not drawn.
            val cut = hiddenBelow
            if (entry is FeedEntry.Comment) {
                if (cut != null && entry.depth > cut) return@forEachIndexed
                hiddenBelow = null
            }
            when (entry) {
                is FeedEntry.Comment -> {
                    val replies = block.drop(index + 1).takeWhile { it is FeedEntry.Comment && it.depth > entry.depth }.size
                    val isFolded = replies > 0 && entry.comment.eventId in folded
                    if (isFolded) hiddenBelow = entry.depth
                    val bringIntoView = remember { BringIntoViewRequester() }
                    val focused = focusComment != null && entry.comment.eventId == focusComment
                    if (focused) LaunchedEffect(focusComment) {
                        bringIntoView.bringIntoView()
                        onFocused()
                    }
                    CommentCard(
                        comment = entry.comment,
                        author = profiles[entry.comment.pubkey],
                        depth = entry.depth,
                        onOpenUrl = onOpenUrl,
                        onAuthorClick = onAuthorClick,
                        onReply = if (replyable) ({ onReply(entry.comment) }) else null,
                        mentions = mentions,
                        replies = replies,
                        folded = isFolded,
                        onToggleFold = {
                            val id = entry.comment.eventId
                            folded = if (id in folded) folded - id else folded + id
                        },
                        modifier = Modifier.bringIntoViewRequester(bringIntoView),
                    )
                }
                is FeedEntry.Zap -> ZapNoteCard(entry.zap, profiles[entry.zap.pubkey], onOpenUrl, onAuthorClick, mentions = mentions)
            }
        }
    }
}

/** A tappable card that signs in with Amber: what signing in lets the person do, then a chevron. */
@Composable
internal fun SignInPrompt(message: String, social: SocialUi, onSignIn: () -> Unit, modifier: Modifier = Modifier) {
    val colors = ZapTheme.colors
    Column(modifier.testTag("signInPrompt"), verticalArrangement = Arrangement.spacedBy(ZapSpacing.space2)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ZapSpacing.space3),
            modifier = Modifier
                .fillMaxWidth()
                .clip(CardShape)
                .background(colors.surface3)
                .clickable(enabled = !social.signingIn, role = Role.Button, onClick = onSignIn)
                .padding(ZapSpacing.space4)
                .testTag("signInPromptRow"),
        ) {
            if (social.signingIn) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = colors.actionText)
            } else {
                Icon(painterResource(R.drawable.ic_login), contentDescription = null, tint = colors.actionText, modifier = Modifier.size(20.dp))
            }
            Text(message, color = colors.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = colors.text3, modifier = Modifier.size(20.dp))
        }
        social.signInError?.let { StatusText(it, Modifier.testTag("signInError")) }
    }
}

/**
 * The sheet for a comment or a reply: a title with a close button, the comment being answered (for a
 * reply), then either the sign-in prompt or a four-line field, and one full-width post button. It closes
 * itself once [SocialUi.posted] moves.
 */
@Composable
internal fun CommentSheet(
    title: String,
    hint: String,
    signInMessage: String,
    postLabel: String,
    social: SocialUi,
    onPost: (String) -> Unit,
    onSignIn: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    preview: String? = null,
    /** The release a new comment is tied to, shown beside the title; null when it is about the whole app. */
    titleVersion: String? = null,
) {
    val text = rememberTextFieldState()
    val opened = remember { social.posted }
    LaunchedEffect(social.posted) { if (social.posted != opened) onDismiss() }
    ZapSheet(onDismiss) {
        Column(
            verticalArrangement = Arrangement.spacedBy(ZapSpacing.space4),
            modifier = modifier
                .fillMaxWidth()
                .padding(start = ZapSpacing.space5, end = ZapSpacing.space5, bottom = ZapSpacing.space5)
                .testTag("commentSheet"),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(ZapSpacing.space2)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ZapSpacing.space2),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    titleVersion?.let { VersionPill(it, Modifier.testTag("commentSheetVersion")) }
                }
                ZapIconButton(
                    icon = R.drawable.ic_close,
                    contentDescription = stringResource(R.string.close),
                    onClick = onDismiss,
                    style = ZapButtonStyle.Ghost,
                    modifier = Modifier.testTag("closeCommentSheet"),
                )
            }
            preview?.let { ParentPreview(it) }
            if (social.signedIn) {
                ZapTextArea(
                    state = text,
                    placeholder = hint,
                    minLines = 4,
                    maxLines = 4,
                    autofocus = true,
                    modifier = Modifier.fillMaxWidth().testTag("commentField"),
                )
                social.error?.let { StatusText(it, Modifier.testTag("commentError")) }
            } else {
                SignInPrompt(signInMessage, social, onSignIn)
            }
            ZapButton(
                text = postLabel,
                onClick = { onPost(text.text.toString()) },
                enabled = social.signedIn && text.text.isNotBlank() && !social.posting,
                loading = social.posting,
                modifier = Modifier.fillMaxWidth().height(ZapSize.controlLarge).testTag("postComment"),
            )
        }
    }
}

/** The comment a reply answers, quoted on a line: the first three lines of it. */
@Composable
private fun ParentPreview(content: String) {
    val colors = ZapTheme.colors
    Text(
        content,
        color = colors.text2,
        style = MaterialTheme.typography.bodySmall,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(ZapRadius.sm))
            .background(colors.surface3.copy(alpha = 0.5f))
            .drawBehind { drawRect(colors.text3, size = Size(3.dp.toPx(), size.height)) }
            .padding(start = ZapSpacing.space3 + 3.dp, end = ZapSpacing.space3, top = ZapSpacing.space3, bottom = ZapSpacing.space3)
            .testTag("replyPreview"),
    )
}

/**
 * A comment as a card: avatar, name, the version it was written on (top-level only), the date, the
 * text, then Reply while signed in. A reply sits [depth] steps in, on a coloured line, with a tinted card.
 */
@Composable
internal fun CommentCard(
    comment: CommentRecord,
    author: ProfileRecord?,
    onOpenUrl: (String) -> Unit,
    onAuthorClick: (String) -> Unit,
    modifier: Modifier = Modifier,
    depth: Int = 0,
    onReply: (() -> Unit)? = null,
    /** Profile names by hex pubkey, for `@name` where the text mentions someone. */
    mentions: Map<String, String>? = null,
    /** How many comments sit under this one, at any depth; the card offers to fold them when there are some. */
    replies: Int = 0,
    folded: Boolean = false,
    onToggleFold: () -> Unit = {},
) {
    val colors = ZapTheme.colors
    val reply = depth > 0
    val thread = ThreadColors[(depth - 1).coerceAtLeast(0) % ThreadColors.size]
    val name = shortDisplayName(comment.pubkey, author)
    var menu by remember { mutableStateOf(false) }
    val copy = rememberCopier()
    val share = rememberSharer()
    val haptics = LocalHapticFeedback.current
    val nevent = remember(comment.eventId, comment.pubkey) { neventOf(comment.eventId, comment.pubkey) }
    val link = remember(nevent) { nevent?.let { "https://njump.me/$it" } }
    Box(modifier.fillMaxWidth().padding(start = 12.dp * depth).testTag("commentDepth:${comment.eventId}:$depth")) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(ZapSpacing.space2),
            modifier = Modifier
                .fillMaxWidth()
                .clip(CardShape)
                .background(if (reply) thread.copy(alpha = 0.08f) else colors.surface1)
                .then(if (reply) Modifier.drawBehind { drawRect(thread, size = Size(3.dp.toPx(), size.height)) } else Modifier.border(1.dp, colors.line, CardShape))
                .pointerInput(comment.eventId) {
                    detectTapGestures(onLongPress = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        menu = true
                    })
                }
                .padding(start = if (reply) ZapSpacing.space3 + 3.dp else ZapSpacing.space3, top = ZapSpacing.space3, end = ZapSpacing.space3, bottom = ZapSpacing.space3)
                .testTag("comment:${comment.eventId}"),
        ) {
            CommentAvatar(comment.pubkey, author, name, if (reply) 28.dp else 32.dp, onAuthorClick)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            name,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (!reply) {
                            comment.version?.let { version ->
                                Text(stringResource(R.string.comment_on_version), color = colors.text3, style = MaterialTheme.typography.bodySmall)
                                VersionPill(version, Modifier.testTag("commentVersion:${comment.eventId}"))
                            }
                        }
                    }
                    Text(agoLabel(comment.createdAt), color = colors.text3, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                }
                MarkdownText(value = comment.content, color = colors.text2, style = MaterialTheme.typography.bodyMedium, onOpenUrl = onOpenUrl, mentions = mentions)
                if (onReply != null || replies > 0) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        onReply?.let { ReplyLink(it, Modifier.testTag("reply:${comment.eventId}")) }
                        Spacer(Modifier.weight(1f))
                        if (replies > 0) FoldLink(replies, folded, onToggleFold, Modifier.testTag("fold:${comment.eventId}"))
                    }
                }
            }
        }
        // Long press: the text, a link to the comment, or the share sheet.
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = colors.elevated) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.comment_copy_text)) },
                onClick = {
                    menu = false
                    copy(name, comment.content)
                },
                modifier = Modifier.testTag("commentCopyText"),
            )
            nevent?.let {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.comment_copy_nevent)) },
                    onClick = {
                        menu = false
                        copy(name, it)
                    },
                    modifier = Modifier.testTag("commentCopyNeventItem"),
                )
            }
            link?.let {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.comment_copy_link)) },
                    onClick = {
                        menu = false
                        copy(name, it)
                    },
                    modifier = Modifier.testTag("commentCopyLink"),
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.action_share)) },
                onClick = {
                    menu = false
                    share(listOfNotNull(comment.content, link).joinToString("\n\n"), name)
                },
                modifier = Modifier.testTag("commentShare"),
            )
        }
    }
}

/**
 * A zap that came with a note, in the same card as a comment: the amount sits by the name, the note under it.
 */
@Composable
internal fun ZapNoteCard(
    zap: ZapRecord,
    author: ProfileRecord?,
    onOpenUrl: (String) -> Unit,
    onAuthorClick: (String) -> Unit,
    modifier: Modifier = Modifier,
    mentions: Map<String, String>? = null,
) {
    val colors = ZapTheme.colors
    val name = shortDisplayName(zap.pubkey, author)
    Row(
        horizontalArrangement = Arrangement.spacedBy(ZapSpacing.space2),
        modifier = modifier
            .fillMaxWidth()
            .clip(CardShape)
            .background(colors.surface1)
            .border(1.dp, colors.line, CardShape)
            .padding(ZapSpacing.space3)
            .testTag("zapEntry:${zap.eventId}"),
    ) {
        CommentAvatar(zap.pubkey, author, name, 32.dp, onAuthorClick, tag = "zapAuthor:${zap.pubkey}")
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Icon(painterResource(R.drawable.ic_bolt), contentDescription = null, tint = colors.warning, modifier = Modifier.size(14.dp))
                    Text(
                        remember(zap.amountSats) { compactSats(zap.amountSats) },
                        color = colors.warning,
                        style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                        modifier = Modifier.testTag("zapSats:${zap.eventId}"),
                    )
                }
                Text(agoLabel(zap.createdAt), color = colors.text3, style = MaterialTheme.typography.bodySmall, maxLines = 1)
            }
            MarkdownText(value = zap.note, color = colors.text2, style = MaterialTheme.typography.bodyMedium, onOpenUrl = onOpenUrl, mentions = mentions)
        }
    }
}

@Composable
private fun CommentAvatar(
    pubkey: String,
    author: ProfileRecord?,
    name: String,
    size: Dp,
    onClick: (String) -> Unit,
    tag: String = "profile:$pubkey",
) {
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(ZapTheme.colors.surface3)
            .clickable(role = Role.Button) { onClick(pubkey) }
            .testTag(tag),
    ) {
        ProfileImage(
            pubkey = pubkey,
            pictureUrl = author?.picture,
            profileVersion = author?.eventId,
            contentDescription = stringResource(R.string.profile_avatar_description, name),
            modifier = Modifier.matchParentSize(),
        )
    }
}

/** "Show 3 replies" while the thread is folded, "Hide replies" while it is open, with a chevron that turns over. */
@Composable
private fun FoldLink(replies: Int, folded: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val text3 = ZapTheme.colors.text3
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier
            .clip(RoundedCornerShape(ZapRadius.xs))
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(start = ZapSpacing.space2),
    ) {
        Text(
            if (folded) pluralStringResource(R.plurals.comment_show_replies, replies, replies) else stringResource(R.string.comment_hide_replies),
            color = text3,
            style = MaterialTheme.typography.labelMedium,
        )
        Icon(
            painterResource(R.drawable.ic_chevron_down),
            contentDescription = null,
            tint = text3,
            modifier = Modifier.size(14.dp).rotate(if (folded) 0f else 180f),
        )
    }
}

@Composable
private fun ReplyLink(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val actionText = ZapTheme.colors.actionText
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier
            .clip(RoundedCornerShape(ZapRadius.xs))
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(end = ZapSpacing.space2),
    ) {
        Icon(painterResource(R.drawable.ic_reply), contentDescription = null, tint = actionText, modifier = Modifier.size(14.dp))
        Text(stringResource(R.string.reply), color = actionText, style = MaterialTheme.typography.labelMedium)
    }
}
