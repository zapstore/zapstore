package dev.zapstore.app.screens

import dev.zapstore.app.components.shortDisplayName
import dev.zapstore.app.components.animationsEnabled
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.zapstore.app.CdnImageVariant
import dev.zapstore.app.MarkdownText
import dev.zapstore.app.R
import dev.zapstore.app.isHttpUrl
import dev.zapstore.app.ZapRadius
import dev.zapstore.app.ZapSpacing
import dev.zapstore.app.ZapTheme
import dev.zapstore.app.cdnImageUrl
import dev.zapstore.app.components.AppDetailHead
import dev.zapstore.app.components.scrollParallax
import dev.zapstore.app.components.windowParallax
import dev.zapstore.app.components.AppIcon
import dev.zapstore.app.components.EmptyRow
import dev.zapstore.app.components.GroupHeader
import dev.zapstore.app.components.LoadingIndicator
import dev.zapstore.app.components.LocalSocial
import dev.zapstore.app.components.StatusText
import dev.zapstore.app.components.ZapButton
import dev.zapstore.app.components.ZapButtonStyle
import dev.zapstore.iolite.AppByline
import dev.zapstore.iolite.AppRecord
import dev.zapstore.iolite.CommentRecord
import dev.zapstore.iolite.StackRecord

/** How many top comments, each with its replies, the app page shows before Load more. */
private const val COMMENTS_PAGE = 10

