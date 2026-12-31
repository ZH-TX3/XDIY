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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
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
import com.github.avbox.shared.ui.resources.*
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

/** 拖动把手文案（无障碍 + hover 提示）。 */
const val SOURCE_DRAG_HANDLE_DESC = "拖动排序" // i18n: keep

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VodSourceList(
    state: ConfigManageUiState,
    actions: ConfigManageUiActions,
    focusManager: FocusManager,
) {
    val sourceList = state.mergedSources
    // 拖动中只在 UI 层临时重排预览，松手才经 actions.moveSource 单次落 KV
    var localOrder by remember { mutableStateOf<List<MergedSourceUi>?>(null) }
    val display = localOrder ?: sourceList
    var draggingKey by remember { mutableStateOf<String?>(null) }
    var draggingOffset by remember { mutableFloatStateOf(0f) }
    var dragStartUrls by remember { mutableStateOf<List<String>>(emptyList()) }
    val listState = rememberLazyListState()
    val edgePx = with(LocalDensity.current) { 72.dp.toPx() }
    val scrollStepPx = with(LocalDensity.current) { 6.dp.toPx() }
    val probingCount = state.probing.size

    fun reorderByDrag() {
        val key = draggingKey ?: return
        val order = localOrder ?: return
        val from = order.indexOfFirst { it.url == key }
        if (from < 0) return
        val draggedInfo = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return
        // 等布局追上上一轮换位后再判断下一格，避免同帧连续事件算错槽位
        if (draggedInfo.index != from) return
        val rawTarget = dragTargetIndex(listState, key, draggingOffset) ?: return
        // 激活源钉第一：其余卡片最低只能落到第 2 位，预览与落定后 merge 结果一致
        val minTarget = if (order.firstOrNull()?.active == true) 1 else 0
        val target = rawTarget.coerceIn(maxOf(minTarget, from - 1), minOf(order.lastIndex, from + 1))
        if (target == from) return
        val shift = draggedItemShift(listState, from, target)
        localOrder = order.toMutableList().apply { add(target, removeAt(from)) }
        draggingOffset -= shift
    }

    fun clearDrag() {
        localOrder = null
        draggingKey = null
        draggingOffset = 0f
        dragStartUrls = emptyList()
    }

    // 拖到视口上下边缘自动滚动，滚完按新位置继续换位，支持跨屏搬移
    LaunchedEffect(draggingKey) {
        val key = draggingKey ?: return@LaunchedEffect
        while (draggingKey == key) {
            withFrameNanos { }
            if (draggingKey != key) break
            val layoutInfo = listState.layoutInfo
            val info = layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: continue
            val center = info.offset + draggingOffset + info.size / 2f
            val topEdge = layoutInfo.viewportStartOffset + edgePx
            val bottomEdge = layoutInfo.viewportEndOffset - edgePx
            val speed = when {
                center < topEdge -> -scrollStepPx * ((topEdge - center) / edgePx).coerceIn(0.25f, 1f)
                center > bottomEdge -> scrollStepPx * ((center - bottomEdge) / edgePx).coerceIn(0.25f, 1f)
                else -> 0f
            }
            if (speed != 0f) {
                val consumed = listState.dispatchRawDelta(speed)
                if (consumed != 0f) {
                    draggingOffset += consumed
                    reorderByDrag()
                }
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 12.dp, top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "$BUILTIN_SECTION_TITLE ${display.size}",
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
            userScrollEnabled = draggingKey == null,
        ) {
            itemsIndexed(display, key = { _, entry -> entry.url }) { _, entry ->
                val isDragging = draggingKey == entry.url
                MergedSourceCard(
                    modifier = if (isDragging) {
                        Modifier
                            .zIndex(1f)
                            .graphicsLayer {
                                translationY = draggingOffset
                                shadowElevation = 16.dp.toPx()
                            }
                    } else {
                        Modifier.animateItem(
                            fadeInSpec = motionEffectsSpec(),
                            placementSpec = motionSpatialSpec(),
                            fadeOutSpec = motionEffectsSpec(),
                        )
                    },
                    entry = entry,
                    probing = entry.url in state.probing,
                    probe = state.probeResults[entry.url],
                    manageMode = state.manageMode,
                    selected = entry.raw in state.selected,
                    dragging = isDragging,
                    draggable = !state.manageMode && !entry.active,
                    onDragStart = {
                        if (localOrder == null) {
                            localOrder = sourceList
                            dragStartUrls = sourceList.map { it.url }
                        }
                        draggingKey = entry.url
                        draggingOffset = 0f
                        focusManager.clearFocus()
                    },
                    onDrag = { delta ->
                        draggingOffset += delta
                        reorderByDrag()
                    },
                    onDragEnd = {
                        val url = draggingKey
                        val order = localOrder
                        if (url != null && order != null) {
                            val finalUrls = order.map { it.url }
                            if (finalUrls != dragStartUrls) {
                                val targetIndex = finalUrls.indexOf(url)
                                if (targetIndex >= 0) actions.moveSource(url, targetIndex, finalUrls)
                            }
                        }
                        clearDrag()
                    },
                    onDragCancel = { clearDrag() },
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
 * 拖动位移 → 目标槽位：用 LazyListState 的 itemInfo 算被拖项中心越过的相邻项中点，
 * 返回目标项在 LazyColumn 中的数据位次（与 localOrder 一致）。
 */
private fun dragTargetIndex(listState: LazyListState, itemKey: String, offset: Float): Int? {
    val infos = listState.layoutInfo.visibleItemsInfo
    val dragged = infos.firstOrNull { it.key == itemKey } ?: return null
    val draggedCenter = dragged.offset + offset + dragged.size / 2f
    val next = infos.firstOrNull {
        it.key != itemKey && it.offset > dragged.offset && it.offset + it.size / 2f < draggedCenter
    }
    if (next != null) return next.index
    val prev = infos.lastOrNull {
        it.key != itemKey && it.offset < dragged.offset && it.offset + it.size / 2f > draggedCenter
    }
    return prev?.index
}

/**
 * 被拖项从 from 槽换到相邻 to 槽后的槽位偏移量，反抵消 translationY 避免视觉跳变。
 * 卡片可展开导致高度不一，不能简单用两项 offset 相减，按目标项高度 + 间距计算新槽位。
 */
private fun draggedItemShift(listState: LazyListState, fromIndex: Int, toIndex: Int): Float {
    val infos = listState.layoutInfo.visibleItemsInfo
    val dragged = infos.firstOrNull { it.index == fromIndex } ?: return 0f
    val target = infos.firstOrNull { it.index == toIndex } ?: return 0f
    return if (toIndex > fromIndex) {
        val spacing = target.offset - (dragged.offset + dragged.size)
        (target.size + spacing).toFloat()
    } else {
        val spacing = dragged.offset - (target.offset + target.size)
        -(target.size + spacing).toFloat()
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MergedSourceCard(
    entry: MergedSourceUi,
    probing: Boolean,
    probe: ProbeResultUi?,
    manageMode: Boolean,
    selected: Boolean,
    dragging: Boolean,
    draggable: Boolean,
    onDragStart: () -> Unit,
    onDrag: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    modifier: Modifier = Modifier,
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
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        color = MaterialTheme.colorScheme.cardContainer,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (draggable) {
                Spacer(Modifier.width(8.dp))
                SourceDragHandle(
                    dragKey = entry.url,
                    dragging = dragging,
                    onDragStart = onDragStart,
                    onDrag = onDrag,
                    onDragEnd = onDragEnd,
                    onDragCancel = onDragCancel,
                )
            }
            // 卡片主体独立可点/长按；把手是兄弟节点，长按拖动不会误触管理选择
            Column(
                modifier = Modifier
                    .weight(1f)
                    .combinedClickable(
                        onClick = {
                            if (manageMode && entry.raw.isNotEmpty()) onClick() else expanded = !expanded
                        },
                        onLongClick = onLongClick,
                    )
                    .padding(start = if (draggable) 8.dp else 16.dp, top = 10.dp, bottom = 10.dp),
            ) {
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
            MergedSourceControl(
                entry = entry,
                manageMode = manageMode,
                selected = selected,
                onSelectToggle = onClick,
                onSwitch = onSwitch,
                onAdd = onAdd,
            )
            Spacer(Modifier.width(8.dp))
        }
    }
}

@Composable
private fun SourceDragHandle(
    dragKey: String,
    dragging: Boolean,
    onDragStart: () -> Unit,
    onDrag: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
) {
    val currentOnDragStart by rememberUpdatedState(onDragStart)
    val currentOnDrag by rememberUpdatedState(onDrag)
    val currentOnDragEnd by rememberUpdatedState(onDragEnd)
    val currentOnDragCancel by rememberUpdatedState(onDragCancel)
    Box(
        modifier = Modifier
            .size(40.dp)
            .glassSurface(CircleShape, MaterialTheme.colorScheme.surfaceBright)
            .graphicsLayer {
                alpha = if (dragging) 1f else 0.72f
                scaleX = if (dragging) 1.06f else 1f
                scaleY = if (dragging) 1.06f else 1f
            }
            .pointerInput(dragKey) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { currentOnDragStart() },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        currentOnDrag(dragAmount.y)
                    },
                    onDragEnd = { currentOnDragEnd() },
                    onDragCancel = { currentOnDragCancel() },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Filled.DragHandle,
            contentDescription = SOURCE_DRAG_HANDLE_DESC,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp),
        )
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
