package dev.zapstore.app.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.zapstore.app.R
import dev.zapstore.app.ZapRadius
import dev.zapstore.app.ZapSize
import dev.zapstore.app.ZapSpacing
import dev.zapstore.app.ZapTheme
import dev.zapstore.app.components.AppIcon
import dev.zapstore.app.components.GroupHeader
import dev.zapstore.app.components.StatusText
import dev.zapstore.app.components.ZapButton
import dev.zapstore.app.components.ZapButtonStyle
import dev.zapstore.app.components.ZapIconButton
import dev.zapstore.app.components.ZapSearchField
import dev.zapstore.iolite.AppCoordinate
import dev.zapstore.iolite.AppRecord
import dev.zapstore.iolite.StackRecord

/**
 * Bottom sheet for creating a new public app stack or editing an existing one: name, optional
 * description, and catalog apps. Signed out, it offers sign-in right in the sheet.
 */
@Composable
internal fun StackEditorSheet(
    state: StackEditorUiState,
    onSearchQueryChanged: (String) -> Unit,
    onSignIn: () -> Unit,
    onSubmit: (name: String, description: String, apps: List<AppCoordinate>) -> Unit,
    onDismiss: () -> Unit,
    existing: StackRecord? = null,
    initialApps: List<AppRecord> = emptyList(),
) {
    val colors = ZapTheme.colors
    val editing = existing != null
    val key = existing?.identifier ?: ""
    val name = rememberSaveable(key, saver = TextFieldState.Saver) { TextFieldState(existing?.name.orEmpty()) }
    val description = rememberSaveable(key, saver = TextFieldState.Saver) { TextFieldState(existing?.description.orEmpty()) }
    val selectedApps = remember(key) { mutableStateListOf<AppRecord>().apply { addAll(initialApps) } }
    // Keep coordinates for apps not in the local catalog so editing a stack never silently drops them.
    val unlistedApps = remember(key, existing, initialApps) {
        val known = initialApps.mapTo(HashSet(), AppRecord::appId)
        existing?.apps.orEmpty().filter { it.appId !in known }
    }
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.85f).dp

    ZapSheet(onDismiss) {
        Column(
            verticalArrangement = Arrangement.spacedBy(ZapSpacing.space3),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight)
                .verticalScroll(rememberScrollState())
                .padding(start = ZapSpacing.space5, end = ZapSpacing.space5, bottom = ZapSpacing.space5)
                .testTag("stackEditorSheet"),
        ) {
            Text(
                stringResource(if (editing) R.string.edit_stack else R.string.new_stack),
                style = MaterialTheme.typography.titleLarge,
            )
            if (!state.signedIn) {
                Text(stringResource(R.string.stack_sign_in), color = colors.text2, style = MaterialTheme.typography.bodyMedium)
                state.signInError?.let { StatusText(it, Modifier.testTag("stackSignInError")) }
                ZapButton(
                    text = stringResource(R.string.sign_in_with_signer),
                    onClick = onSignIn,
                    loading = state.signingIn,
                    enabled = !state.signingIn,
                    modifier = Modifier.fillMaxWidth().height(ZapSize.controlLarge).testTag("stackSignIn"),
                )
                return@Column
            }

            if (!editing) {
                Text(stringResource(R.string.stacks_are_public), color = colors.text2, style = MaterialTheme.typography.bodyMedium)
            }
            ZapTextArea(
                state = name,
                placeholder = stringResource(R.string.stack_name),
                maxLines = 1,
                inputTransformation = maxLengthInput(MAX_STACK_NAME_LENGTH),
                modifier = Modifier.fillMaxWidth().testTag("stackEditorName"),
            )
            ZapTextArea(
                state = description,
                placeholder = stringResource(R.string.stack_description),
                minLines = 2,
                maxLines = 4,
                inputTransformation = maxLengthInput(MAX_STACK_DESCRIPTION_LENGTH),
                modifier = Modifier.fillMaxWidth().testTag("stackEditorDescription"),
            )

            GroupHeader(
                stringResource(R.string.apps),
                count = selectedApps.size.takeIf { it > 0 },
            )
            if (selectedApps.isEmpty() && unlistedApps.isEmpty()) {
                Text(
                    stringResource(R.string.stack_apps_required),
                    color = colors.text2,
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                val removeLabel = stringResource(R.string.remove_from_stack)
                Column(verticalArrangement = Arrangement.spacedBy(ZapSpacing.space1)) {
                    selectedApps.forEach { app ->
                        SelectedAppRow(
                            app = app,
                            removeDescription = removeLabel,
                            onRemove = { selectedApps.removeAll { it.appId == app.appId } },
                            modifier = Modifier.testTag("stackEditorSelected:${app.appId}"),
                        )
                    }
                }
            }

            ZapSearchField(
                value = state.searchQuery,
                onValueChange = onSearchQueryChanged,
                placeholder = stringResource(R.string.stack_search_apps),
                leadingIcon = {
                    Icon(
                        painterResource(R.drawable.ic_search),
                        contentDescription = null,
                        tint = colors.text3,
                        modifier = Modifier.size(18.dp),
                    )
                },
                trailingIcon = if (state.searchQuery.isNotEmpty()) {
                    {
                        IconButton(onClick = { onSearchQueryChanged("") }, modifier = Modifier.size(32.dp)) {
                            Icon(
                                painterResource(R.drawable.ic_close),
                                contentDescription = stringResource(R.string.clear_search),
                                tint = colors.text3,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                } else {
                    null
                },
                modifier = Modifier.fillMaxWidth().testTag("stackEditorAppSearch"),
            )

            if (state.searchQuery.isNotBlank()) {
                if (state.searchResults.isEmpty()) {
                    StatusText(stringResource(R.string.stack_no_matching_apps), Modifier.testTag("stackEditorNoMatches"))
                } else {
                    val selectedIds = selectedApps.mapTo(HashSet(), AppRecord::appId)
                    Column(verticalArrangement = Arrangement.spacedBy(ZapSpacing.space1)) {
                        state.searchResults.forEach { app ->
                            val picked = app.appId in selectedIds
                            AppPickerResultRow(
                                app = app,
                                selected = picked,
                                onClick = {
                                    if (picked) selectedApps.removeAll { it.appId == app.appId }
                                    else selectedApps.add(app)
                                },
                                modifier = Modifier.testTag("stackEditorResult:${app.appId}"),
                            )
                        }
                    }
                }
            }

            state.error?.let { StatusText(it, Modifier.testTag("stackEditorError")) }

            val hasApps = selectedApps.isNotEmpty() || unlistedApps.isNotEmpty()
            ZapButton(
                text = stringResource(if (editing) R.string.save else R.string.create),
                onClick = {
                    val coords = (selectedApps.map { AppCoordinate(it.eventPubkey, it.appId) } + unlistedApps)
                        .distinctBy(AppCoordinate::appId)
                    onSubmit(name.text.toString(), description.text.toString(), coords)
                },
                enabled = name.text.isNotBlank() && hasApps && !state.saving,
                loading = state.saving,
                modifier = Modifier.fillMaxWidth().height(ZapSize.controlLarge).testTag("stackEditorSubmit"),
            )
        }
    }
}

@Composable
private fun SelectedAppRow(
    app: AppRecord,
    removeDescription: String,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ZapSpacing.space3),
        modifier = modifier.fillMaxWidth().heightIn(min = ZapSize.control),
    ) {
        AppIcon(title = app.name, iconUrl = app.iconUrl, iconFile = app.iconFile, size = 32.dp)
        Text(
            text = app.name,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        ZapIconButton(
            icon = R.drawable.ic_close,
            contentDescription = removeDescription,
            onClick = onRemove,
            style = ZapButtonStyle.Ghost,
            modifier = Modifier.testTag("stackEditorRemove:${app.appId}"),
        )
    }
}

@Composable
private fun AppPickerResultRow(
    app: AppRecord,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ZapTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ZapSpacing.space3),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = ZapSize.control)
            .clip(RoundedCornerShape(ZapRadius.md))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = ZapSpacing.space1),
    ) {
        AppIcon(title = app.name, iconUrl = app.iconUrl, iconFile = app.iconFile, size = 32.dp)
        Column(Modifier.weight(1f)) {
            Text(
                text = app.name,
                color = colors.text,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = app.appId,
                color = colors.text3,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            painterResource(if (selected) R.drawable.ic_check else R.drawable.ic_plus),
            contentDescription = null,
            tint = if (selected) colors.actionText else colors.text2,
            modifier = Modifier.size(20.dp),
        )
    }
}

/**
 * Connects [StackEditorSheet] to [StackEditorViewModel], resetting transient form state on close and
 * forwarding [SavedStack] once published.
 */
@Composable
internal fun StackEditorHost(
    viewModel: StackEditorViewModel,
    state: StackEditorUiState,
    onDismiss: () -> Unit,
    onSaved: (SavedStack) -> Unit = {},
    existing: StackRecord? = null,
    initialApps: List<AppRecord> = emptyList(),
) {
    LaunchedEffect(state.saved) {
        val saved = state.saved ?: return@LaunchedEffect
        viewModel.reset()
        onDismiss()
        onSaved(saved)
    }
    StackEditorSheet(
        state = state,
        onSearchQueryChanged = viewModel::onSearchQueryChanged,
        onSignIn = viewModel::signIn,
        onSubmit = { name, description, apps ->
            viewModel.save(name, description, apps, existingIdentifier = existing?.identifier)
        },
        onDismiss = {
            viewModel.reset()
            onDismiss()
        },
        existing = existing,
        initialApps = initialApps,
    )
}