@Composable
fun AppDetailScreen(
    state: AppDetailUiState,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
    onProfileClick: (String) -> Unit = {},
    onRetryComments: () -> Unit = {},
    onSettingsClick: () -> Unit = {},
    onInstall: () -> Unit = {},
    onConfirmInstall: () -> Unit = {},
    onDismissInstall: () -> Unit = {},
    onPersonalizeTrust: () -> Unit = {},
    onUninstall: () -> Unit = {},
    onReinstall: () -> Unit = {},
    onOpenApp: () -> Unit = {},
    onPauseInstall: () -> Unit = {},
    onCancelInstall: () -> Unit = {},
    onStartInstall: () -> Unit = {},
    onDismissInstallError: () -> Unit = {},
    bookmarked: Boolean = false,
    onBookmark: (Boolean) -> Unit = {},
    onShare: () -> Unit = {},
    onSaveApk: () -> Unit = {},
    onPostComment: (text: String, parent: CommentRecord?) -> Unit = { _, _ -> },
    onReport: (type: String, note: String) -> Unit = { _, _ -> },
    onReportClosed: () -> Unit = {},
    onZap: (sats: Long, note: String) -> Unit = { _, _ -> },
    onZapClosed: () -> Unit = {},
    onSignIn: () -> Unit = {},
    onConnectWallet: (String) -> Boolean = { false },
    onPayInvoice: (String) -> Unit = {},
    onToggleStack: (StackRecord) -> Unit = {},
    onCreateStack: (name: String, description: String) -> Unit = { _, _ -> },
    /** The event id of a comment to scroll to once the feed lists it; the jump happens once per visit. */
    focusComment: String? = null,
) {
    var selectedScreenshot by remember { mutableStateOf<Int?>(null) }
    var reporting by remember { mutableStateOf(false) }
    var stacking by remember { mutableStateOf(false) }
    var zapping by remember { mutableStateOf(false) }
    var commenting by rememberSaveable { mutableStateOf(false) }
    var replyingTo by remember { mutableStateOf<CommentRecord?>(null) }
    var report by remember { mutableStateOf(false) }
    var authorSheet by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val headCollapse by remember {
        derivedStateOf {
            val head = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "head" }
            when {
                listState.firstVisibleItemIndex > 0 || head == null -> 1f
                else -> (listState.firstVisibleItemScrollOffset / head.size.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
            }
        }
    }
    val app = state.app
    var showOriginal by remember(app?.appId) { mutableStateOf(false) }
    val comments = state.comments
    // With social off there are no comments, zaps, reports or account: those parts of the page are left out.
    val social = LocalSocial.current
    // The check from the user's own point of view needs an account too; what the catalog knows stays.
    val trust = if (social) state.install.trust else state.install.trust.copy(canPersonalize = false)
    // Zaps are in the zap row above; only the ones that came with a note are listed among the comments.
    val feed = remember(social, comments.threads, comments.zaps) {
        if (social) feedBlocks(comments.threads, comments.zaps.filter { it.note.isNotBlank() }) else emptyList()
    }
    val other = remember(social, comments.other) { if (social) feedBlocks(comments.other, emptyList()) else emptyList() }
    val replyable = state.social.signedIn
    // The top comments come ten at a time, each with all of its replies; the rest wait behind Load more.
    var commentsShown by rememberSaveable(app?.appId) { mutableIntStateOf(COMMENTS_PAGE) }
    val visibleFeed = remember(feed, commentsShown) { feed.take(commentsShown) }
    val moreComments = feed.size > visibleFeed.size

    // Which optional items sit above the feed, so a comment's item index can be told.
    val showSigned = state.install.signedDifferently
    val showShots = app?.screenshots?.isNotEmpty() == true
    val showZaps = social && (state.social.zappable || state.zaps.zappers.isNotEmpty())
    // The head, about, the Security and Releases panels and the composer are always there; the header only with a feed.
    val showActivity = feed.isNotEmpty()
    val leadingItems = 4 + listOf(showSigned, showShots, showZaps, showActivity).count { it }
    val feedItems = if (feed.isEmpty() && (comments.error != null || comments.loading)) 1 else visibleFeed.size + if (moreComments) 1 else 0
    var pendingComment by rememberSaveable(focusComment) { mutableStateOf(focusComment) }
    // A comment to jump to may sit past the ones shown; show up to it.
    LaunchedEffect(pendingComment, feed) {
        val id = pendingComment ?: return@LaunchedEffect
        val at = feed.indexOfFirst { block -> block.any { it is FeedEntry.Comment && it.comment.eventId == id } }
        if (at >= commentsShown) commentsShown = at + 1
    }
    val focusIndex = remember(pendingComment, visibleFeed, other, leadingItems, feedItems) {
        val id = pendingComment ?: return@remember -1
        fun List<List<FeedEntry>>.indexOfComment() =
            indexOfFirst { block -> block.any { it is FeedEntry.Comment && it.comment.eventId == id } }
        val inFeed = visibleFeed.indexOfComment()
        if (inFeed >= 0) leadingItems + inFeed
        else other.indexOfComment().takeIf { it >= 0 }?.let { leadingItems + feedItems + 1 + it } ?: -1
    }
    val clearOfHeader = with(LocalDensity.current) { (COMPACT_BAR_HEIGHT + ZapSpacing.space2).roundToPx() }
    LaunchedEffect(focusIndex) {
        // The block is composed after this, and brings the comment itself into view from there.
        if (focusIndex >= 0) listState.scrollToItem(focusIndex, -clearOfHeader)
    }
    val moreMenu: @Composable (String) -> Unit = { tag ->
        if (app != null) {
            AppMoreMenu(
                bookmarked = bookmarked,
                onBookmark = { onBookmark(!bookmarked) },
                onShare = onShare,
                onSaveApk = if (state.install.installed) onSaveApk else null,
                onReport = if (social) ({ reporting = true }) else null,
                onAddToStack = if (social) ({ if (state.userStacks == null) onSettingsClick() else stacking = true }) else null,
                onWebsite = app.website?.let { site -> { onOpenUrl(site) } },
                onRepository = app.repository?.takeIf(::isHttpUrl)?.let { repository -> { onOpenUrl(repository) } },
                buttonTag = tag,
            )
        }
    }

    Box(modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().testTag("appDetail"),
            contentPadding = PaddingValues(
                start = ZapSpacing.space4,
                top = ZapSpacing.space4,
                end = ZapSpacing.space4,
                bottom = if (state.install.hasBar) INSTALL_BAR_SPACE + ZapSpacing.space4 else ZapSpacing.space10,
            ),
            verticalArrangement = Arrangement.spacedBy(ZapSpacing.space4),
        ) {
            if (app == null) {
                if (state.loaded) item { EmptyRow(stringResource(R.string.app_not_found)) }
                return@LazyColumn
            }

            item(key = "head", contentType = "head") {
                AppDetailHead(
                    name = app.name,
                    iconUrl = app.iconUrl,
                    iconFile = app.iconFile,
                    // An indexed listing names nobody: the mark alone says the catalog published it.
                    authorPubkey = app.bylinePubkey.takeIf { app.byline != AppByline.Indexed },
                    author = state.author,
                    verified = app.byline == AppByline.Verified,
                    indexed = app.byline == AppByline.Indexed,
                    onAuthorClick = onProfileClick,
                    onMarkClick = { authorSheet = true },
                    source = (app.downloadUrl ?: app.repository)?.takeIf { it.isNotBlank() },
                    more = { moreMenu("appMore") },
                    modifier = Modifier.scrollParallax(listState),
                )
            }
            if (showSigned) {
                item(key = "signedDifferently", contentType = "status") {
                    Column(verticalArrangement = Arrangement.spacedBy(ZapSpacing.space2)) {
                        StatusText(stringResource(R.string.install_signed_differently), Modifier.testTag("signedDifferently"))
                        ZapButton(
                            text = stringResource(R.string.reinstall),
                            onClick = onReinstall,
                            style = ZapButtonStyle.Outline,
                            modifier = Modifier.testTag("reinstallSigned"),
                        )
                    }
                }
            }

            if (showShots) {
                item(key = "screenshots", contentType = "screenshots") {
                    val shots = rememberLazyListState()
                    LazyRow(
                        state = shots,
                        horizontalArrangement = Arrangement.spacedBy(ZapSpacing.space2),
                        modifier = Modifier.padding(vertical = ZapSpacing.space1),
                    ) {
                        items(app.screenshots.take(5), key = { it }) { url ->
                            Box(
                                Modifier
                                    .width(120.dp)
                                    .height(208.dp)
                                    .clip(RoundedCornerShape(ZapRadius.md))
                                    .background(ZapTheme.colors.surface3)
                                    .clickable { selectedScreenshot = app.screenshots.indexOf(url) },
                            ) {
                                AsyncImage(
                                    model = rememberStripShot(url),
                                    contentDescription = stringResource(R.string.screenshot_description, app.name),
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize().windowParallax(shots, url),
                                )
                            }
                        }
                    }
                }
            }

            val about = aboutDisplay(
                generated = app.aboutProse,
                listing = app.listing,
                summary = app.summary,
                showOriginal = showOriginal,
            )
            item(key = "about", contentType = "text") {
                Column(verticalArrangement = Arrangement.spacedBy(ZapSpacing.space3)) {
                    if (about.text.isNotBlank()) {
                        MarkdownText(
                            value = about.text,
                            color = ZapTheme.colors.text2,
                            style = MaterialTheme.typography.bodyLarge,
                            onOpenUrl = onOpenUrl,
                            collapsible = about.collapsible,
                        )
                    } else {
                        // Said out loud, as on the web page, instead of leaving the section out.
                        Text(stringResource(R.string.no_description), color = ZapTheme.colors.text2, style = MaterialTheme.typography.bodyLarge)
                    }
                    if (about.showSourceNote) {
                        AboutSourceNote(
                            showingOriginal = about.showingOriginal,
                            canSwap = about.canSwap,
                            onSwap = { showOriginal = !showOriginal },
                        )
                    }
                }
            }

            if (showZaps) {
                item(key = "zaps", contentType = "zaps") {
                    ZapRow(
                        state.zaps,
                        onProfileClick = onProfileClick,
                        onZap = if (state.social.zappable) ({ zapping = true }) else null,
                    )
                }
            }

            item(key = "status", contentType = "card") {
                ReleaseAndSecurityCard(
                    app = app,
                    versionStatus = state.install.versionStatus,
                    onOpenUrl = onOpenUrl,
                    onOpen = { report = true },
                )
            }

            // "Comments" heads a list; with nothing in it, the Add Comment button stands alone.
            if (showActivity) {
                item(key = "commentsHeader", contentType = "header") {
                    // The list below is the app's comments, and the zaps that came with a note.
                    GroupHeader(stringResource(R.string.comments), count = feed.sumOf { it.size }.takeIf { it > 0 })
                }
            }
            if (social) item(key = "commentComposer", contentType = "composer") {
                AddCommentButton({ commenting = true })
            }
            when {
                !social -> Unit
                comments.error != null && feed.isEmpty() -> item(key = "commentsError", contentType = "error") {
                    CommentsEmpty(error = comments.error, onRetry = onRetryComments, onSettings = onSettingsClick)
                }
                comments.loading && feed.isEmpty() -> item(key = "commentsLoading", contentType = "loading") {
                    LoadingIndicator(Modifier.padding(vertical = ZapSpacing.space3).testTag("commentsLoading"))
                }
                else -> {
                    items(visibleFeed, key = { it.first().key }, contentType = { "thread" }) { block ->
                        FeedBlock(
                            block = block,
                            profiles = comments.profiles,
                            replyable = replyable,
                            onReply = { replyingTo = it },
                            onOpenUrl = onOpenUrl,
                            onAuthorClick = onProfileClick,
                            focusComment = pendingComment,
                            onFocused = { pendingComment = null },
                        )
                    }
                    if (moreComments) {
                        item(key = "commentsMore", contentType = "more") {
                            ZapButton(
                                text = stringResource(R.string.comments_load_more),
                                onClick = { commentsShown += COMMENTS_PAGE },
                                style = ZapButtonStyle.Tonal,
                                modifier = Modifier.fillMaxWidth().testTag("commentsLoadMore"),
                            )
                        }
                    }
                }
            }
            if (other.isNotEmpty()) {
                // Comments on this app id from another coordinate, such as another catalog's. Zaps are not in it.
                item(key = "otherCommentsHeader", contentType = "header") {
                    Column(Modifier.padding(top = ZapSpacing.space4).testTag("otherComments")) {
                        GroupHeader(stringResource(R.string.other_comments))
                        Text(stringResource(R.string.other_comments_hint), color = ZapTheme.colors.text3, style = MaterialTheme.typography.bodySmall)
                    }
                }
                items(other, key = { "other:${it.first().key}" }, contentType = { "thread" }) { block ->
                    FeedBlock(
                        block = block,
                        profiles = comments.profiles,
                        replyable = false,
                        onReply = {},
                        onOpenUrl = onOpenUrl,
                        onAuthorClick = onProfileClick,
                        focusComment = pendingComment,
                        onFocused = { pendingComment = null },
                    )
                }
            }
        }

        if (app != null) {
            CompactAppHeader(
                app = app,
                collapse = { headCollapse },
                more = { moreMenu("compactMore") },
                modifier = Modifier.align(Alignment.TopCenter),
            )
            InstallBar(
                app = app,
                install = state.install,
                actions = InstallActions(
                    onInstall = onInstall,
                    onPause = onPauseInstall,
                    onCancel = onCancelInstall,
                    onStart = onStartInstall,
                    onDismissError = onDismissInstallError,
                    onOpen = onOpenApp,
                    onUninstall = onUninstall,
                    onReinstall = onReinstall,
                ),
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }

    if (app != null) {
        selectedScreenshot?.let { initialPage ->
            ScreenshotCarousel(app.screenshots, initialPage, app.name) { selectedScreenshot = null }
        }
        state.install.dialog?.let { plan ->
            InstallSheet(
                app = app,
                author = state.author,
                plan = plan,
                onConfirm = onConfirmInstall,
                onDismiss = onDismissInstall,
                onOpenReport = { report = true },
                otherStore = state.install.otherStore,
                trust = trust,
                onPersonalizeTrust = { if (state.social.signedIn) onPersonalizeTrust() else onSignIn() },
                onOpenUrl = onOpenUrl,
            )
        }
        if (report) {
            ReleaseSheet(app, onOpenUrl) { report = false }
        }
        if (authorSheet) {
            PublisherSheet(
                app = app,
                author = state.author,
                proof = state.proof,
                onOpenUrl = onOpenUrl,
                onProfileClick = { pubkey ->
                    authorSheet = false
                    onProfileClick(pubkey)
                },
                onDismiss = { authorSheet = false },
                trust = trust,
                onPersonalizeTrust = { if (state.social.signedIn) onPersonalizeTrust() else onSignIn() },
            )
        }
        if (commenting) {
            val version = app.version.takeIf { it.isNotBlank() }
            CommentSheet(
                title = stringResource(R.string.comment_on, app.name),
                titleVersion = version,
                hint = stringResource(R.string.comment_hint_app, app.name, version.orEmpty()).trim(),
                signInMessage = stringResource(R.string.comment_sign_in),
                postLabel = stringResource(R.string.post_comment),
                social = state.social,
                onPost = { onPostComment(it, null) },
                onSignIn = onSignIn,
                onDismiss = { commenting = false },
            )
        }
        replyingTo?.let { parent ->
            val parentAuthor = comments.profiles[parent.pubkey]
            CommentSheet(
                title = stringResource(R.string.reply_to, shortDisplayName(parent.pubkey, parentAuthor)),
                hint = stringResource(R.string.reply_hint),
                signInMessage = stringResource(R.string.reply_sign_in),
                postLabel = stringResource(R.string.post_reply),
                social = state.social,
                onPost = { onPostComment(it, parent) },
                onSignIn = onSignIn,
                onDismiss = { replyingTo = null },
                preview = parent.content,
            )
        }
        if (zapping) {
            ZapAppSheet(
                appName = app.name,
                social = state.social,
                recipient = state.zaps.recipient,
                recipientName = state.zaps.recipient?.let { shortDisplayName(it.pubkey, state.zaps.profiles[it.pubkey]) }.orEmpty(),
                initialSats = ZAP_AMOUNTS[0].sats,
                onZap = onZap,
                onSignIn = onSignIn,
                onConnectWallet = onConnectWallet,
                onRetry = onZapClosed,
                onPayInvoice = onPayInvoice,
                onDismiss = {
                    zapping = false
                    onZapClosed()
                },
            )
        }
        if (reporting) {
            ReportSheet(
                appName = app.name,
                social = state.social,
                onSend = onReport,
                onSignIn = {
                    reporting = false
                    onSettingsClick()
                },
                onDismiss = {
                    reporting = false
                    onReportClosed()
                },
            )
        }
        val userStacks = state.userStacks
        if (stacking && userStacks != null) {
            AddToStackSheet(
                app = app,
                state = userStacks,
                onToggle = onToggleStack,
                onCreate = onCreateStack,
                onDismiss = { stacking = false },
            )
        }
    }
}

private val InstallUi.hasBar: Boolean get() = offer || installed || phase != InstallPhase.Idle

/**
 * Fades in as the head scrolls away; the icon settles from the head's size into the bar.
 */
@Composable
private fun CompactAppHeader(
    app: AppRecord,
    collapse: () -> Float,
    more: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ZapTheme.colors
    val animate = animationsEnabled()
    val shown by remember { derivedStateOf { collapse() > COMPACT_START } }
    if (!shown) return
    val reveal = { ((collapse() - COMPACT_START) / (1f - COMPACT_START)).coerceIn(0f, 1f) }
    Column(
        modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = if (animate) reveal() else 1f }
            .background(colors.canvas)
            .testTag("compactHeader"),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ZapSpacing.space3),
            modifier = Modifier.fillMaxWidth().height(COMPACT_BAR_HEIGHT).padding(start = ZapSpacing.space4, end = ZapSpacing.space3),
        ) {
            AppIcon(
                title = app.name,
                iconUrl = app.iconUrl,
                iconFile = app.iconFile,
                size = 28.dp,
                modifier = Modifier.graphicsLayer {
                    if (!animate) return@graphicsLayer
                    val t = reveal()
                    val scale = 1f + (HEAD_ICON_RATIO - 1f) * (1f - t)
                    scaleX = scale
                    scaleY = scale
                    translationY = (1f - t) * 14.dp.toPx()
                    transformOrigin = TransformOrigin(0f, 0.5f)
                },
            )
            Text(
                app.name,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).graphicsLayer {
                    if (animate) translationX = (1f - reveal()) * 10.dp.toPx()
                },
            )
            more()
        }
        HorizontalDivider(color = colors.line)
    }
}

