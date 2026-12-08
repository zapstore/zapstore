package dev.zapstore.app.screens

import dev.zapstore.app.components.SentenceWithSource
import dev.zapstore.app.components.catalogSource
import dev.zapstore.app.components.SourceLine
import androidx.compose.foundation.Image
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.offset
import dev.zapstore.app.components.ZapTextLink
import dev.zapstore.app.components.resolvedName
import dev.zapstore.app.components.shortDisplayName
import dev.zapstore.app.components.EvidenceLine
import androidx.compose.foundation.background
import dev.zapstore.iolite.AppRecord
import dev.zapstore.iolite.CertificateProof
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.unit.em
import dev.zapstore.app.components.versionStatusOf
import dev.zapstore.app.components.pressScale
import dev.zapstore.app.components.AppIcon
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import dev.zapstore.app.components.ZapIconButton
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import coil3.compose.AsyncImage
import dev.zapstore.app.CdnImageVariant
import dev.zapstore.app.MarkdownText
import dev.zapstore.app.R
import dev.zapstore.app.ZapRadius
import dev.zapstore.app.ZapSize
import dev.zapstore.app.ZapSpacing
import dev.zapstore.app.ZapTheme
import dev.zapstore.app.cdnImageUrl
import dev.zapstore.app.components.BadgeTone
import dev.zapstore.app.components.LoadingIndicator
import dev.zapstore.app.components.StatusText
import dev.zapstore.iolite.StackRecord
import dev.zapstore.app.components.InfoRow
import dev.zapstore.app.components.VersionPill
import dev.zapstore.app.components.ZapBadge
import dev.zapstore.app.components.ZapButton
import dev.zapstore.app.components.ZapButtonStyle
import dev.zapstore.app.install.InstallPlan
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.HorizontalDivider
import dev.zapstore.app.components.SectionLabel
import dev.zapstore.app.components.EvidenceField
import dev.zapstore.iolite.AppByline
import dev.zapstore.iolite.ProfileRecord
import dev.zapstore.app.isHttpUrl
import dev.zapstore.app.components.RejectObscuredTouches
import dev.zapstore.app.components.rememberCopier

/** False while a [ZapSheet] is still sliding in. A field that opens the keyboard waits for true, so the two never animate at once. */
internal val LocalSheetSettled = compositionLocalOf { true }

/**
 * Surface-2 bottom sheet with a grabber and 28 dp top corners. Its content rides above the keyboard:
 * the sheet grows with the keyboard's own animation instead of jumping when the keyboard lands.
 * [rejectObscuredTouches] is for sheets that spend sats or change the device key.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ZapSheet(onDismiss: () -> Unit, rejectObscuredTouches: Boolean = false, content: @Composable () -> Unit) {
    val colors = ZapTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.sheet,
        scrimColor = colors.scrim,
        shape = RoundedCornerShape(topStart = ZapRadius.xl, topEnd = ZapRadius.xl),
        dragHandle = {
            Box(
                Modifier
                    .padding(vertical = ZapSpacing.space3)
                    .size(width = 36.dp, height = 4.dp)
                    .background(colors.surface4, RoundedCornerShape(ZapRadius.bar)),
            )
        },
    ) {
        val view = LocalView.current
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !colors.isDark
                isAppearanceLightNavigationBars = !colors.isDark
            }
        }
        if (rejectObscuredTouches) RejectObscuredTouches()
        CompositionLocalProvider(LocalSheetSettled provides (sheetState.currentValue == SheetValue.Expanded)) {
            Box(Modifier.navigationBarsPadding().imePadding()) { content() }
        }
    }
}

/**
 * The "..." button and its dropdown: Share, Bookmark (which adds the app to the device's Bookmarks stack and keeps
 * the menu open), Save APK when the app is installed, Add to stack, then Website and Repository when the listing has them, then Report.
 * Each button keeps its own open state, so the head's and the compact bar's never show two menus.
 */
