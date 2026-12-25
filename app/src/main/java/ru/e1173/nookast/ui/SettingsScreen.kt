@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package ru.e1173.nookast.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected as semanticsSelected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ru.e1173.nookast.R
import ru.e1173.nookast.designsystem.LocalLargeRows
import ru.e1173.nookast.designsystem.NookIcons
import ru.e1173.nookast.designsystem.NookSettingsGroup
import ru.e1173.nookast.designsystem.focusRing
import ru.e1173.nookast.designsystem.settingsTile
import ru.e1173.nookast.player.PlaybackUiState
import ru.e1173.nookast.player.QueueInsertionPosition
import ru.e1173.nookast.player.QueueSwipeAction
import ru.e1173.nookast.preferences.AppThemeMode

internal enum class SettingsSection(
    val titleResource: Int,
    val descriptionResource: Int,
) {
    PLAYER(R.string.settings_player_title, R.string.settings_player_description),
    DOWNLOADS(R.string.settings_downloads_title, R.string.settings_downloads_description),
    APPEARANCE(R.string.settings_appearance_title, R.string.settings_appearance_description),
    LISTS(R.string.settings_lists_title, R.string.settings_lists_description),
    SERVER(R.string.settings_server_title, R.string.settings_server_description),
    ABOUT(R.string.settings_about_title, R.string.settings_about_description),
}

/** A page inside a section (DEC-105): back goes to the page that opened it. */
internal enum class SettingsSubpage(val section: SettingsSection, val titleResource: Int, val parent: SettingsSubpage? = null) {
    DELIVERY(SettingsSection.APPEARANCE, R.string.settings_connection_story),
    PLAYLISTS(SettingsSection.LISTS, R.string.settings_dashboard_playlists),
    LABEL(SettingsSection.LISTS, R.string.hidden_label_title),
    TIMEZONE(SettingsSection.SERVER, R.string.server_settings_timezone),
    DIAGNOSTICS(SettingsSection.ABOUT, R.string.settings_diagnostics_title),
    JOURNAL(SettingsSection.ABOUT, R.string.diagnostics_journal_group, DIAGNOSTICS),
    DEVICE(SettingsSection.ABOUT, R.string.diagnostics_device_group, DIAGNOSTICS),
    NEWS(SettingsSection.ABOUT, R.string.update_whats_new),
    BUILD(SettingsSection.ABOUT, R.string.about_build_and_device),
    LICENCES(SettingsSection.ABOUT, R.string.licenses_title),
}

private val PlaceScrolls = mapSaver<MutableMap<String, ScrollState>>(
    save = { places -> places.mapValues { it.value.value } },
    restore = { saved -> saved.mapValuesTo(mutableMapOf()) { ScrollState(it.value as Int) } },
)

