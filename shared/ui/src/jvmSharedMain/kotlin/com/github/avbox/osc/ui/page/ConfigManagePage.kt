package com.github.avbox.osc.ui.page

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
<<<<<<< Updated upstream
import androidx.compose.foundation.lazy.LazyListItemInfo
=======
>>>>>>> Stashed changes
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.zIndex
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.zIndex
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.github.avbox.osc.ui.components.AVBoxAlertDialog
import com.github.avbox.osc.ui.components.AVBoxBottomSheet
import com.github.avbox.osc.ui.components.AppTopBarScaffold
import com.github.avbox.osc.ui.components.CapsuleSegmentedButton
import com.github.avbox.osc.ui.components.LoadState
import com.github.avbox.osc.ui.components.LoadStateOverlay
import com.github.avbox.osc.ui.components.LoadStateOverlayData
import com.github.avbox.osc.ui.components.LocalSheetDismiss
import com.github.avbox.osc.ui.components.LocalSheetDismissThen
import com.github.avbox.osc.ui.components.RowLeadingIcon
import com.github.avbox.osc.ui.components.SegmentOption
import com.github.avbox.osc.ui.components.SettingsCard
import com.github.avbox.osc.ui.components.SettingsCardPosition
import com.github.avbox.osc.ui.components.SettingsGroup
import com.github.avbox.osc.ui.components.SettingsOptionRow
import com.github.avbox.osc.ui.components.SettingsSwitch
import com.github.avbox.osc.ui.components.SettingsSwitchRow
import com.github.avbox.osc.ui.components.TopBarActionBox
import com.github.avbox.osc.ui.components.clearFocusOnDrag
import com.github.avbox.osc.ui.components.motionEffectsSpec
import com.github.avbox.osc.ui.components.motionSpatialSpec
import com.github.avbox.osc.ui.components.glassSurface
import com.github.avbox.osc.ui.platform.PlatformBackHandler
import com.github.avbox.osc.ui.platform.PlatformToast
import com.github.avbox.osc.ui.theme.cardContainer
import com.github.avbox.osc.ui.uniqueLazyKeys
import com.github.avbox.osc.util.HistoryHelper
import kotlinx.coroutines.launch
import com.github.avbox.shared.ui.resources.*
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