@Composable
internal fun AppMoreMenu(
    bookmarked: Boolean,
    onBookmark: () -> Unit,
    onShare: () -> Unit,
    /** Null leaves the entry out: only an app installed on this phone has an APK to save. */
    onSaveApk: (() -> Unit)?,
    /** Null leaves the entry out: reports are signed by an account, which social-off removes. */
    onReport: (() -> Unit)?,
    /** Null leaves the entry out, for the same reason. */
    onAddToStack: (() -> Unit)?,
    onWebsite: (() -> Unit)?,
    onRepository: (() -> Unit)?,
    buttonTag: String,
    modifier: Modifier = Modifier,
) {
    val colors = ZapTheme.colors
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        ZapIconButton(
            R.drawable.ic_more,
            stringResource(R.string.more_actions),
            { open = true },
            style = ZapButtonStyle.Ghost,
            modifier = Modifier.testTag(buttonTag),
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = colors.elevated) {
            fun close(action: () -> Unit): () -> Unit = {
                open = false
                action()
            }
            MenuAction(R.drawable.ic_share, stringResource(R.string.action_share), close(onShare), "actionShare")
            MenuAction(
                R.drawable.ic_bookmark,
                stringResource(if (bookmarked) R.string.action_bookmarked else R.string.action_bookmark),
                onBookmark,
                "actionBookmark",
                tint = if (bookmarked) colors.actionText else colors.text,
            )
            onSaveApk?.let { MenuAction(R.drawable.ic_download, stringResource(R.string.action_save_apk), close(it), "actionSaveApk") }
            onAddToStack?.let { MenuAction(R.drawable.ic_stack, stringResource(R.string.action_add_to_stack), close(it), "actionAddToStack") }
            onWebsite?.let { MenuAction(R.drawable.ic_external, stringResource(R.string.action_website), close(it), "actionWebsite") }
            onRepository?.let { MenuAction(R.drawable.ic_external, stringResource(R.string.repository), close(it), "actionRepository") }
            onReport?.let { MenuAction(R.drawable.ic_flag, stringResource(R.string.action_report), close(it), "actionReport", tint = colors.danger) }
        }
    }
}

@Composable
private fun MenuAction(icon: Int, label: String, onClick: () -> Unit, tag: String, tint: Color = ZapTheme.colors.text) {
    DropdownMenuItem(
        text = { Text(label, color = tint, style = MaterialTheme.typography.bodyLarge) },
        leadingIcon = { Icon(painterResource(icon), contentDescription = null, tint = tint, modifier = Modifier.size(20.dp)) },
        onClick = onClick,
        modifier = Modifier.testTag(tag),
    )
}

/**
 * Add to stack: the account's public stacks, checked when they list the app. Each tap saves at
 * once; a toast confirms. The note says stacks are public.
 */
@Composable
internal fun AddToStackSheet(
    app: AppRecord,
    state: UserStacksUi,
    onToggle: (StackRecord) -> Unit,
    onCreate: (name: String, description: String) -> Unit,
    onDismiss: () -> Unit,
) {
    ZapSheet(onDismiss) {
        Column(
            verticalArrangement = Arrangement.spacedBy(ZapSpacing.space3),
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(start = ZapSpacing.space5, end = ZapSpacing.space5, bottom = ZapSpacing.space5)
                .testTag("addToStack"),
        ) {
            Text(stringResource(R.string.add_to_stack_title, app.name), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.stacks_are_public), color = ZapTheme.colors.text2, style = MaterialTheme.typography.bodyMedium)
            if (state.loading && state.stacks.isEmpty()) LoadingIndicator(Modifier.size(20.dp))
            StacksPicker(app.appId, state, onToggle, onCreate)
            ZapButton(
                text = stringResource(R.string.done),
                onClick = onDismiss,
                style = ZapButtonStyle.Tonal,
                modifier = Modifier.fillMaxWidth().testTag("addToStackDone"),
            )
        }
    }
}

/** The account's public stacks, checked when they list [appId], then a row that names a new one. */
@Composable
private fun StacksPicker(
    appId: String,
    state: UserStacksUi,
    onToggle: (StackRecord) -> Unit,
    onCreate: (name: String, description: String) -> Unit,
) {
    var naming by rememberSaveable { mutableStateOf(false) }
    val name = rememberTextFieldState()
    val description = rememberTextFieldState()
    val creating = state.busy == UserStacksUi.NEW_STACK
    LaunchedEffect(state.created) {
        naming = false
        name.clearText()
        description.clearText()
    }
    Column(Modifier.testTag("userStacks")) {
        state.stacks.forEach { stack ->
            val holds = appId in stack.appIds
            StackPickerRow(
                label = stack.name,
                icon = if (holds) R.drawable.ic_check else null,
                busy = state.busy == stack.identifier,
                onClick = { onToggle(stack) },
                modifier = Modifier.testTag("userStack:${stack.identifier}"),
            )
        }
        if (naming) {
            Column(
                verticalArrangement = Arrangement.spacedBy(ZapSpacing.space2),
                modifier = Modifier.fillMaxWidth().padding(top = ZapSpacing.space2),
            ) {
                ZapTextArea(
                    state = name,
                    placeholder = stringResource(R.string.stack_name),
                    maxLines = 1,
                    inputTransformation = maxLengthInput(MAX_STACK_NAME_LENGTH),
                    modifier = Modifier.fillMaxWidth().testTag("newStackName"),
                )
                ZapTextArea(
                    state = description,
                    placeholder = stringResource(R.string.stack_description),
                    minLines = 2,
                    maxLines = 3,
                    inputTransformation = maxLengthInput(MAX_STACK_DESCRIPTION_LENGTH),
                    modifier = Modifier.fillMaxWidth().testTag("newStackDescription"),
                )
                ZapButton(
                    text = stringResource(R.string.create),
                    onClick = { onCreate(name.text.toString(), description.text.toString()) },
                    enabled = name.text.isNotBlank() && state.busy == null,
                    loading = creating,
                    modifier = Modifier.fillMaxWidth().height(ZapSize.control).testTag("createStack"),
                )
            }
        } else {
            StackPickerRow(
                label = stringResource(R.string.new_stack),
                icon = R.drawable.ic_plus,
                busy = false,
                onClick = { naming = true },
                modifier = Modifier.testTag("newStack"),
            )
        }
        state.error?.let { StatusText(it, Modifier.testTag("userStacksError")) }
    }
}

