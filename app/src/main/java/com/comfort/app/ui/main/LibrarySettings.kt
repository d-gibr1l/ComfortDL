package com.comfort.app.ui.main

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.automirrored.outlined.*
import com.comfort.app.ui.icons.automirrored.outlined.*
import com.comfort.app.ui.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.comfort.app.R
import com.comfort.app.data.GestureSettings
import com.comfort.app.data.LibrarySettings
import com.comfort.app.data.PlayerChoice

// Settings › Library: how the Library looks and sorts, what Delete does, the Deleted and Duplicates
// sections, the Library's swipe, the players it opens things in, and Private downloads (a page of
// its own, over this one). The folders downloads are saved to are Settings › Files & folders.
@Composable
internal fun LibrarySettingsScreen(onBack: () -> Unit, highlightKey: String? = null) {
    // Settings › Library › Private, over this page: back the same way as a Settings page.
    var privateOpen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val privateBack = rememberBackRevealState(enabled = privateOpen) { privateOpen = false }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().predictiveBackBehind(privateBack, active = privateOpen)) {
            LibraryPage(onBack = onBack, highlightKey = highlightKey, onOpenPrivate = { privateBack.animateEnter { privateOpen = true } })
        }
        if (privateOpen) {
            Box(Modifier.fillMaxSize().predictiveBackReveal(privateBack)) {
                PrivateSettingsScreen(onBack = { privateBack.animateBack() })
            }
        }
    }
}