@Composable
internal fun SettingsScreen(
    serverUrl: String,
    queueState: QueueUiState,
    playbackState: PlaybackUiState,
    wide: Boolean,
    largeControls: Boolean,
    touchTarget: Dp,
    themeMode: AppThemeMode,
    onClose: () -> Unit,
    onRefresh: () -> Unit,
    onRunDiagnostics: () -> Unit,
    onSignOut: () -> Unit,
    onThemeModeChanged: (AppThemeMode) -> Unit,
    onDownloadWholeEpisodeChanged: (Boolean) -> Unit,
    onAheadCacheChanged: (Int) -> Unit,
    onSeekBackSecondsChanged: (Int) -> Unit,
    onSeekForwardSecondsChanged: (Int) -> Unit,
    onPlaybackStartQueuePositionChanged: (QueueInsertionPosition) -> Unit,
    onManualQueuePositionChanged: (QueueInsertionPosition) -> Unit,
    onQueueSwipeStartActionChanged: (QueueSwipeAction) -> Unit,
    onQueueSwipeEndActionChanged: (QueueSwipeAction) -> Unit,
    onClearAheadCache: () -> Unit,
    initialSectionForPreview: String? = null,
) {
    // One name for the open section or a page inside it, so that a recreated activity comes back to it.
    var place by rememberSaveable(initialSectionForPreview) { mutableStateOf(initialSectionForPreview) }
    val page = SettingsSubpage.entries.firstOrNull { it.name == place }
    val section = page?.section ?: SettingsSection.entries.firstOrNull { it.name == place }
    // Back from a page the section stands where it was left; opened anew it starts at the top.
    val scrolls = rememberSaveable(saver = PlaceScrolls) { mutableMapOf() }
    val open: (String) -> Unit = {
        scrolls -= it
        place = it
    }
    val back = { place = page?.let { (it.parent?.name ?: it.section.name) } }

    BackHandler {
        // Wide, the sections stand beside the open one: only a page inside a section has a way back.
        if (page != null || (!wide && section != null)) back() else onClose()
    }

    val content: @Composable (SettingsSection) -> Unit = { shown ->
        CompositionLocalProvider(LocalLargeRows provides largeControls) {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                val openPage: (SettingsSubpage) -> Unit = { open(it.name) }
                when (page) {
                    null -> when (shown) {
                        SettingsSection.PLAYER -> PlaybackSettings(playbackState, onSeekBackSecondsChanged, onSeekForwardSecondsChanged)
                        SettingsSection.DOWNLOADS -> DownloadsSettings(queueState, onDownloadWholeEpisodeChanged, onAheadCacheChanged, onClearAheadCache)
                        SettingsSection.APPEARANCE -> AppearanceSettings(themeMode, onThemeModeChanged, openPage)
                        SettingsSection.LISTS -> ListsSettings(
                            playlists = queueState.dashboard?.playlists.orEmpty(),
                            onManualPosition = onManualQueuePositionChanged,
                            onStartedPosition = onPlaybackStartQueuePositionChanged,
                            onSwipeStart = onQueueSwipeStartActionChanged,
                            onSwipeEnd = onQueueSwipeEndActionChanged,
                            onOpen = openPage,
                        )
                        SettingsSection.SERVER -> ServerSettings(serverUrl, queueState, onRefresh, onSignOut, openPage)
                        SettingsSection.ABOUT -> AboutSettings(openPage)
                    }
                    SettingsSubpage.DELIVERY -> DeliverySettings()
                    SettingsSubpage.PLAYLISTS -> HomePlaylistsSettings(queueState.dashboard?.playlists.orEmpty())
                    SettingsSubpage.LABEL -> HiddenLabelSettings(touchTarget)
                    SettingsSubpage.TIMEZONE -> TimezoneSettings()
                    SettingsSubpage.DIAGNOSTICS -> DiagnosticsSettings(playbackState, onRunDiagnostics, openPage)
                    SettingsSubpage.JOURNAL -> JournalSettings()
                    SettingsSubpage.DEVICE -> DeviceSettings()
                    SettingsSubpage.NEWS -> NewsSettings()
                    SettingsSubpage.BUILD -> BuildSettings(serverUrl)
                    SettingsSubpage.LICENCES -> LicensesPanel()
                }
            }
        }
    }

    if (wide) {
        // Wide (user, 27.10.2026): the phone section list on the left as is, the open section
        // on the right over the rest of the width, each pane scrolling on its own.
        // Revised the same day (user, car photo): the phone list ate half the width and left the
        // settings a narrow strip. Now a slim sidebar of the same tiles and names, without hints,
        // and the open section over all the remaining width.
        val activeSection = section ?: SettingsSection.PLAYER
        Row(Modifier.fillMaxSize()) {
            SettingsSidebar(
                selected = activeSection,
                touchTarget = touchTarget,
                onBack = onClose,
                onSectionSelected = { open(it.name) },
                modifier = Modifier
                    .width(if (largeControls) 300.dp else 236.dp)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState(), flingBehavior = deviceFling())
                    .padding(top = LocalTopInset.current)
                    .padding(horizontal = 12.dp),
            )
            Box(
                Modifier
                    .width(1.dp)
                    .fillMaxHeight()
                    .padding(vertical = 12.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
            )
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .verticalScroll(scrolls.getOrPut(place.orEmpty()) { ScrollState(0) }, flingBehavior = deviceFling())
                    .wrapContentWidth(Alignment.CenterHorizontally)
                    .widthIn(max = if (largeControls) 760.dp else 680.dp)
                    .padding(top = LocalTopInset.current)
                    .padding(horizontal = 24.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    // A page inside the section: back stands before its name, the section stays chosen on the left.
                    if (page != null) SettingsRoundBack(onBack = back, touchTarget = touchTarget)
                    Text(
                        text = stringResource(page?.titleResource ?: activeSection.titleResource),
                        // In line with the labels of the groups below.
                        modifier = Modifier.padding(start = if (page == null) 12.dp else 0.dp),
                        style = ru.e1173.nookast.designsystem.NookType.sectionTitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(8.dp))
                content(activeSection)
                Spacer(Modifier.height(24.dp + LocalBottomInset.current))
            }
        }
        return
    }
    // Phone: the back button and the section name stay on top as glass over the scrolled settings
    // and the status bar (user, 29.10.2026).
    val scroll = scrolls.getOrPut(place.orEmpty()) { ScrollState(0) }
    val sidePadding = if (largeControls) 18.dp else 12.dp
    GlassHeaderScreen(
        headerHeight = 52.dp,
        scrolled = scroll.value > 0,
        modifier = Modifier.fillMaxSize(),
        header = {
            Box(Modifier.fillMaxSize().padding(horizontal = sidePadding)) {
                if (section == null) {
                    // The back arrow and the title on one line, as in every section (user, 2.11.2026: the
                    // large title under the arrow looked like two separate rows).
                    SettingsHeader(
                        title = stringResource(R.string.settings_title),
                        onBack = onClose,
                        touchTarget = touchTarget,
                    )
                } else {
                    SettingsHeader(
                        title = stringResource(page?.titleResource ?: section.titleResource),
                        onBack = back,
                        touchTarget = touchTarget,
                    )
                }
            }
        },
    ) { topPadding ->
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scroll, flingBehavior = deviceFling())
                .padding(top = topPadding, bottom = 24.dp)
                .padding(horizontal = sidePadding),
        ) {
            if (section == null) {
                Spacer(Modifier.height(8.dp))
                PhoneSettingsSectionList(
                    touchTarget = touchTarget,
                    onBack = onClose,
                    onSectionSelected = { open(it.name) },
                    showBack = false,
                    showTitle = false,
                )
            } else {
                Spacer(Modifier.height(8.dp))
                content(section)
            }
        }
    }
}

