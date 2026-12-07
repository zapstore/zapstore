package dev.zapstore.app.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.zapstore.app.R
import dev.zapstore.app.ZapButtonShape
import dev.zapstore.app.ZapRadius
import dev.zapstore.app.ZapSize
import dev.zapstore.app.ZapSpacing
import dev.zapstore.app.ZapTheme
import dev.zapstore.app.withFontScale
import dev.zapstore.iolite.AppRecord

// ---- Buttons ----
// 12 dp rectangles, 40 dp visual inside Material's 48 dp target. Disabled is a surface-2 fill with
// a text-3 label, never an opacity fade. Loading hides the label behind a 16 dp spinner.

private val ButtonPadding = PaddingValues(horizontal = 18.dp)

enum class ZapButtonStyle { Primary, Tonal, Outline, Ghost, Danger }

@Composable
fun ZapButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: ZapButtonStyle = ZapButtonStyle.Primary,
    enabled: Boolean = true,
    loading: Boolean = false,
    icon: Int? = null,
    shape: Shape = ZapButtonShape,
    /** Color of [icon] when it should differ from the label, such as the amber bolt on Zap. */
    iconTint: Color? = null,
) {
    val colors = ZapTheme.colors
    val content: @Composable RowScope.() -> Unit = {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = if (style == ZapButtonStyle.Primary) colors.onAction else colors.text2,
            )
        } else {
            icon?.let {
                Icon(painterResource(it), contentDescription = null, tint = iconTint ?: LocalContentColor.current, modifier = Modifier.size(18.dp))
                Box(Modifier.size(ZapSpacing.space2))
            }
            Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    val clickable = enabled && !loading
    val sized = modifier.heightIn(min = ZapSize.button)
    when (style) {
        ZapButtonStyle.Outline -> OutlinedButton(
            onClick = onClick,
            enabled = clickable,
            shape = shape,
            border = BorderStroke(1.dp, colors.lineStrong),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = colors.text,
                disabledContainerColor = colors.surface2,
                disabledContentColor = colors.text3,
            ),
            contentPadding = ButtonPadding,
            modifier = sized,
            content = content,
        )
        ZapButtonStyle.Ghost -> TextButton(
            onClick = onClick,
            enabled = clickable,
            shape = shape,
            colors = ButtonDefaults.textButtonColors(
                contentColor = colors.text2,
                disabledContentColor = colors.text3,
            ),
            contentPadding = ButtonPadding,
            modifier = sized,
            content = content,
        )
        else -> {
            val (container, onContainer) = when (style) {
                ZapButtonStyle.Primary -> colors.action to colors.onAction
                ZapButtonStyle.Tonal -> colors.surface3 to colors.text
                else -> colors.dangerFill to colors.onDangerFill
            }
            Button(
                onClick = onClick,
                enabled = clickable,
                shape = shape,
                border = if (style == ZapButtonStyle.Danger) BorderStroke(1.dp, colors.danger.copy(alpha = 0.3f)) else null,
                colors = ButtonDefaults.buttonColors(
                    containerColor = container,
                    contentColor = onContainer,
                    disabledContainerColor = if (loading) container else colors.surface2,
                    disabledContentColor = if (loading) onContainer else colors.text3,
                ),
                contentPadding = ButtonPadding,
                modifier = sized,
                content = content,
            )
        }
    }
}

/** Primary button that fills left to right with [progress] while a download runs. */
@Composable
fun ZapProgressButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    progress: Float? = null,
    enabled: Boolean = true,
) {
    val colors = ZapTheme.colors
    val running = progress != null
    val runningTrack = if (colors.isDark) colors.actionContainer else colors.action.copy(alpha = 0.72f)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .heightIn(min = ZapSize.button)
            .clip(ZapButtonShape)
            .background(if (running) runningTrack else if (enabled) colors.action else colors.surface2)
            .clickable(enabled = enabled && !running, role = Role.Button, onClick = onClick),
    ) {
        if (progress != null) {
            Box(
                Modifier
                    .matchParentSize()
                    .drawBehind { drawRect(colors.action, size = size.copy(width = size.width * progress.coerceIn(0f, 1f))) },
            )
        }
        Text(
            text,
            color = if (enabled || running) colors.onAction else colors.text3,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 18.dp),
        )
    }
}