private fun badgeText(name: String, url: String, emptyText: String): String = when {
    name.isNotEmpty() -> name
    url.isEmpty() -> emptyText
    else -> url.substringAfter("://").substringBefore('/').ifEmpty { url }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ConfigManageScreen(
    state: ConfigManageUiState,
    actions: ConfigManageUiActions,
    onNavigateBack: () -> Unit,
    showLive: Boolean = true,
) {
    var rawMode by rememberSaveable { mutableStateOf(ConfigMode.Vod) }
    val mode = if (showLive || rawMode != ConfigMode.Live) rawMode else ConfigMode.Vod
    var addDialogOpen by remember { mutableStateOf(false) }
    var repoSheetOpen by remember { mutableStateOf(false) }

    val isVod = mode == ConfigMode.Vod
    val isTmdb = mode == ConfigMode.Tmdb
    val currentItems = if (isVod) state.vodItems else state.liveItems

    val configOverlay = if (isVod && currentItems.isEmpty() && state.builtinSources.isEmpty()) {
        LoadStateOverlayData(
            state = LoadState.Empty,
            emptyText = stringResource(Res.string.config_empty_subscribe),
            emptyIconRes = Res.drawable.ic_empty_record,
        )
    } else {
        null
    }

    LaunchedEffect(state.toastEvent) {
        state.toastEvent?.let {
            PlatformToast.show(it)
            actions.clearToast()
        }
    }

    LaunchedEffect(mode) {
        actions.onModeChanged()
        repoSheetOpen = false
    }

    PlatformBackHandler(enabled = state.manageMode) { actions.exitManageMode() }

    val canSwitchRepo = !isTmdb && if (isVod) {
        HistoryHelper.isApiLineUrl(state.activeUrl)
    } else {
        state.liveApiLineMode && HistoryHelper.isLiveApiLineUrl(state.liveActiveUrl)
    }

    val repoEntries = if (isVod) HistoryHelper.getApiLines() else HistoryHelper.liveApiLines()

    val repoActiveUrl = if (isVod) state.activeUrl else state.liveActiveUrl

    val focusManager = LocalFocusManager.current

    val noSourceText = stringResource(Res.string.config_no_source)
    val vodBadge = remember(state.vodItems, state.activeUrl, noSourceText) {
        badgeText(
            state.vodItems.firstOrNull { parseSubscribe(it).url == state.activeUrl }
                ?.let { parseSubscribe(it).name }.orEmpty(),
            state.activeUrl,
            noSourceText,
        )
    }
    AppTopBarScaffold(
        titleContent = {
            Text(
                text = stringResource(Res.string.settings_config_manage),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        },
        navigationIcon = {
            TopBarActionBox(
                Res.drawable.ic_arrow_left,
                stringResource(Res.string.common_back),
                onClick = { if (state.manageMode) actions.exitManageMode() else onNavigateBack() },
            )
        },
        actions = {
            val effectsSpec = motionEffectsSpec<Float>()
            val spatialSpec = motionSpatialSpec<Float>()
            AnimatedContent(
                targetState = state.manageMode && currentItems.isNotEmpty() && !isTmdb,
                transitionSpec = {
                    (fadeIn(animationSpec = effectsSpec) +
                        scaleIn(initialScale = 0.8f, animationSpec = spatialSpec))
                        .togetherWith(fadeOut(animationSpec = effectsSpec))
                },
                label = "configTopAction",
            ) { managing ->
                if (managing) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ManageActionIcon(
                            iconRes = Res.drawable.ic_edit,
                            contentDescription = stringResource(Res.string.common_edit),
                            enabled = state.selected.size == 1,
                            onClick = {
                                actions.openEdit(state.selected.firstOrNull()?.let { parseSubscribe(it) })
                            },
                        )
                        ManageActionIcon(
                            iconRes = Res.drawable.ic_delete,
                            contentDescription = stringResource(Res.string.common_delete),
                            enabled = state.selected.isNotEmpty(),
                            onClick = {
                                actions.deleteSelected(
                                    if (isVod) SubscribeMode.Vod else SubscribeMode.Live,
                                )
                            },
                        )
                    }
                } else {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (!isTmdb) {
                            if (canSwitchRepo) {
                                TopBarActionBox(
                                    iconRes = Res.drawable.ic_switch_repo,
                                    contentDescription = stringResource(Res.string.config_switch_repo),
                                    onClick = { repoSheetOpen = true },
                                )
                            }
                            TopBarActionBox(
                                iconRes = Res.drawable.ic_subscribe_add,
                                contentDescription = if (isVod) {
                                    stringResource(Res.string.config_add_subscribe)
                                } else {
                                    stringResource(Res.string.config_add_live_source)
                                },
                                onClick = { addDialogOpen = true },
                            )
                        }
                    }
                }
            }
        },
    ) { topPad, _ ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(onTap = { focusManager.clearFocus() })
                },
        ) {
            CapsuleSegmentedButton(
                options = buildList {
                    add(
                        SegmentOption(
                            label = stringResource(Res.string.common_vod),
                            value = ConfigMode.Vod,
                            iconPainter = painterResource(Res.drawable.ic_config_vod),
                        ),
                    )
                    add(
                        SegmentOption(
                            label = stringResource(Res.string.common_tmdb),
                            value = ConfigMode.Tmdb,
                            iconPainter = painterResource(Res.drawable.ic_config_tmdb),
                        ),
                    )
                    if (showLive) {
                        add(
                            SegmentOption(
                                label = stringResource(Res.string.common_live),
                                value = ConfigMode.Live,
                                iconPainter = painterResource(Res.drawable.ic_config_live),
                            ),
                        )
                    }
                },
                selectedValue = mode,
                onOptionSelected = { rawMode = it },
                containerColor = MaterialTheme.colorScheme.surfaceBright,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = topPad + 8.dp),
            )
            val segmentSpatialSpec = motionSpatialSpec<IntOffset>()
            val segmentEffectsSpec = motionEffectsSpec<Float>()
            AnimatedContent(
                targetState = mode,
                transitionSpec = {
                    val toRight = targetState.ordinal > initialState.ordinal
                    (
                        slideInHorizontally(segmentSpatialSpec) { full ->
                            if (toRight) full / 4 else -full / 4
                        } + fadeIn(segmentEffectsSpec)
                        ).togetherWith(
                        slideOutHorizontally(segmentSpatialSpec) { full ->
                            if (toRight) -full / 4 else full / 4
                        } + fadeOut(segmentEffectsSpec)
                    )
                },
                label = "configSegment",
            ) { m ->
                val vodMode = m == ConfigMode.Vod
                val configItems = if (vodMode) state.vodItems else state.liveItems
                if (m == ConfigMode.Tmdb) {
                    ConfigTmdbScreen(
                        state = state.tmdb,
                        actions = actions.tmdb,
                        testing = state.tmdbTesting,
                    )
                } else if (vodMode) {
                    VodSourceList(
                        state = state,
                        actions = actions,
                        focusManager = focusManager,
                    )
                } else if (configItems.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        FollowVodCard(
                            checked = state.liveFollow,
                            subtitle = if (state.activeUrl.isEmpty()) {
                                stringResource(Res.string.config_no_vod_source)
                            } else {
                                stringResource(Res.string.config_current_vod_source, vodBadge)
                            },
                            onFollow = { actions.followLiveNow() },
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(start = 16.dp, end = 16.dp, top = 24.dp),
                        )
                    }
                } else {
                    val ordered = remember(
                        configItems,
                        state.liveActiveUrl,
                        state.liveFollow,
                    ) {
                        configItems.sortedByDescending {
                            val url = parseSubscribe(it).url
                            !state.liveFollow && url == state.liveActiveUrl
                        }
                    }
                    val orderedKeys = remember(ordered) { ordered.uniqueLazyKeys { "Live#$it" } }
                    LazyColumn(
                        state = rememberLazyListState(),
                        modifier = Modifier
                            .fillMaxSize()
                            .clearFocusOnDrag(focusManager),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 24.dp,
                            bottom = 8.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        item(key = "Live#follow") {
                            FollowVodCard(
                                checked = state.liveFollow,
                                subtitle = if (state.activeUrl.isEmpty()) {
                                    stringResource(Res.string.config_no_vod_source)
                                } else {
                                    stringResource(Res.string.config_current_vod_source, vodBadge)
                                },
                                onFollow = { actions.followLiveNow() },
                                modifier = Modifier.animateItem(
                                    fadeInSpec = motionEffectsSpec(),
                                    placementSpec = motionSpatialSpec(),
                                    fadeOutSpec = motionEffectsSpec(),
                                ),
                            )
                        }
                        itemsIndexed(ordered, key = { index, _ -> orderedKeys.getOrElse(index) { "__idx_$index" } }) { _, value ->
                            val item = parseSubscribe(value)
                            val inUse = !state.liveFollow && (
                                item.url == state.liveActiveUrl ||
                                    HistoryHelper.isLiveApiLineSourceOf(item.url, state.liveActiveUrl)
                                )
                            SubscribeCard(
                                modifier = Modifier.animateItem(
                                    fadeInSpec = motionEffectsSpec(),
                                    placementSpec = motionSpatialSpec(),
                                    fadeOutSpec = motionEffectsSpec(),
                                ),
                                item = item,
                                active = inUse,
                                disabled = item.url in state.disabledUrls,
                                manageMode = state.manageMode,
                                selected = value in state.selected,
                                onClick = {
                                    if (state.manageMode) {
                                        actions.toggleSelected(value)
                                    } else {
                                        actions.requestSwitch(item, false)
                                    }
                                },
                                onLongClick = {
                                    actions.longPressSelect(value)
                                },
                                onCheckedChange = { checked ->
                                    if (checked) {
                                        actions.requestSwitch(item, false)
                                    } else {
                                        actions.followLiveNow()
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
        LoadStateOverlay(
            data = configOverlay,
            modifier = Modifier.fillMaxSize(),
        )
    }

    val editing = state.editTarget
    if (addDialogOpen || editing != null) {
        AddSubscribeDialog(
            title = if (editing != null) {
                if (isVod) stringResource(Res.string.config_edit_subscribe) else stringResource(Res.string.config_edit_live_source)
            } else {
                if (isVod) stringResource(Res.string.config_add_subscribe) else stringResource(Res.string.config_add_live_source)
            },
            urlSupportingText = if (isVod) "" else stringResource(Res.string.config_live_source_hint),
            initialName = editing?.name.orEmpty(),
            initialUrl = editing?.url.orEmpty(),
            onDismiss = {
                addDialogOpen = false
                actions.closeEdit()
            },
            onSave = { name, url ->
                if (editing != null) {
                    actions.commitEdit(isVod, editing, name, url)
                } else {
                    actions.commitAdd(isVod, name, url)
                }
                addDialogOpen = false
            },
            onPickFile = actions.pickLocalFile,
        )
    }

    val pending = state.pendingSwitch
    if (pending != null) {
        AVBoxAlertDialog(
            onDismissRequest = { actions.cancelPendingSwitch() },
            title = { Text(stringResource(Res.string.dialog_source_disabled_title)) },
            text = {
                Text(stringResource(Res.string.dialog_source_disabled_message, pending.item.name))
            },
            confirmButton = {
                val dismissThen = LocalSheetDismissThen.current
                TextButton(onClick = { dismissThen { actions.enableAndSwitch() } }) {
                    Text(stringResource(Res.string.dialog_source_disabled_confirm))
                }
            },
            dismissButton = {
                val dismissAnimated = LocalSheetDismiss.current
                TextButton(onClick = { dismissAnimated() }) { Text(stringResource(Res.string.common_cancel)) }
            },
        )
    }

    if (repoSheetOpen) {
        RepoSwitchSheet(
            entries = repoEntries,
            activeUrl = repoActiveUrl,
            disabledUrls = state.disabledUrls,
            onDismiss = { repoSheetOpen = false },
            onSelect = { url ->
                val name = HistoryHelper.apiLineName(
                    repoEntries.firstOrNull { HistoryHelper.apiLineUrl(it) == url }.orEmpty(),
                )
                actions.requestSwitch(SubscribeSource(name, url), isVod)
            },
        )
    }
}

@Composable
private fun RepoSwitchSheet(
    entries: List<String>,
    activeUrl: String,
    disabledUrls: Set<String>,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
) {
    val dismissAnimated = LocalSheetDismiss.current
    var accepted by remember { mutableStateOf(false) }
    AVBoxBottomSheet(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.config_switch_repo),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        SettingsGroup(
            title = null,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
        ) {
            entries.forEachIndexed { index, entry ->
                val url = HistoryHelper.apiLineUrl(entry)
                SettingsCard(
                    position = when {
                        entries.size <= 1 -> SettingsCardPosition.SINGLE
                        index == 0 -> SettingsCardPosition.FIRST
                        index == entries.size - 1 -> SettingsCardPosition.LAST
                        else -> SettingsCardPosition.MIDDLE
                    },
                    color = MaterialTheme.colorScheme.surfaceBright,
                ) {
                    SettingsOptionRow(
                        title = HistoryHelper.apiLineName(entry),
                        selected = url == activeUrl,
                        onClick = onClick@{
                            if (accepted) return@onClick
                            accepted = true
                            if (url.isNotEmpty() && url != activeUrl) onSelect(url)
                            dismissAnimated()
                        },
                        trailing = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (url in disabledUrls) {
                                    DisabledSourceTag()
                                    Spacer(Modifier.width(8.dp))
                                }
                                Text(
                                    text = url,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 180.dp),
                                )
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun FollowVodCard(
    checked: Boolean,
    subtitle: String,
    onFollow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsCard(position = SettingsCardPosition.SINGLE, modifier = modifier) {
        SettingsSwitchRow(
            title = stringResource(Res.string.live_follow_vod_source),
            leadingIconRes = Res.drawable.ic_subscribe_source,
            subtitle = subtitle,
            subtitleMaxLines = 1,
            checked = checked,
            onCheckedChange = { next -> if (next) onFollow() },
            modifier = Modifier.padding(vertical = 6.dp),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SubscribeCard(
    item: SubscribeSource,
    active: Boolean,
    disabled: Boolean,
    manageMode: Boolean,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onCheckedChange: (Boolean) -> Unit,
) {
    val shape = RoundedCornerShape(28.dp)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        color = MaterialTheme.colorScheme.cardContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RowLeadingIcon(Res.drawable.ic_subscribe_source, enabled = true)
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = item.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (disabled) {
                        Spacer(Modifier.width(8.dp))
                        DisabledSourceTag()
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = item.url,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(12.dp))
            val rowSpatialSpec = motionSpatialSpec<Float>()
            val rowEffectsSpec = motionEffectsSpec<Float>()
            AnimatedContent(
                targetState = manageMode,
                transitionSpec = {
                    (fadeIn(animationSpec = rowEffectsSpec) +
                        scaleIn(initialScale = 0.7f, animationSpec = rowSpatialSpec))
                        .togetherWith(fadeOut(animationSpec = rowEffectsSpec))
                },
                label = "configRowControl",
            ) { managing ->
                if (managing) {
                    Checkbox(checked = selected, onCheckedChange = { onClick() })
                } else {
                    SettingsSwitch(checked = active, onCheckedChange = onCheckedChange)
                }
            }
        }
    }
}

@Composable
private fun DisabledSourceTag() {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Text(
            text = stringResource(Res.string.config_source_disabled_tag),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun AddSubscribeDialog(
    title: String,
    urlSupportingText: String,
    initialName: String,
    initialUrl: String,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit,
    onPickFile: (onPicked: (name: String, api: String) -> Unit) -> Unit,
) {
    var name by remember { mutableStateOf(initialName) }
    var url by remember { mutableStateOf(initialUrl) }
    val urlHint: (@Composable () -> Unit)? = if (urlSupportingText.isEmpty()) {
        null
    } else {
        {
            Text(
                text = urlSupportingText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    AVBoxAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .glassSurface(CircleShape, MaterialTheme.colorScheme.surfaceBright)
                        .clickable {
                            onPickFile { pickedName, pickedApi ->
                                url = pickedApi
                                if (name.isBlank()) name = pickedName
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(Res.drawable.ic_file_choose),
                        contentDescription = stringResource(Res.string.config_pick_local),
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(stringResource(Res.string.config_field_name)) },
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(stringResource(Res.string.config_field_url)) },
                    supportingText = urlHint,
                )
            }
        },
        confirmButton = {
            val dismissThen = LocalSheetDismissThen.current
            TextButton(
                onClick = { dismissThen { onSave(name.trim(), url.trim()) } },
                enabled = url.isNotBlank(),
            ) { Text(stringResource(Res.string.common_save)) }
        },
    )
}

private const val BUILTIN_SECTION_TITLE = "推荐源" // i18n: keep
private const val BUILTIN_IMPORT_ALL = "一键导入全部" // i18n: keep
private const val BUILTIN_ADD = "添加" // i18n: keep
private const val BUILTIN_SWITCH = "切换" // i18n: keep
private const val BUILTIN_IN_USE = "使用中" // i18n: keep
private const val BUILTIN_PROBE_ALL = "全部测活" // i18n: keep
private const val BUILTIN_PROBING = "测活中…" // i18n: keep
private const val BUILTIN_PROBE_OK = "✅"
private const val BUILTIN_PROBE_FAIL = "❌"
private const val BUILTIN_PROBE_USABLE = "可用" // i18n: keep
private const val BUILTIN_PROBE_FAILED = "失败" // i18n: keep
private const val BUILTIN_GUARD_TAG = "加固·跳蛛" // i18n: keep
private const val BUILTIN_GUARD_HINT = "该配置的爬虫 jar 为加固版，已跳过（详见 README）" // i18n: keep

private fun builtinKindLabel(kind: String): String = when (kind) {
    "json", "json_comments" -> "JSON"
    "image" -> "图片" // i18n: keep
    "multi" -> "多仓" // i18n: keep
    else -> kind.ifEmpty { "源" } // i18n: keep
}

private fun builtinUnit(kind: String): String = if (kind == "multi") "仓" else "站" // i18n: keep

private fun builtinCountText(item: BuiltinSourceUi?): String {
    val usable = item?.usableSites
    val sites = item?.sites ?: 0
    val unit = builtinUnit(item?.kind.orEmpty())
    return when {
        usable == null -> if (sites > 0) "$sites $unit" else ""
        sites > 0 && usable != sites -> "可用 $usable/$sites $unit" // i18n: keep
        else -> "可用 $usable $unit" // i18n: keep
    }
}

private data class BuiltinProbeStatus(val text: String, val ok: Boolean?)

private fun probeSummary(ok: Boolean, sites: Int, latencyMs: Long?, kind: String, note: String): String {
    if (!ok) return "$BUILTIN_PROBE_FAIL ${note.ifEmpty { BUILTIN_PROBE_FAILED }.removePrefix("HTTP ")}"
    val parts = ArrayList<String>(3)
    parts.add(BUILTIN_PROBE_OK)
    if (sites > 0) parts.add("$sites ${builtinUnit(kind)}") else parts.add(BUILTIN_PROBE_USABLE)
    if (latencyMs != null && latencyMs > 0) parts.add("${latencyMs}ms")
    return parts.joinToString(" · ")
}

private fun builtinProbeStatus(
    item: BuiltinSourceUi,
    probe: ProbeResultUi?,
    probing: Boolean,
): BuiltinProbeStatus = when {
    probing -> BuiltinProbeStatus(BUILTIN_PROBING, null)
    probe != null -> BuiltinProbeStatus(
        probeSummary(probe.ok, probe.sites, probe.latencyMs, probe.kind, probe.note),
        probe.ok,
    )
    item.status.isNotEmpty() -> {
        val ok = item.status == "ok"
        val note = item.note.ifEmpty { item.httpCode?.let { "HTTP $it" }.orEmpty() }
        BuiltinProbeStatus(
            probeSummary(ok, item.sites, item.latencyMs, item.kind, note),
            ok,
        )
    }
    else -> BuiltinProbeStatus("", null)
}

/** 拖动把手文案（无障碍 + hover 提示） */
const val SOURCE_DRAG_HANDLE_DESC = "拖动排序" // i18n: keep

/** 拖动跟手期间的换位状态：手势作用于把手，落定前仅 UI 层换位，manualOrder 由 moveSource 落 KV。 */
private class VodDragState {
    /** 正在拖动的条目 key（mergedKeys 域），null = 没在拖 */
    var draggingKey by mutableStateOf<String?>(null)
    /** 被拖卡片相对其当前布局位的跟手偏移（px） */
    var touchDeltaY by mutableStateOf(0f)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VodSourceList(
    state: ConfigManageUiState,
    actions: ConfigManageUiActions,
    focusManager: FocusManager,
) {
    // 展示列表：拖动中用本地临时重排（拖离时换位预览），松手 moveSource 落定回灌 manualOrder
    var localOrder by remember { mutableStateOf<List<MergedSourceUi>?>(null) }
    var draggingKey by remember { mutableStateOf<String?>(null) }
    var draggingOffset by remember { mutableFloatStateOf(0f) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val merged = localOrder ?: state.mergedSources
    val mergedKeys = remember(merged) { merged.uniqueLazyKeys { it.url } }
    val keyToIndex = remember(mergedKeys) { mergedKeys.withIndex().associate { (i, k) -> k to i } }
    val probingCount = state.probing.size
    val listState = rememberLazyListState()
    val dragState = remember { VodDragState() }
    var rowHeightPx by remember { mutableStateOf(0) }
    // 拖动中锁列表滚动 + 悬浮卡片跟手（composition level，重排/落定都在这层）
    val dragEnabled = dragState.draggingKey != null
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 12.dp, top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "$BUILTIN_SECTION_TITLE ${merged.size}",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = actions.probeAll, enabled = probingCount == 0) {
                Text(
                    text = if (probingCount == 0) BUILTIN_PROBE_ALL else BUILTIN_PROBING,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            TextButton(onClick = actions.importAllBuiltin) {
                Text(text = BUILTIN_IMPORT_ALL, style = MaterialTheme.typography.labelLarge)
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .clearFocusOnDrag(focusManager),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 4.dp,
                bottom = 8.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            userScrollEnabled = !dragEnabled,
        ) {
            itemsIndexed(merged, key = { index, _ -> mergedKeys.getOrElse(index) { "__idx_$index" } }) { index, entry ->
<<<<<<< Updated upstream
                val isDragging = draggingKey == entry.url
                MergedSourceCard(
                    modifier = Modifier
                        .graphicsLayer {
                            translationY = if (isDragging) draggingOffset else 0f
                            shadowElevation = if (isDragging) 16.dp.toPx() else 0f
                        }
                        .zIndex(if (isDragging) 1f else 0f)
=======
                val itemKey = mergedKeys[index]
                val isDragging = dragState.draggingKey == itemKey
                MergedSourceCard(
                    modifier = Modifier
>>>>>>> Stashed changes
                        .animateItem(
                            fadeInSpec = motionEffectsSpec(),
                            placementSpec = motionSpatialSpec(),
                            fadeOutSpec = motionEffectsSpec(),
<<<<<<< Updated upstream
                        ),
=======
                        )
                        .zIndex(if (isDragging) 1f else 0f)
                        .graphicsLayer {
                            // 拖动中的悬浮感只作用在跟手偏移上；松手归零，布局完全交给列表手动重排
                            if (isDragging) {
                                translationY = dragState.touchDeltaY
                                if (dragState.touchDeltaY != 0f) shadowElevation = 16f
                            }
                        },
>>>>>>> Stashed changes
                    entry = entry,
                    draggable = !state.manageMode,
                    dragging = isDragging,
                    onDragStart = {
                        if (localOrder == null) localOrder = state.mergedSources
                        draggingKey = entry.url
                        draggingOffset = 0f
                        focusManager.clearFocus()
                    },
                    onDrag = { delta ->
                        draggingOffset += delta
                        val key = draggingKey ?: return@MergedSourceCard
                        val current = localOrder ?: return@MergedSourceCard
                        val from = keyToIndex[mergedKeys[index]] ?: return@MergedSourceCard
                        val target = dragTargetIndex(listState, key, draggingOffset) ?: return@MergedSourceCard
                        if (target != from) {
                            localOrder = current.toMutableList().apply {
                                add(target, removeAt(from))
                            }
                            draggingOffset -= draggedItemShift(listState, from, target)
                        }
                    },
                    onDragEnd = {
                        val url = draggingKey
                        val order = localOrder
                        if (url != null && order != null) {
                            // 落定：目标 index 以松手时展示位次为准，经 shared 层 resolveManualOrder 持久化
                            val targetIndex = order.indexOfFirst { it.url == url }.coerceAtLeast(0)
                            actions.moveSource(url, targetIndex, order.map { it.url })
                        }
                        localOrder = null
                        draggingKey = null
                        draggingOffset = 0f
                    },
                    probing = entry.url in state.probing,
                    probe = state.probeResults[entry.url],
                    manageMode = state.manageMode,
                    selected = entry.raw in state.selected,
                    isDragging = isDragging,
                    dragState = dragState,
                    dragModifier = Modifier
                        .onSizeChanged { if (it.height > 0) rowHeightPx = it.height }
                        .dragHandle(
                            itemKey = itemKey,
                            keys = { mergedKeys },
                            itemCount = { merged.size },
                            itemHeightPx = { rowHeightPx },
                            listState = listState,
                            state = dragState,
                            onSettled = { url, toIndex -> actions.moveSource(url, toIndex) },
                        ),
                    onClick = {
                        if (state.manageMode && entry.raw.isNotEmpty()) {
                            actions.toggleSelected(entry.raw)
                        }
                    },
                    onLongClick = {
                        if (entry.raw.isNotEmpty()) actions.longPressSelect(entry.raw)
                    },
                    onSwitch = {
                        actions.requestSwitch(SubscribeSource(entry.name, entry.url), true)
                    },
                    onAdd = {
                        entry.builtin?.let(actions.addBuiltin)
                    },
                )
            }
        }
    }
}

/**
<<<<<<< Updated upstream
 * 拖动位移 → 目标槽位：用 LazyListState 的 itemInfo 算被拖项中心越过的相邻项中点，
 * 返回目标项在可见列表里的位次（不含 header 的数据序，与 localOrder 一致）。
 */
private fun dragTargetIndex(listState: LazyListState, itemKey: String, offset: Float): Int? {
    val infos = listState.layoutInfo.visibleItemsInfo
    val dragged = infos.firstOrNull { it.key == itemKey } ?: return null
    val draggedCenter = dragged.offset + offset + dragged.size / 2f
    if (draggedCenter < 0f) return null
    val before = infos.lastOrNull { it.key != itemKey && it.offset + it.size / 2f > draggedCenter && it.offset < dragged.offset }
    val after = infos.firstOrNull { it.key != itemKey && it.offset + it.size / 2f < draggedCenter && it.offset > dragged.offset }
    return when {
        before != null -> infos.indexOf(before)
        after != null -> infos.indexOf(after)
        else -> null
    }
}

/** 被拖项从 from 槽换到 to 槽后，反抵消已渲染的 translationY，避免视觉跳变。 */
private fun draggedItemShift(listState: LazyListState, fromIndex: Int, toIndex: Int): Float {
    val infos = listState.layoutInfo.visibleItemsInfo
    val from = infos.getOrNull(fromIndex) ?: return 0f
    val to = infos.getOrNull(toIndex) ?: return 0f
    return (to.offset - from.offset).toFloat()
}
=======
 * 把手拖动重排（手写，零新依赖）：
 * - 长按把手进入拖动态（卡片主体 combinedClickable 不受影响，manageMode 长按选择不冲突）；
 * - 跟手期间实时换位：越过相邻卡片中线时交换元素（数据层换位，animateItem 出滑动动画）；
 * - 松手调 onSettled(url, 落点index) → moveSource 重建 manualOrder 并写 KV；
 * - 拖到视口上下边缘自动滚动，配合换位支持长列表整屏搬移。
 */
private fun Modifier.dragHandle(
    itemKey: String,
    keys: () -> List<String>,
    itemCount: () -> Int,
    itemHeightPx: () -> Int,
    listState: LazyListState,
    state: VodDragState,
    onSettled: (String, Int) -> Unit,
): Modifier = composed {
    val scope = rememberCoroutineScope()
    var accumulated by remember { mutableStateOf(0f) }
    pointerInput(itemKey) {
        detectDragGesturesAfterLongPress(
            onDragStart = { _ ->
                accumulated = 0f
                state.touchDeltaY = 0f
                state.draggingKey = itemKey
            },
            onDrag = { change, _ ->
                change.consume()
                val currentKeys = keys()
                val dragIndex = currentKeys.indexOf(state.draggingKey)
                if (dragIndex < 0) return@detectDragGesturesAfterLongPress
                accumulated += change.position.y - change.previousPosition.y
                state.touchDeltaY = accumulated
                // 越过相邻卡片中线 → 换位
                val rowHeight = itemHeightPx()
                if (rowHeight > 0) {
                    val steps = (accumulated / rowHeight).toInt()
                    if (steps != 0) {
                        val target = (dragIndex + steps).coerceIn(0, itemCount() - 1)
                        if (target != dragIndex) {
                            onSettled(currentKeys[dragIndex], target)
                            accumulated -= steps * rowHeight
                            state.touchDeltaY = accumulated
                        }
                    }
                }
                // 视口边缘自动滚动（把手 pointerInput 的坐标是把手局部系，够近似用）
                val pointerY = change.position.y
                val viewport = size.height.toFloat()
                val overscroll = when {
                    pointerY < DRAG_EDGE_PX -> pointerY - DRAG_EDGE_PX
                    pointerY > viewport - DRAG_EDGE_PX -> pointerY - (viewport - DRAG_EDGE_PX)
                    else -> 0f
                }
                if (overscroll != 0f) {
                    scope.launch {
                        listState.dispatchRawDelta(overscroll * DRAG_EDGE_SPEED_RATIO)
                    }
                }
            },
            onDragEnd = {
                val dragged = state.draggingKey
                val dragIndex = keys().indexOf(dragged)
                state.draggingKey = null
                state.touchDeltaY = 0f
                accumulated = 0f
                if (dragged != null && dragIndex >= 0) {
                    // 换位已实时落 manualOrder；终点再落一次幂等
                    onSettled(dragged, dragIndex)
                }
            },
            onDragCancel = {
                state.draggingKey = null
                state.touchDeltaY = 0f
                accumulated = 0f
            },
        )
    }
}

private const val DRAG_EDGE_PX = 90f
private const val DRAG_EDGE_SPEED_RATIO = 0.35f
>>>>>>> Stashed changes

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MergedSourceCard(
    entry: MergedSourceUi,
    probing: Boolean,
    probe: ProbeResultUi?,
    manageMode: Boolean,
    selected: Boolean,
    isDragging: Boolean,
    dragState: VodDragState,
    dragModifier: Modifier = Modifier,
    modifier: Modifier = Modifier,
    draggable: Boolean = false,
    dragging: Boolean = false,
    onDragStart: () -> Unit = {},
    onDrag: (Float) -> Unit = {},
    onDragEnd: () -> Unit = {},
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onSwitch: () -> Unit,
    onAdd: () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    val builtin = entry.builtin
    var expanded by remember(entry.url) { mutableStateOf(false) }
    val status = if (builtin != null) builtinProbeStatus(builtin, probe, probing) else BuiltinProbeStatus("", null)
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .combinedClickable(
                onClick = {
                    if (manageMode && entry.raw.isNotEmpty()) onClick() else expanded = !expanded
                },
                onLongClick = onLongClick,
            ),
        shape = shape,
        color = MaterialTheme.colorScheme.cardContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = entry.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(8.dp))
                    if (builtin?.spiderGuard == true) {
                        BuiltinGuardTag()
                        Spacer(Modifier.width(6.dp))
                    }
                    if (builtin != null) {
                        BuiltinKindTag(builtin.kind)
                    }
                    if (entry.disabled) {
                        Spacer(Modifier.width(6.dp))
                        DisabledSourceTag()
                    }
                }
                Spacer(Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val countText = builtinCountText(builtin)
                    Text(
                        text = if (countText.isEmpty()) entry.url else countText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (status.text.isNotEmpty()) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = status.text,
                            style = MaterialTheme.typography.labelSmall,
                            color = when (status.ok) {
                                true -> MaterialTheme.colorScheme.primary
                                false -> MaterialTheme.colorScheme.error
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                        )
                    }
                }
                if (expanded) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = entry.url,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (entry.note.isNotEmpty()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = entry.note,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (builtin?.spiderGuard == true) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = BUILTIN_GUARD_HINT,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            if (draggable) {
                Icon(
                    imageVector = Icons.Filled.DragHandle,
                    contentDescription = "拖动排序", // i18n: keep
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier
                        .size(28.dp)
                        .graphicsLayer(alpha = if (dragging) 1f else 0.7f)
                        .pointerInput(entry.url) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { onDragStart() },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    onDrag(dragAmount.y)
                                },
                                onDragEnd = { onDragEnd() },
                                onDragCancel = { onDragEnd() },
                            )
                        },
                )
                Spacer(Modifier.width(4.dp))
            }
            MergedSourceControl(
                entry = entry,
                manageMode = manageMode,
                selected = selected,
                onSelectToggle = onClick,
                onSwitch = onSwitch,
                onAdd = onAdd,
            )
            SourceDragHandle(
                visible = !manageMode && dragState.draggingKey == null,
                dragging = isDragging,
                dragModifier = dragModifier,
            )
        }
    }
}

@Composable
private fun MergedSourceControl(
    entry: MergedSourceUi,
    manageMode: Boolean,
    selected: Boolean,
    onSelectToggle: () -> Unit,
    onSwitch: () -> Unit,
    onAdd: () -> Unit,
) {
    if (manageMode && entry.subscribed) {
        Checkbox(checked = selected, onCheckedChange = { onSelectToggle() })
        return
    }
    when {
        // 当前激活源：徽章 + 开关（开关可点=关掉这个源），最直观
        entry.active -> Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
            ) {
                Text(
                    text = BUILTIN_IN_USE,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
            SettingsSwitch(checked = true, onCheckedChange = { onSwitch() })
        }
        // 已订阅非激活：开关（点=切换为当前源）
        entry.subscribed -> SettingsSwitch(checked = false, onCheckedChange = { onSwitch() })
        // 未订阅：添加按钮（加完原地变开关态）
        else -> TextButton(onClick = onAdd) {
            Text(text = BUILTIN_ADD)
        }
    }
}

/**
 * 拖动把手：仅非 manageMode 显示，把手区手势与卡片主体 combinedClickable 互不干扰。
 * 拖动态替换为不可拖占位（宽高一致，避免行高跳变）。
 */
@Composable
private fun SourceDragHandle(
    visible: Boolean,
    dragging: Boolean,
    dragModifier: Modifier,
) {
    val effectsSpec = motionEffectsSpec<Float>()
    AnimatedContent(
        targetState = visible,
        transitionSpec = { fadeIn(effectsSpec).togetherWith(fadeOut(effectsSpec)) },
        label = "sourceDragHandle",
    ) { shown ->
        if (shown) {
            Box(
                modifier = dragModifier
                    .size(40.dp)
                    .glassSurface(CircleShape, MaterialTheme.colorScheme.surfaceBright),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.DragHandle,
                    contentDescription = SOURCE_DRAG_HANDLE_DESC,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }
        } else {
            Spacer(Modifier.size(40.dp))
        }
    }
}

@Composable
private fun BuiltinGuardTag() {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
    ) {
        Text(
            text = BUILTIN_GUARD_TAG,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun BuiltinKindTag(kind: String) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Text(
            text = builtinKindLabel(kind),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}