/**
 * Settings root in the iOS manner (APK-3.5 review: the screen looked unfinished and one card was
 * darkened): a round back button, a large title and one grouped card of section rows — solid
 * coloured icon tile, title, a hint of up to two lines and a chevron, hairlines inset past the icon.
 */
@Composable
internal fun PhoneSettingsSectionList(
    touchTarget: Dp,
    onBack: () -> Unit,
    onSectionSelected: (SettingsSection) -> Unit,
    modifier: Modifier = Modifier,
    selected: SettingsSection? = null,
    showBack: Boolean = true,
    showTitle: Boolean = true,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        if (showBack) {
            Box(Modifier.fillMaxWidth().heightIn(min = 52.dp), contentAlignment = Alignment.CenterStart) {
                SettingsRoundBack(onBack = onBack, touchTarget = touchTarget)
            }
        }
        if (showTitle) ru.e1173.nookast.designsystem.NookScreenTitle(
            stringResource(R.string.settings_title),
            modifier = Modifier.padding(start = 4.dp, top = 2.dp, bottom = 18.dp),
        )
        NookSettingsGroup(dividerInset = 58.dp) {
            SettingsSection.entries.forEach { section ->
                SettingsSectionRow(section = section, selected = section == selected, touchTarget = touchTarget, onClick = { onSectionSelected(section) })
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** The wide-screen section list: the same coloured tiles and names as the phone list, no hints. */
@Composable
internal fun SettingsSidebar(
    selected: SettingsSection,
    touchTarget: Dp,
    onBack: () -> Unit,
    onSectionSelected: (SettingsSection) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        // Back and the title on one line, as on the phone (user, 3.11.2026: on wide screens the
        // title went under the button).
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SettingsRoundBack(onBack = onBack, touchTarget = touchTarget)
            Text(
                text = stringResource(R.string.settings_title),
                style = ru.e1173.nookast.designsystem.NookType.sectionTitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        SettingsSection.entries.forEach { section ->
            val active = section == selected
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = touchTarget.coerceAtLeast(52.dp))
                    .clip(ru.e1173.nookast.designsystem.NookShapes.m)
                    .background(if (active) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f) else Color.Transparent)
                    .clickable { onSectionSelected(section) }
                    .semantics { semanticsSelected = active }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SettingsSectionGlyph(section, glyphSize = 30.dp)
                Text(
                    text = stringResource(section.titleResource),
                    style = ru.e1173.nookast.designsystem.NookType.barTitle,
                    fontWeight = ru.e1173.nookast.designsystem.NookType.selectedWeight(active),
                    color = if (active) ru.e1173.nookast.designsystem.LocalNookastColors.current.accentText else MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun SettingsSectionRow(
    section: SettingsSection,
    selected: Boolean,
    touchTarget: Dp,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = touchTarget.coerceAtLeast(56.dp))
            .clip(ru.e1173.nookast.designsystem.NookShapes.m)
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f) else Color.Transparent)
            .focusRing(ru.e1173.nookast.designsystem.NookShapes.m)
            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SettingsSectionGlyph(section, glyphSize = 30.dp)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(section.titleResource),
                style = ru.e1173.nookast.designsystem.NookType.barTitle,
                color = if (selected) ru.e1173.nookast.designsystem.LocalNookastColors.current.accentText else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(section.descriptionResource),
                style = ru.e1173.nookast.designsystem.NookType.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                // As many lines as it takes: a limit cut the summaries short on a phone (BL-024).
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Icon(
            NookIcons.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun SettingsRoundBack(onBack: () -> Unit, touchTarget: Dp) {
    ru.e1173.nookast.designsystem.NookHeaderDisc(ru.e1173.nookast.designsystem.NookIcons.ChevronLeft, stringResource(R.string.back), onBack)
}

/** A section screen's bar: round back button and the section name centred, 17/600 like iOS. */
@Composable
private fun SettingsHeader(
    title: String,
    onBack: () -> Unit,
    touchTarget: Dp,
) {
    Box(
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.align(Alignment.CenterStart)) {
            SettingsRoundBack(onBack = onBack, touchTarget = touchTarget)
        }
        Text(
            text = title,
            style = ru.e1173.nookast.designsystem.NookType.barTitle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 64.dp),
        )
    }
}

/** A settings section's tile: its glyph on the theme's muted tone, the same for every section. */
@Composable
private fun SettingsSectionGlyph(
    section: SettingsSection,
    glyphSize: Dp,
) {
    Box(
        modifier = Modifier
            .size(glyphSize)
            .background(
                ru.e1173.nookast.designsystem.LocalNookastColors.current.settingsTile,
                RoundedCornerShape(glyphSize * 0.27f),
            ),
        contentAlignment = Alignment.Center,
    ) {
        // Section icons from NookIcons (design audit 3.7).
        val icon = when (section) {
            SettingsSection.PLAYER -> ru.e1173.nookast.designsystem.NookIcons.CirclePause
            SettingsSection.DOWNLOADS -> ru.e1173.nookast.designsystem.NookIcons.DownloadLine
            SettingsSection.APPEARANCE -> ru.e1173.nookast.designsystem.NookIcons.Sun
            SettingsSection.LISTS -> ru.e1173.nookast.designsystem.NookIcons.ListView
            SettingsSection.SERVER -> ru.e1173.nookast.designsystem.NookIcons.Wifi
            SettingsSection.ABOUT -> ru.e1173.nookast.designsystem.NookIcons.Info
        }
        androidx.compose.material3.Icon(icon, null, tint = Color.White, modifier = Modifier.size(glyphSize * 0.6f))
    }
}