/** Square icon action beside a primary button, such as Open or Uninstall. */
@Composable
fun ZapIconButton(
    icon: Int,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: ZapButtonStyle = ZapButtonStyle.Tonal,
) {
    val colors = ZapTheme.colors
    val (container, content) = when (style) {
        ZapButtonStyle.Primary -> colors.action to colors.onAction
        ZapButtonStyle.Danger -> colors.dangerTint to colors.danger
        ZapButtonStyle.Ghost -> Color.Transparent to colors.text2
        else -> colors.surface3 to colors.text
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(ZapSize.controlLarge)
            .clip(ZapButtonShape)
            .background(container)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = content, modifier = Modifier.size(22.dp))
    }
}

/** The text link for list-level actions such as "Update all". */
@Composable
fun ZapTextLink(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val colors = ZapTheme.colors
    TextButton(
        onClick = onClick,
        enabled = enabled,
        shape = ZapButtonShape,
        colors = ButtonDefaults.textButtonColors(contentColor = colors.actionText, disabledContentColor = colors.text3),
        contentPadding = PaddingValues(horizontal = ZapSpacing.space2),
        modifier = modifier,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
}

// ---- Badges and pills ----

enum class BadgeTone { Verified, Warning, Danger, Neutral }

/** 26 dp pill in a 12% tint of its color. Always words, never a bare icon or score. [emoji] leads the words, as a warning sign does. */
@Composable
fun ZapBadge(text: String, tone: BadgeTone, modifier: Modifier = Modifier, icon: Int? = null, emoji: String? = null) {
    val colors = ZapTheme.colors
    val (background, foreground) = when (tone) {
        BadgeTone.Verified -> colors.verifiedTint to colors.verified
        BadgeTone.Warning -> colors.warningTint to colors.warning
        BadgeTone.Danger -> colors.dangerTint to colors.danger
        BadgeTone.Neutral -> colors.surface3 to colors.text2
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .heightIn(min = 26.dp)
            .clip(RoundedCornerShape(ZapRadius.full))
            .background(background)
            .padding(start = if (icon != null || emoji != null) 8.dp else 10.dp, end = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            icon?.let { Icon(painterResource(it), contentDescription = null, tint = foreground, modifier = Modifier.size(14.dp)) }
            emoji?.let { Text(it, style = MaterialTheme.typography.labelLarge.copy(fontSize = 10.sp, lineHeight = 17.sp)) }
            Text(text, color = foreground, style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.75.sp, lineHeight = 17.sp))
        }
    }
}

/** 30 dp pill. Selected: action tint, cobalt text, 55% cobalt border. [trailingIcon] marks what a tap does. */
@Composable
fun ZapChip(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    leadingIcon: Int? = null,
    trailingIcon: Int? = null,
) {
    val colors = ZapTheme.colors
    val foreground = if (selected) colors.actionText else colors.text2
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
            .height(30.dp)
            .clip(RoundedCornerShape(ZapRadius.full))
            .background(if (selected) colors.actionTint else colors.surface2)
            .then(if (selected) Modifier.border(1.dp, colors.action.copy(alpha = 0.55f), RoundedCornerShape(ZapRadius.full)) else Modifier)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = if (leadingIcon != null) 10.dp else 12.dp, end = if (trailingIcon != null) 8.dp else 12.dp),
    ) {
        leadingIcon?.let { Icon(painterResource(it), contentDescription = null, tint = foreground, modifier = Modifier.size(14.dp)) }
        Text(text, color = foreground, style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.75.sp, lineHeight = 17.sp))
        trailingIcon?.let { Icon(painterResource(it), contentDescription = null, tint = foreground, modifier = Modifier.size(14.dp)) }
    }
}