@Composable
private fun LibraryPage(onBack: () -> Unit, highlightKey: String?, onOpenPrivate: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val deleteFromPhone by LibrarySettings.deleteFromPhone.collectAsState()
    val askBeforePhoneDelete by LibrarySettings.askBeforeDeletingFromPhone.collectAsState()
    val showDeleted by LibrarySettings.showDeleted.collectAsState()
    val showDuplicates by LibrarySettings.showDuplicates.collectAsState()
    val clearAfter by LibrarySettings.clearDeletedAfterDays.collectAsState()
    val swipeRemove by GestureSettings.swipeToRemove.collectAsState()
    val externalVideo by PlayerChoice.externalVideo.collectAsState()
    val externalMusic by PlayerChoice.externalMusic.collectAsState()
    // Also changed in the Library itself (its grid button, a pinch): read here when the page opens.
    var gridView by remember { mutableStateOf(com.comfort.app.data.GalleryDlPreferences.isLibraryGridView(context)) }
    var gridSize by remember { mutableStateOf(com.comfort.app.data.GalleryDlPreferences.getLibraryGridSize(context)) }
    var viewerSound by remember { mutableStateOf(com.comfort.app.data.GalleryDlPreferences.isViewerSound(context)) }
    val defaultSort = LibrarySort.rememberDefault()

    SettingsSubScaffold(title = stringResource(R.string.library_settings), topicIcon = Icons.Outlined.VideoLibrary, onBack = onBack, highlightKey = highlightKey) {
        item {
            SettingsSection(title = stringResource(R.string.library_view), icon = Icons.Outlined.GridView) {
                ChoiceRow(
                    title = stringResource(R.string.library_layout),
                    subtitle = stringResource(R.string.library_layout_subtitle),
                    options = listOf(false to stringResource(R.string.layout_list), true to stringResource(R.string.layout_grid)),
                    selected = gridView,
                    onSelect = { gridView = it; com.comfort.app.data.GalleryDlPreferences.setLibraryGridView(context, it) },
                )
                if (gridView) {
                    Spacer(Modifier.height(12.dp))
                    ChoiceRow(
                        title = stringResource(R.string.grid_size),
                        subtitle = stringResource(R.string.grid_size_subtitle),
                        options = listOf(0 to stringResource(R.string.size_small), 1 to stringResource(R.string.size_medium), 2 to stringResource(R.string.size_large)),
                        selected = gridSize.coerceIn(0, LIBRARY_GRID_SIZES.lastIndex),
                        onSelect = { gridSize = it; com.comfort.app.data.GalleryDlPreferences.setLibraryGridSize(context, it) },
                    )
                }
                Spacer(Modifier.height(12.dp))
                ChoiceRow(
                    title = stringResource(R.string.default_sort),
                    subtitle = stringResource(R.string.default_sort_subtitle),
                    options = LibrarySortKey.entries.map { it to stringResource(it.label) },
                    selected = defaultSort.key,
                    onSelect = { key -> LibrarySettings.setDefaultSort(context, LibrarySort.of(key, defaultSort.reversed).name) },
                )
                Spacer(Modifier.height(12.dp))
                IconToggleRow(
                    icon = Icons.Outlined.SwapVert,
                    title = stringResource(R.string.sort_reverse),
                    subtitle = stringResource(if (defaultSort.reversed) defaultSort.key.reverseOrder else defaultSort.key.usualOrder),
                    checked = defaultSort.reversed,
                    onCheckedChange = { LibrarySettings.setDefaultSort(context, LibrarySort.of(defaultSort.key, it).name) },
                )
            }
        }
        item {
            SettingsSection(title = stringResource(R.string.private_settings), icon = Icons.Outlined.Lock, onClick = onOpenPrivate) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(28.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.private_settings), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(stringResource(R.string.private_settings_subtitle), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        item {
            SettingsSection(title = stringResource(R.string.deleting), icon = Icons.Outlined.Delete) {
                ChoiceRow(
                    title = stringResource(R.string.when_you_delete),
                    subtitle = stringResource(R.string.when_you_delete_subtitle),
                    options = listOf(true to stringResource(R.string.delete_option_phone), false to stringResource(R.string.delete_option_library)),
                    selected = deleteFromPhone,
                    onSelect = { LibrarySettings.setDeleteFromPhone(context, it) },
                )
                // The question before a delete from the phone (rememberDeleteFromPhone): back on
                // here after its "Don't ask again".
                if (deleteFromPhone) {
                    Spacer(Modifier.height(12.dp))
                    IconToggleRow(
                        icon = Icons.Outlined.HelpOutline,
                        title = stringResource(R.string.ask_before_deleting_from_phone),
                        subtitle = stringResource(R.string.ask_before_deleting_from_phone_subtitle),
                        checked = askBeforePhoneDelete,
                        onCheckedChange = { LibrarySettings.setAskBeforeDeletingFromPhone(context, it) },
                    )
                }
                Spacer(Modifier.height(12.dp))
                IconToggleRow(
                    icon = Icons.Outlined.SwipeLeft,
                    title = stringResource(R.string.swipe_to_remove),
                    subtitle = stringResource(R.string.swipe_to_remove_subtitle),
                    checked = swipeRemove,
                    onCheckedChange = { GestureSettings.setSwipeToRemove(context, it) },
                )
            }
        }
        item {
            SettingsSection(title = stringResource(R.string.deleted_and_duplicates), icon = Icons.Outlined.ContentCopy) {
                IconToggleRow(
                    icon = Icons.Outlined.DeleteSweep,
                    title = stringResource(R.string.show_deleted_section),
                    subtitle = stringResource(R.string.show_deleted_section_subtitle),
                    checked = showDeleted,
                    onCheckedChange = { LibrarySettings.setShowDeleted(context, it) },
                )
                Spacer(Modifier.height(12.dp))
                ChoiceRow(
                    title = stringResource(R.string.clear_deleted_after),
                    subtitle = stringResource(R.string.clear_deleted_after_subtitle),
                    options = LibrarySettings.CLEAR_DELETED_CHOICES.map { days ->
                        days to if (days == 0) stringResource(R.string.never) else pluralStringResource(R.plurals.days_count, days, days)
                    },
                    selected = clearAfter,
                    onSelect = { LibrarySettings.setClearDeletedAfterDays(context, it) },
                )
                Spacer(Modifier.height(12.dp))
                IconToggleRow(
                    icon = Icons.Outlined.ContentCopy,
                    title = stringResource(R.string.show_duplicates_section),
                    subtitle = stringResource(R.string.show_duplicates_section_subtitle),
                    checked = showDuplicates,
                    onCheckedChange = { LibrarySettings.setShowDuplicates(context, it) },
                )
            }
        }
        item {
            SettingsSection(title = stringResource(R.string.players), icon = Icons.Outlined.PlayCircle) {
                IconToggleRow(
                    icon = Icons.Outlined.OndemandVideo,
                    title = stringResource(R.string.videos_in_phone_player),
                    subtitle = stringResource(R.string.videos_in_phone_player_subtitle),
                    checked = externalVideo,
                    onCheckedChange = { PlayerChoice.setExternalVideo(context, it) },
                )
                Spacer(Modifier.height(12.dp))
                IconToggleRow(
                    icon = Icons.Outlined.LibraryMusic,
                    title = stringResource(R.string.music_in_phone_player),
                    subtitle = stringResource(R.string.music_in_phone_player_subtitle),
                    checked = externalMusic,
                    onCheckedChange = { PlayerChoice.setExternalMusic(context, it) },
                )
                Spacer(Modifier.height(12.dp))
                IconToggleRow(
                    icon = if (viewerSound) Icons.AutoMirrored.Outlined.VolumeUp else Icons.AutoMirrored.Outlined.VolumeOff,
                    title = stringResource(R.string.viewer_sound_title),
                    subtitle = stringResource(R.string.viewer_sound_subtitle),
                    checked = viewerSound,
                    onCheckedChange = { viewerSound = it; com.comfort.app.data.GalleryDlPreferences.setViewerSound(context, it) },
                )
            }
        }
    }
}

/** A setting picked from a few connected chips, as Sharing mode's (Settings › Downloads). */
@Composable
internal fun <T> ChoiceRow(title: String, subtitle: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().then(highlightRowModifier(title)).padding(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(2.dp))
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        Row(modifier = Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            options.forEachIndexed { index, (value, label) ->
                val interactionSource = remember { MutableInteractionSource() }
                FilterChip(
                    selected = value == selected,
                    onClick = { onSelect(value) },
                    modifier = Modifier.weight(1f).height(40.dp).semantics { role = Role.RadioButton },
                    interactionSource = interactionSource,
                    shape = rememberMorphingChipShape(index, options.size, selected = value == selected, interactionSource = interactionSource, height = 40.dp),
                    label = {
                        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                        }
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
                    border = null,
                )
            }
        }
    }
}