/**
 * What the About section shows. When the catalog kept the developer's listing text as `about`
 * (verbatim, or differing only by whitespace, trailing period, or case), show the developer's
 * text directly with no "Generated by the catalog..." caption or swap link.
 */
internal data class AboutDisplay(
    val text: String,
    val showSourceNote: Boolean,
    val showingOriginal: Boolean,
    val canSwap: Boolean,
    val collapsible: Boolean,
)

internal fun aboutDisplay(
    generated: String,
    listing: String,
    summary: String,
    showOriginal: Boolean,
): AboutDisplay {
    val g = generated.trim()
    val l = listing.trim()
    val s = summary.trim()
    val original = l.ifEmpty { s }
    val isGenerated = g.isNotEmpty() && (original.isEmpty() || !sameAboutText(g, original))
    if (!isGenerated) {
        return AboutDisplay(
            text = original,
            showSourceNote = false,
            showingOriginal = false,
            canSwap = false,
            collapsible = true,
        )
    }
    val canSwap = l.isNotEmpty()
    val showingOriginal = canSwap && showOriginal
    return AboutDisplay(
        text = if (showingOriginal) l else g,
        showSourceNote = true,
        showingOriginal = showingOriginal,
        canSwap = canSwap,
        collapsible = false,
    )
}