@Composable
private fun StackPickerRow(label: String, icon: Int?, busy: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = ZapSize.control)
            .clip(RoundedCornerShape(ZapRadius.md))
            .clickable(enabled = !busy, role = Role.Button, onClick = onClick)
            .padding(horizontal = ZapSpacing.space1),
    ) {
        Text(
            label,
            color = ZapTheme.colors.text,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        when {
            busy -> LoadingIndicator(Modifier.size(20.dp))
            icon != null -> Icon(painterResource(icon), contentDescription = null, tint = ZapTheme.colors.actionText, modifier = Modifier.size(20.dp))
        }
    }
}

/** A question with one primary answer: title, explanation, the action full width, then Cancel. */
@Composable
internal fun ConfirmSheet(
    title: String,
    body: List<String>,
    confirm: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    confirmStyle: ZapButtonStyle = ZapButtonStyle.Primary,
    confirmTag: String = "confirm",
    rejectObscuredTouches: Boolean = false,
) {
    ZapSheet(onDismiss, rejectObscuredTouches) {
        Column(
            verticalArrangement = Arrangement.spacedBy(ZapSpacing.space3),
            modifier = Modifier.fillMaxWidth().padding(start = ZapSpacing.space5, end = ZapSpacing.space5, bottom = ZapSpacing.space5),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            body.forEach { Text(it, color = ZapTheme.colors.text2, style = MaterialTheme.typography.bodyMedium) }
            ZapButton(
                text = confirm,
                onClick = onConfirm,
                style = confirmStyle,
                modifier = Modifier.fillMaxWidth().height(ZapSize.controlLarge).testTag(confirmTag),
            )
            ZapButton(
                text = stringResource(R.string.install_cancel),
                onClick = onDismiss,
                style = ZapButtonStyle.Ghost,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * Trust and install: what the person needs to decide, then the one primary action. A first install
 * leads with the [AssuranceSummary]; a takeover or silent update says what Android will do instead.
 */
@Composable
internal fun InstallSheet(
    app: AppRecord,
    author: ProfileRecord?,
    plan: InstallPlan,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    onOpenReport: () -> Unit = {},
    otherStore: String? = null,
    trust: TrustUi = TrustUi(),
    onPersonalizeTrust: () -> Unit = {},
    onOpenUrl: (String) -> Unit = {},
) {
    val switching = plan is InstallPlan.Takeover && otherStore != null
    ZapSheet(onDismiss) {
        Column(
            verticalArrangement = Arrangement.spacedBy(ZapSpacing.space3),
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = ZapSpacing.space5, end = ZapSpacing.space5, bottom = ZapSpacing.space5),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(ZapSpacing.space3)) {
                Text(
                    stringResource(if (plan is InstallPlan.FirstInstall) R.string.install_title else R.string.update_title, app.name),
                    color = ZapTheme.colors.text,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                VersionPill(app.version, status = versionStatusOf(app))
            }
            if (plan is InstallPlan.FirstInstall) {
                AssuranceSummary(app, author, trust, onPersonalizeTrust, onOpenUrl, onOpenReport)
            } else {
                if (app.byline == AppByline.Verified) {
                    VerifiedStandingLine(app.bylinePubkey?.let { shortDisplayName(it, author) }.orEmpty(), app.bylinePubkey, null)
                }
                if (app.isCatalogSigned) CatalogSignedNote(app.name, resolvedName(author), app.catalogSource(), Modifier.testTag("installCatalogSigned"))
                Text(
                    if (switching) {
                        stringResource(R.string.install_takeover_store, otherStore.orEmpty())
                    } else {
                        stringResource(if (plan is InstallPlan.Takeover) R.string.install_takeover else R.string.install_silent)
                    },
                    color = ZapTheme.colors.text2,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            app.downloadUrl?.takeIf { it.isNotBlank() }?.let { SourceLine(it, stringResource(R.string.install_from), tag = "downloadUrl") }
            ZapButton(
                text = stringResource(if (switching) R.string.update_with_zapstore else R.string.install_confirm),
                onClick = onConfirm,
                modifier = Modifier.fillMaxWidth().heightIn(min = ZapSize.controlLarge).testTag("installConfirm"),
            )
        }
    }
}

/**
 * An unclaimed listing the catalog published: a warning that says who lists it and that nobody has claimed it.
 * [catalogName] is the name on the catalog's profile; without one the note says "the catalog". It names no
 * repository in its text: the release source can differ, so [source] carries the one address known, as `from ...`.
 */
@Composable
internal fun CatalogSignedNote(
    name: String,
    catalogName: String?,
    source: String?,
    modifier: Modifier = Modifier,
) {
    EvidenceLine(
        stringResource(R.string.catalog_indexed).removeSuffix("."),
        checked = false,
        warning = true,
        detail = if (catalogName.isNullOrBlank()) stringResource(R.string.catalog_indexed_body, name)
        else stringResource(R.string.catalog_indexed_named, name, catalogName),
        modifier = modifier,
        detailContent = source?.let { address ->
            {
                SentenceWithSource(
                    if (catalogName.isNullOrBlank()) stringResource(R.string.catalog_indexed_from, name)
                    else stringResource(R.string.catalog_indexed_from_named, name, catalogName),
                    address,
                )
            }
        },
    )
}

/** The URL without its scheme, so the host leads. */
internal fun downloadLabel(url: String): String = url.trim().substringAfter("://")

/**
 * What the mark beside the app's name opens (the blue seal, the unverified mark or the indexed mark):
 * who published the app and whether they proved it is theirs, with their standing among people when they
 * did, or an invitation to claim the app when nobody has. Nothing about the app's privacy or security;
 * that is the report's job. The install sheet shows the same content from [PublisherStanding].
 */
@Composable
internal fun PublisherSheet(
    app: AppRecord,
    author: ProfileRecord?,
    proof: CertificateProof?,
    onOpenUrl: (String) -> Unit,
    onProfileClick: (String) -> Unit,
    onDismiss: () -> Unit,
    trust: TrustUi = TrustUi(),
    onPersonalizeTrust: () -> Unit = {},
) {
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.8f).dp
    ZapSheet(onDismiss) {
        Column(
            verticalArrangement = Arrangement.spacedBy(ZapSpacing.space4),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight)
                .verticalScroll(rememberScrollState())
                .padding(start = ZapSpacing.space5, end = ZapSpacing.space5, bottom = ZapSpacing.space5)
                .testTag("authorSheet"),
        ) {
            Text(stringResource(R.string.publisher_title), color = ZapTheme.colors.text, style = MaterialTheme.typography.titleLarge)
            PublisherStanding(
                app = app,
                author = author,
                trust = trust,
                onPersonalizeTrust = onPersonalizeTrust,
                onOpenUrl = onOpenUrl,
                full = true,
                proof = proof,
                onProfileClick = onProfileClick,
            )
        }
    }
}

/** A hairline, a small label, then the section's rows. */
@Composable
private fun ReportSection(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ZapSpacing.space3)) {
        HorizontalDivider(color = ZapTheme.colors.line)
        SectionLabel(title, Modifier.padding(top = ZapSpacing.space1))
        content()
    }
}

/**
 * The one sheet behind the Latest release card, in the order someone deciding to install reads it: the privacy
 * and security report (flags, pills, prose, permissions), then the release notes, cut to 300 dp with a Read
 * more, then one table of what can be checked: the release, the package and the source. Hashes and links are
 * cut in the middle to fit a line, and each keeps a tiny copy icon that copies the whole value. Who published
 * the app is the author sheet, opened from the mark beside the name.
 */
@Composable
internal fun ReleaseSheet(app: AppRecord, onOpenUrl: (String) -> Unit, onDismiss: () -> Unit) {
    val colors = ZapTheme.colors
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.8f).dp
    ZapSheet(onDismiss) {
        Column(
            verticalArrangement = Arrangement.spacedBy(ZapSpacing.space5),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight)
                .verticalScroll(rememberScrollState())
                .padding(start = ZapSpacing.space5, end = ZapSpacing.space5, bottom = ZapSpacing.space5)
                .testTag("releaseSheet"),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(ZapSpacing.space3)) {
                Text(
                    app.name,
                    color = colors.text,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                app.version.takeIf { it.isNotBlank() }?.let { VersionPill(it, status = versionStatusOf(app)) }
            }

            Column(
                verticalArrangement = Arrangement.spacedBy(ZapSpacing.space3),
                modifier = Modifier.testTag("securityReportSheet"),
            ) {
                ProofState(app)
                if (app.hasVerdict()) {
                    SecurityVerdict(app, onOpenUrl)
                } else {
                    Text(stringResource(R.string.no_security_report), color = colors.text2, style = MaterialTheme.typography.bodyMedium)
                }
                if (app.hasPermissions()) {
                    ReportSection(stringResource(R.string.report_permissions)) { PermissionsList(app) }
                }
            }

            if (app.releaseNotes.isNotBlank()) {
                ReportSection(stringResource(R.string.release_notes), Modifier.testTag("releaseNotes")) {
                    MarkdownText(
                        value = app.releaseNotes,
                        color = colors.text2,
                        style = MaterialTheme.typography.bodyLarge,
                        onOpenUrl = onOpenUrl,
                        collapsible = true,
                        collapsedMaxHeight = RELEASE_NOTES_HEIGHT,
                        fadeColor = colors.sheet,
                    )
                }
            }

            ReportSection(stringResource(R.string.card_details), Modifier.testTag("releaseTable")) {
                DetailsTable(app, onOpenUrl)
            }
        }
    }
}