/** Update counts: cobalt with white tabular digits. An update is an action, not an error. */
@Composable
fun ZapCountBadge(count: Int, modifier: Modifier = Modifier) {
    val colors = ZapTheme.colors
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .heightIn(min = 20.dp)
            .clip(RoundedCornerShape(ZapRadius.full))
            .background(colors.action)
            .padding(horizontal = 6.dp),
    ) {
        Text(count.toString(), color = colors.onAction, style = MaterialTheme.typography.labelMedium)
    }
}

/**
 * What a version pill says about the app on this phone, as a tiny icon inside the pill, as in the Flutter
 * app: a clock when an update is listed, a tick when up to date, a forbidden sign when the phone has a newer
 * version than the one listed. An app that is not installed has no status and the pill has no icon.
 */
enum class VersionStatus(val icon: Int, val label: Int) {
    Update(R.drawable.ic_clock, R.string.version_status_update),
    Current(R.drawable.ic_pill_current, R.string.version_status_current),
    Downgrade(R.drawable.ic_forbidden, R.string.version_status_downgrade),
}

/**
 * The status of listing [app] on this phone. [LocalInstalledCodes] holds what is installed; an update counts
 * only when the catalog sync found one ([LocalPendingUpdates]), so another store's or signer's copy shows a tick.
 */
@Composable
fun versionStatusOf(app: AppRecord): VersionStatus? {
    val installedCode = LocalInstalledCodes.current[app.appId] ?: return null
    val pending = LocalPendingUpdates.current.containsKey(app.appId)
    return when {
        app.versionCode > 0 && installedCode > app.versionCode -> VersionStatus.Downgrade
        pending && app.versionCode > installedCode -> VersionStatus.Update
        else -> VersionStatus.Current
    }
}

/**
 * "Already installed" on a list row: the version pill's own tick, alone in a navy circle that sits on the
 * app icon's corner, ringed in the canvas color so it reads on any icon. [updateAvailable] swaps the tick
 * for a clock, when the listing is newer than what's on the phone.
 */
@Composable
fun InstalledBadge(modifier: Modifier = Modifier, updateAvailable: Boolean = false) {
    val colors = ZapTheme.colors
    val label = stringResource(if (updateAvailable) R.string.installed_update_mark else R.string.installed_mark)
    val icon = if (updateAvailable) R.drawable.ic_clock else VersionStatus.Current.icon
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(20.dp)
            .background(colors.canvas, CircleShape)
            .padding(2.dp)
            .clip(CircleShape)
            .background(colors.brand)
            .semantics { contentDescription = label },
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = Color.White, modifier = Modifier.size(10.dp))
    }
}

/**
 * The one version pill: 23 dp tall, 8.8 dp of padding each side, 11 dp icons; every screen draws the same
 * pill. Its height and icon grow only with Android's font size. The status icon sits tighter than the text.
 */
private val PillHeight = 23.dp
private val PillPadding = 8.8.dp
private val PillGap = ZapSpacing.space1
private val PillIcon = 11.dp
private val PillIconGap = 2.5.dp
private val PillIconEnd = 6.dp
/** About 10% under the label size (12.75sp). */
private val PillFontSize = 11.5.sp

/**
 * Every version number sits in this navy pill, alone or as `current → next`, at one size on every screen.
 * A [status] adds its icon after the version, in white, and its words to what a screen reader hears.
 */