internal fun sameAboutText(a: String, b: String): Boolean =
    normalizeAbout(a) == normalizeAbout(b)

private val ABOUT_INVISIBLE = Regex("[\u00AD\u200B\u200C\u200D\u2060\uFEFF]")
private val ABOUT_WHITESPACE = Regex("\\s+")

private fun normalizeAbout(text: String): String =
    text
        .replace(ABOUT_INVISIBLE, "")
        .trim()
        .replace(ABOUT_WHITESPACE, " ")
        .trimEnd('.')
        .lowercase()

/** The web caption under an enriched about: the generated line, and a swap to the developer's own text when it exists. */
@Composable
private fun AboutSourceNote(showingOriginal: Boolean, canSwap: Boolean, onSwap: () -> Unit) {
    val colors = ZapTheme.colors
    val lead = stringResource(if (showingOriginal) R.string.original_description else R.string.summary_generated)
    val link = if (canSwap) stringResource(if (showingOriginal) R.string.view_summary else R.string.view_original) else null
    Text(
        text = buildAnnotatedString {
            append(lead)
            if (link != null) {
                append(" ")
                withLink(
                    LinkAnnotation.Clickable(
                        tag = "about-swap",
                        styles = TextLinkStyles(SpanStyle(color = colors.actionText)),
                        linkInteractionListener = { onSwap() },
                    ),
                ) { append(link) }
            }
        },
        color = colors.text3,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.testTag(if (showingOriginal) "viewSummary" else "summaryGenerated"),
    )
}

private const val COMPACT_START = 0.45f

private val COMPACT_BAR_HEIGHT = 52.dp

/** Head icon (64 dp) over bar icon (28 dp): where the morph starts. */
private const val HEAD_ICON_RATIO = 64f / 28f