/** The release notes show this much before Read more. */
private val RELEASE_NOTES_HEIGHT = 300.dp

private class TableLine(
    val label: String,
    val value: String,
    val link: String? = null,
    val copyable: Boolean = true,
)

/**
 * One table for the release, the package and the source: a row each, label on the left and the value on the
 * right on one line, cut in the middle when it is long (hashes, links), with a tiny copy icon that copies the
 * whole value. A link opens on tap.
 */
@Composable
private fun DetailsTable(app: AppRecord, onOpenUrl: (String) -> Unit) {
    val lines = buildList {
        add(TableLine(stringResource(R.string.release_date), formatDate(app.releasedAt), copyable = false))
        app.sizeLabel.takeIf { it.isNotBlank() }?.let { add(TableLine(stringResource(R.string.size), it, copyable = false)) }
        app.versionCode.takeIf { it > 0 }?.let { add(TableLine(stringResource(R.string.version_code), it.toString(), copyable = false)) }
        app.channel?.takeIf { it.isNotBlank() }?.let { add(TableLine(stringResource(R.string.channel), it, copyable = false)) }
        add(TableLine(stringResource(R.string.app_id), app.appId))
        app.apkHash?.let { add(TableLine(stringResource(R.string.apk_sha256), it)) }
        app.certificateHash?.let { add(TableLine(stringResource(R.string.signing_certificate), it)) }
        app.certificateChain().drop(1).forEach { add(TableLine(stringResource(R.string.previous_certificates), it)) }
        app.downloadUrl?.let { add(TableLine(stringResource(R.string.download_url), it)) }
        app.repository?.let { add(TableLine(stringResource(R.string.repository), it, link = it)) }
        app.license?.let { add(TableLine(stringResource(R.string.license), it, copyable = false)) }
    }
    val colors = ZapTheme.colors
    val copy = rememberCopier()
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(ZapRadius.md))
            .background(colors.surface1),
    ) {
        lines.forEachIndexed { index, line ->
            if (index > 0) HorizontalDivider(color = colors.line)
            val open = line.link?.takeIf(::isHttpUrl)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ZapSpacing.space3),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .padding(horizontal = ZapSpacing.space3),
            ) {
                Text(line.label, color = colors.text3, style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp), maxLines = 1)
                // The copy icon follows the value, so the two read as one.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ZapSpacing.space1, Alignment.End),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = line.value,
                        color = if (open != null) colors.actionText else colors.text,
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        overflow = TextOverflow.MiddleEllipsis,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .then(if (open != null) Modifier.clickable { onOpenUrl(open) } else Modifier),
                    )
                    if (line.copyable) {
                        val description = "${stringResource(R.string.copy)} ${line.label}"
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .clickable(role = Role.Button, onClickLabel = description) { copy(line.label, line.value) },
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_copy),
                                contentDescription = description,
                                tint = colors.text3,
                                modifier = Modifier.size(12.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