@Composable
fun VersionPill(
    version: String,
    modifier: Modifier = Modifier,
    next: String? = null,
    status: VersionStatus? = null,
) {
    val versions = if (next == null) version else "$version → $next"
    val spoken = if (status == null) versions else "$versions, ${stringResource(status.label)}"
    // Small and bold: the label size, tabular so digits line up between rows.
    val label = MaterialTheme.typography.labelSmall
    val style = label.copy(fontSize = PillFontSize, fontWeight = FontWeight.Bold, letterSpacing = 0.sp, lineHeight = PillFontSize, fontFeatureSettings = "tnum")
    Layout(
        content = {
            Text(version.pillText(), color = Color.White, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (next != null) {
                VersionPillArrow()
                Text(next.pillText(), color = Color.White, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (status != null) {
                Icon(painterResource(status.icon), contentDescription = null, tint = Color.White, modifier = Modifier.size(PillIcon.withFontScale()))
            }
        },
        modifier = modifier
            .height(PillHeight.withFontScale())
            .clip(RoundedCornerShape(ZapRadius.full))
            .background(ZapTheme.colors.brand)
            .semantics(mergeDescendants = true) { contentDescription = spoken }
            .padding(start = PillPadding, end = if (status != null) PillIconEnd else PillPadding),
    ) { measurables, constraints ->
        val gap = PillGap.roundToPx()
        val iconGap = PillIconGap.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0, maxWidth = Constraints.Infinity)
        // A measurable is measured once, so the fit is worked out from intrinsic widths first.
        val natural = measurables.map { it.maxIntrinsicWidth(constraints.maxHeight) }
        // The gap before each item after the first; the status icon, always last, gets the tighter one.
        val before = List(natural.size) { index ->
            when {
                index == 0 -> 0
                status != null && index == natural.lastIndex -> iconGap
                else -> gap
            }
        }
        val gaps = before.sum()
        val max = constraints.maxWidth
        val textSlots = if (next != null) setOf(0, 2) else setOf(0)
        val fits = max == Constraints.Infinity || natural.sum() + gaps <= max
        val fixed = natural.filterIndexed { index, _ -> index !in textSlots }.sum()
        val budget = (max - fixed - gaps).coerceAtLeast(0)
        val textWidth = textSlots.sumOf { natural[it] }.coerceAtLeast(1)
        val placeables = measurables.mapIndexed { index, measurable ->
            val shrink = !fits && index in textSlots
            measurable.measure(if (shrink) loose.copy(maxWidth = budget * natural[index] / textWidth) else loose)
        }
        val width = placeables.sumOf { it.width } + gaps
        val height = if (constraints.maxHeight == Constraints.Infinity) placeables.maxOf { it.height } else constraints.maxHeight
        layout(width, height) {
            var x = 0
            placeables.forEachIndexed { index, item ->
                x += before[index]
                item.placeRelative(x, (height - item.height) / 2)
                x += item.width
            }
        }
    }
}

/** The small filled triangle between a pair's two versions, matching the web pill's inline SVG. */
@Composable
private fun VersionPillArrow() {
    Canvas(Modifier.size(5.5.dp, 6.5.dp)) {
        val path = Path().apply {
            moveTo(size.width * 0.2f, 0f)
            lineTo(size.width, size.height / 2f)
            lineTo(size.width * 0.2f, size.height)
            close()
        }
        drawPath(path, color = Color.White.copy(alpha = 0.7f))
    }
}

// ---- Containers ----

/** Card for checkable facts (Latest release, with its privacy and security read). Never nested in another card. */
@Composable
fun EvidenceCard(
    title: String,
    modifier: Modifier = Modifier,
    contentPadding: Dp = ZapSpacing.space4,
    /** Makes the whole card one button; [actionTag] tags it. */
    onClick: (() -> Unit)? = null,
    actionTag: String = "evidenceAction",
    /** At the right of the title: for a tappable card, the mark that says there is more behind it. */
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = ZapTheme.colors
    Column(
        verticalArrangement = Arrangement.spacedBy(ZapSpacing.space2),
        modifier = modifier
            .clip(RoundedCornerShape(ZapRadius.lg))
            .background(colors.elevated)
            .border(1.dp, colors.line, RoundedCornerShape(ZapRadius.lg))
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick).testTag(actionTag) else Modifier)
            .padding(contentPadding),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleSmall.copy(fontSize = 18.sp, lineHeight = 23.25.sp), modifier = Modifier.weight(1f))
            trailing?.invoke()
        }
        content()
    }
}

/** A row in an evidence card: a green check when the claim holds, a plain dot when it is only a fact. */
@Composable
fun EvidenceLine(
    text: String,
    checked: Boolean,
    modifier: Modifier = Modifier,
    detail: String? = null,
    warning: Boolean = false,
    /** Replaces [detail] when the sentence holds something that is not text, such as where the app comes from. */
    detailContent: (@Composable () -> Unit)? = null,
) {
    val colors = ZapTheme.colors
    Row(horizontalArrangement = Arrangement.spacedBy(ZapSpacing.space2), modifier = modifier) {
        Icon(
            painterResource(if (checked) R.drawable.ic_check else if (warning) R.drawable.ic_unverified else R.drawable.ic_info),
            contentDescription = null,
            tint = if (checked) colors.verified else if (warning) colors.warning else colors.text3,
            modifier = Modifier.size(18.dp).padding(top = 1.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.text)
            if (detailContent != null) {
                detailContent()
            } else {
                detail?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = colors.text2)
                }
            }
        }
    }
}

/** Key and value; the value uses tabular figures so columns align. */
@Composable
fun EvidenceValue(label: String, value: String, modifier: Modifier = Modifier) {
    val colors = ZapTheme.colors
    Row(horizontalArrangement = Arrangement.spacedBy(ZapSpacing.space3), modifier = modifier.fillMaxWidth()) {
        Text(label, color = colors.text3, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.4f))
        Text(value, color = colors.text, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(0.6f))
    }
}

/** Surface-1 row with an icon and one sentence. */
@Composable
fun EmptyRow(
    text: String,
    modifier: Modifier = Modifier,
    icon: Int = R.drawable.ic_info,
    iconTint: Color = ZapTheme.colors.text3,
    onClick: (() -> Unit)? = null,
) {
    val colors = ZapTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ZapSpacing.space3),
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(ZapRadius.md))
            .background(colors.surface1)
            .then(onClick?.let { Modifier.clickable(onClick = it) } ?: Modifier)
            .padding(ZapSpacing.space4),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = iconTint, modifier = Modifier.size(20.dp))
        Text(text, color = colors.text2, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        if (onClick != null) {
            Icon(painterResource(R.drawable.ic_chevron_right), null, tint = colors.text3, modifier = Modifier.size(18.dp))
        }
    }
}

/**
 * List-group header with an optional item count beside the title and an action link on the right.
 * [aside] follows the count and takes the free width; [trailing] sits on the right.
 */
@Composable
fun GroupHeader(
    title: String,
    modifier: Modifier = Modifier,
    count: Int? = null,
    action: String? = null,
    onAction: () -> Unit = {},
    actionTag: String = "groupAction",
    aside: (@Composable () -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier.fillMaxWidth().heightIn(min = 40.dp),
    ) {
        SectionLabel(title)
        count?.let { GroupCount(it) }
        if (aside != null) {
            Box(Modifier.weight(1f).padding(start = 2.dp)) { aside() }
        } else {
            Spacer(Modifier.weight(1f))
        }
        trailing?.invoke(this)
        if (action != null) ZapTextLink(action, onAction, Modifier.testTag(actionTag))
    }
}

/** Neutral 16 dp count beside a title; quieter than [ZapCountBadge], which marks updates. */
@Composable
internal fun GroupCount(count: Int, modifier: Modifier = Modifier) {
    val colors = ZapTheme.colors
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .defaultMinSize(minWidth = 16.dp)
            .height(16.dp)
            .clip(RoundedCornerShape(ZapRadius.full))
            .background(colors.surface3)
            .padding(horizontal = 5.dp),
    ) {
        Text(
            count.toString(),
            color = colors.text2,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp, lineHeight = 12.75.sp, fontFeatureSettings = "tnum"),
        )
    }
}

// ---- Settings rows ----

@Composable
fun SettingsRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    titleColor: Color = ZapTheme.colors.text,
    /** An icon ahead of the text. */
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = if (onClick != null) {
        { Icon(painterResource(R.drawable.ic_chevron_right), null, tint = ZapTheme.colors.text3, modifier = Modifier.size(18.dp)) }
    } else {
        null
    },
) {
    val colors = ZapTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ZapSpacing.space3),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .then(onClick?.let { Modifier.clickable(onClick = it) } ?: Modifier)
            .padding(horizontal = ZapSpacing.space4, vertical = ZapSpacing.space3),
    ) {
        leading?.invoke()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = titleColor, style = MaterialTheme.typography.bodyLarge)
            subtitle?.let { Text(it, color = colors.text2, style = MaterialTheme.typography.bodySmall) }
        }
        trailing?.invoke()
    }
}

@Composable
fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
) {
    SettingsRow(
        title = title,
        subtitle = subtitle,
        onClick = if (enabled) ({ onCheckedChange(!checked) }) else null,
        modifier = modifier,
        trailing = { ZapSwitch(checked, enabled = enabled) },
    )
}

/** The app's switch, display only: the row around it handles the tap. */
@Composable
fun ZapSwitch(checked: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val colors = ZapTheme.colors
    Switch(
        checked = checked,
        onCheckedChange = null,
        modifier = modifier,
        enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedTrackColor = colors.action,
            checkedThumbColor = Color.White,
            checkedBorderColor = colors.action,
            uncheckedTrackColor = colors.surface4,
            uncheckedThumbColor = Color.White,
            uncheckedBorderColor = colors.surface4,
        ),
    )
}

/** Rows in one surface-1 group, separated by hairlines. */
@Composable
fun SettingsGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val colors = ZapTheme.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(ZapRadius.lg))
            .background(colors.surface1)
            .border(1.dp, colors.line, RoundedCornerShape(ZapRadius.lg)),
        content = content,
    )
}

// ---- Segmented control ----

/** Switches views of the same data; never navigates. Counts turn cobalt on the active segment. */
@Composable
fun <T> ZapSegmented(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: @Composable (T) -> String,
    modifier: Modifier = Modifier,
    count: (T) -> Int? = { null },
    tag: (T) -> String = { "segment:$it" },
) {
    val colors = ZapTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 36.dp)
            .clip(RoundedCornerShape(ZapRadius.full))
            .background(colors.surface2)
            .padding(3.dp),
    ) {
        options.forEach { option ->
            val active = option == selected
            Row(
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 30.dp)
                    .clip(RoundedCornerShape(ZapRadius.full))
                    .background(if (active) colors.activeSegment else Color.Transparent)
                    .selectable(selected = active, role = Role.Tab, onClick = { onSelect(option) })
                    .padding(horizontal = ZapSpacing.space1)
                    .testTag(tag(option)),
            ) {
                Text(
                    label(option),
                    color = if (active) colors.text else colors.text2,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                count(option)?.takeIf { it > 0 }?.let {
                    Text(
                        " $it",
                        color = if (active) colors.actionText else colors.text3,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }
}

/**
 * A version short enough for the pill: semver build metadata (`+…`) is dropped, then anything
 * past [PILL_VERSION_MAX] characters is cut. The pill's content description keeps the full value.
 */
internal fun String.pillText(): String {
    val core = substringBefore('+').ifBlank { this }
    return if (core.length <= PILL_VERSION_MAX) core else core.take(PILL_VERSION_MAX - 1) + "…"
}

private const val PILL_VERSION_MAX = 16
