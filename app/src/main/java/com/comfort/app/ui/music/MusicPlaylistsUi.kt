package com.comfort.app.ui.music

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.comfort.app.R
import com.comfort.app.data.AppDatabase
import com.comfort.app.data.DownloadEntity
import com.comfort.app.data.MusicPlaylist
import com.comfort.app.data.MusicPlaylists
import com.comfort.app.music.MusicPlayer
import com.comfort.app.theme.AppBottomSheet
import com.comfort.app.theme.ContinuousRoundedRectShape
import com.comfort.app.theme.DialogShape
import com.comfort.app.theme.HeaderFontFamily
import com.comfort.app.theme.SoftPopupDialog
import com.comfort.app.ui.icons.automirrored.rounded.QueueMusic
import com.comfort.app.ui.icons.outlined.ArrowDownward
import com.comfort.app.ui.icons.outlined.ArrowUpward
import com.comfort.app.ui.icons.outlined.MusicNote
import com.comfort.app.ui.icons.rounded.Shuffle
import com.comfort.app.ui.main.CONTENT_MAX_WIDTH
import com.comfort.app.ui.main.SheetHeader
import com.comfort.app.ui.main.rememberSturdySheetState
import com.comfort.app.ui.main.songTitle
import java.io.File

/**
 * Horizontal custom-playlists strip shown in Library's Audio filter right below Play all / Shuffle.
 */
@Composable
internal fun LibraryMusicPlaylistsStrip(
    audioDownloads: List<DownloadEntity>,
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { MusicPlaylists.ensureLoaded(context) }
    val playlists by MusicPlaylists.playlists.collectAsState()
    var openedPlaylistId by remember { mutableStateOf<String?>(null) }
    var creatingNew by remember { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Row(
            modifier = Modifier
                .widthIn(max = CONTENT_MAX_WIDTH)
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AssistChip(
                onClick = { creatingNew = true },
                leadingIcon = { Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp)) },
                label = {
                    Text(
                        stringResource(R.string.playlist_new),
                        fontFamily = HeaderFontFamily,
                    )
                },
            )
            playlists.forEach { playlist ->
                val count = remember(playlist.songIds, audioDownloads) {
                    MusicPlaylists.resolveDownloadEntities(playlist, audioDownloads).size
                }
                AssistChip(
                    onClick = { openedPlaylistId = playlist.id },
                    leadingIcon = {
                        Icon(
                            Icons.AutoMirrored.Rounded.QueueMusic,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    label = {
                        Text(
                            "${playlist.name} ($count)",
                            fontFamily = HeaderFontFamily,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                )
            }
        }
    }

    if (creatingNew) {
        CreatePlaylistDialog(
            onDismiss = { creatingNew = false },
            onCreate = { name ->
                val created = MusicPlaylists.create(context, name)
                creatingNew = false
                if (created != null) openedPlaylistId = created.id
            },
        )
    }

    val opened = playlists.firstOrNull { it.id == openedPlaylistId }
    if (opened != null) {
        val playSongs = LocalPlaySongs.current
        MusicPlaylistDetailAppSheet(
            playlist = opened,
            audioDownloads = audioDownloads,
            onPlay = { list, shuffle ->
                playSongs(list, shuffle)
                openedPlaylistId = null
            },
            onPlayFrom = { list, startId ->
                MusicPlayer.play(context, list, startId = startId, shuffle = false)
                openedPlaylistId = null
            },
            onDismiss = { openedPlaylistId = null },
        )
    }
}

/** App-level bottom sheet to add a Library song (or multiple selected audio downloads) to playlists. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AddToPlaylistAppSheet(
    songIds: Set<String>,
    onDismiss: () -> Unit,
) {
    if (songIds.isEmpty()) return
    AppBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberSturdySheetState(),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        AddToPlaylistContent(
            songIds = songIds,
            onDismiss = onDismiss,
            withNavPadding = true,
        )
    }
}

/** In-window sheet variant used inside NowPlayingScreen (which draws above the main window). */
@Composable
internal fun AddToPlaylistInWindowSheet(
    songIds: Set<String>,
    onDismiss: () -> Unit,
) {
    if (songIds.isEmpty()) return
    InWindowSheet(onDismiss = onDismiss) {
        AddToPlaylistContent(
            songIds = songIds,
            onDismiss = onDismiss,
            withNavPadding = false,
        )
    }
}

@Composable
private fun AddToPlaylistContent(
    songIds: Set<String>,
    onDismiss: () -> Unit,
    withNavPadding: Boolean,
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { MusicPlaylists.ensureLoaded(context) }
    val playlists by MusicPlaylists.playlists.collectAsState()
    val singleId = songIds.singleOrNull()?.substringBefore('#')
    fun computeInitialChecked(list: List<MusicPlaylist>): Set<String> = if (singleId != null) {
        list.filterTo(HashSet()) { p ->
            p.songIds.any { it == singleId || it.substringBefore('#') == singleId }
        }.mapTo(HashSet()) { it.id }
    } else {
        val baseIds = songIds.mapTo(HashSet()) { it.substringBefore('#') }
        list.filterTo(HashSet()) { p ->
            val pBase = p.songIds.mapTo(HashSet()) { it.substringBefore('#') }
            baseIds.all { it in pBase }
        }.mapTo(HashSet()) { it.id }
    }
    var checkedIds by remember(songIds) { mutableStateOf(computeInitialChecked(playlists)) }
    var seededFromLoaded by remember(songIds) { mutableStateOf(playlists.isNotEmpty()) }
    LaunchedEffect(songIds, playlists) {
        if (!seededFromLoaded && playlists.isNotEmpty()) {
            checkedIds = computeInitialChecked(playlists)
            seededFromLoaded = true
        }
    }
    var newName by remember { mutableStateOf("") }
    val focusManager = LocalFocusManager.current
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.8f).dp

    Column(
        modifier = Modifier
            .heightIn(max = maxHeight)
            .padding(horizontal = 20.dp)
            .padding(bottom = 16.dp)
            .imePadding()
            .verticalScroll(rememberScrollState()),
    ) {
        SheetHeader(
            icon = Icons.AutoMirrored.Rounded.QueueMusic,
            title = stringResource(R.string.add_to_playlist),
            subtitle = if (songIds.size > 1) {
                pluralStringResource(R.plurals.playlist_songs_count, songIds.size, songIds.size)
            } else null,
            modifier = Modifier.padding(top = 8.dp),
        )

        Spacer(Modifier.height(14.dp))
        Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    placeholder = { Text(stringResource(R.string.playlist_new_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        val normalizedIds = songIds.map { it.substringBefore('#') }
                        val created = MusicPlaylists.create(context, newName, initialSongIds = normalizedIds)
                        if (created != null) {
                            checkedIds = checkedIds + created.id
                            newName = ""
                            focusManager.clearFocus()
                        }
                    }),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.weight(1f),
                )
                FilledTonalIconButton(
                    onClick = {
                        val normalizedIds = songIds.map { it.substringBefore('#') }
                        val created = MusicPlaylists.create(context, newName, initialSongIds = normalizedIds)
                        if (created != null) {
                            checkedIds = checkedIds + created.id
                            newName = ""
                            focusManager.clearFocus()
                        }
                    },
                    enabled = newName.isNotBlank(),
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = stringResource(R.string.playlist_new))
                }
            }
        }

        if (playlists.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    playlists.forEachIndexed { idx, playlist ->
                        if (idx > 0) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                            )
                        }
                        val checked = playlist.id in checkedIds
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    checkedIds = if (checked) checkedIds - playlist.id else checkedIds + playlist.id
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { on ->
                                    checkedIds = if (on) checkedIds + playlist.id else checkedIds - playlist.id
                                },
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                playlist.name,
                                style = MaterialTheme.typography.bodyLarge.copy(fontFamily = HeaderFontFamily),
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                playlist.songIds.size.toString(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(end = 8.dp),
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Button(
            onClick = {
                val baseIds = songIds.map { it.substringBefore('#') }
                if (singleId != null) {
                    MusicPlaylists.setSongPlaylists(context, singleId, checkedIds)
                } else {
                    playlists.forEach { playlist ->
                        if (playlist.id in checkedIds) {
                            MusicPlaylists.addSongs(context, playlist.id, baseIds)
                        }
                    }
                }
                onDismiss()
            },
            modifier = Modifier.fillMaxWidth(),
            shape = com.comfort.app.theme.ContinuousCapsuleShape,
        ) {
            Text(stringResource(R.string.action_save))
        }

        if (withNavPadding) {
            Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
        }
    }
}

/**
 * In-window playlists browser opened from Now Playing's ⋮ menu: browse, play, shuffle, edit,
 * or save the current queue as a playlist without leaving the Music Player.
 */
@Composable
internal fun PlaylistsBrowserInWindowSheet(
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { MusicPlaylists.ensureLoaded(context) }
    val playlists by MusicPlaylists.playlists.collectAsState()
    val musicState by MusicPlayer.state.collectAsState()
    val allHistory by remember { AppDatabase.getDatabase(context).downloadDao().getHistoryFlow() }
        .collectAsState(initial = emptyList())
    val audioDownloads = remember(allHistory) { allHistory.filter { it.isAudio && !it.isPrivate } }
    var selectedPlaylistId by remember { mutableStateOf<String?>(null) }
    var saveQueueDialog by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    val focusManager = LocalFocusManager.current
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.8f).dp

    InWindowSheet(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .heightIn(max = maxHeight)
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp)
                .imePadding()
                .verticalScroll(rememberScrollState()),
        ) {
            SheetHeader(
                icon = Icons.AutoMirrored.Rounded.QueueMusic,
                title = stringResource(R.string.playlists_title),
                subtitle = stringResource(R.string.playlists_subtitle),
                modifier = Modifier.padding(top = 8.dp),
            )

            if (musicState.queue.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                FilledTonalButton(
                    onClick = { saveQueueDialog = true },
                    modifier = Modifier.fillMaxWidth(),
                    shape = com.comfort.app.theme.ContinuousCapsuleShape,
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.playlist_save_queue), fontFamily = HeaderFontFamily)
                }
            }

            Spacer(Modifier.height(12.dp))
            Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        placeholder = { Text(stringResource(R.string.playlist_new_hint)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = {
                            val created = MusicPlaylists.create(context, newName)
                            if (created != null) {
                                newName = ""
                                focusManager.clearFocus()
                                selectedPlaylistId = created.id
                            }
                        }),
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalIconButton(
                        onClick = {
                            val created = MusicPlaylists.create(context, newName)
                            if (created != null) {
                                newName = ""
                                focusManager.clearFocus()
                                selectedPlaylistId = created.id
                            }
                        },
                        enabled = newName.isNotBlank(),
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = stringResource(R.string.playlist_new))
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            if (playlists.isEmpty()) {
                Text(
                    stringResource(R.string.playlists_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                )
            } else {
                Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        playlists.forEachIndexed { idx, playlist ->
                            if (idx > 0) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                )
                            }
                            val resolved = remember(playlist.songIds, audioDownloads) {
                                MusicPlaylists.resolveDownloadEntities(playlist, audioDownloads)
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { selectedPlaylistId = playlist.id }
                                    .padding(start = 16.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        playlist.name,
                                        style = MaterialTheme.typography.bodyLarge.copy(fontFamily = HeaderFontFamily),
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        pluralStringResource(R.plurals.playlist_songs_count, resolved.size, resolved.size),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(
                                    enabled = resolved.isNotEmpty(),
                                    onClick = {
                                        MusicPlayer.play(context, resolved, shuffle = false)
                                        onDismiss()
                                    },
                                ) {
                                    Icon(Icons.Filled.PlayArrow, contentDescription = stringResource(R.string.play_all))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (saveQueueDialog) {
        CreatePlaylistDialog(
            onDismiss = { saveQueueDialog = false },
            onCreate = { name ->
                val ids = musicState.queue
                    .filterNot { com.comfort.app.data.PrivateVault.isPrivateUri(context, it.second.uri) }
                    .map { it.second.id.substringBefore('#') }
                    .distinct()
                MusicPlaylists.create(context, name, initialSongIds = ids)
                saveQueueDialog = false
            },
        )
    }

    val opened = playlists.firstOrNull { it.id == selectedPlaylistId }
    if (opened != null) {
        InWindowSheet(onDismiss = { selectedPlaylistId = null }) {
            MusicPlaylistDetailContent(
                playlist = opened,
                audioDownloads = audioDownloads,
                onPlay = { list, shuffle ->
                    MusicPlayer.play(context, list, shuffle = shuffle)
                    selectedPlaylistId = null
                    onDismiss()
                },
                onPlayFrom = { list, startId ->
                    MusicPlayer.play(context, list, startId = startId, shuffle = false)
                    selectedPlaylistId = null
                    onDismiss()
                },
                onDeleted = { selectedPlaylistId = null },
                withNavPadding = false,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MusicPlaylistDetailAppSheet(
    playlist: MusicPlaylist,
    audioDownloads: List<DownloadEntity>,
    onPlay: (List<DownloadEntity>, Boolean) -> Unit,
    onPlayFrom: (List<DownloadEntity>, String) -> Unit,
    onDismiss: () -> Unit,
) {
    AppBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberSturdySheetState(),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        MusicPlaylistDetailContent(
            playlist = playlist,
            audioDownloads = audioDownloads,
            onPlay = onPlay,
            onPlayFrom = onPlayFrom,
            onDeleted = onDismiss,
            withNavPadding = true,
        )
    }
}

@Composable
private fun MusicPlaylistDetailContent(
    playlist: MusicPlaylist,
    audioDownloads: List<DownloadEntity>,
    onPlay: (List<DownloadEntity>, Boolean) -> Unit,
    onPlayFrom: (List<DownloadEntity>, String) -> Unit,
    onDeleted: () -> Unit,
    withNavPadding: Boolean,
) {
    val context = LocalContext.current
    val resolved = remember(playlist.songIds, audioDownloads) {
        MusicPlaylists.resolveDownloadEntities(playlist, audioDownloads)
    }
    var renaming by remember { mutableStateOf(false) }
    var pickingSongs by remember { mutableStateOf(false) }
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.84f).dp

    Column(
        modifier = Modifier
            .heightIn(max = maxHeight)
            .padding(horizontal = 20.dp)
            .padding(bottom = 16.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    playlist.name,
                    style = MaterialTheme.typography.titleLarge.copy(fontFamily = HeaderFontFamily),
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    pluralStringResource(R.plurals.playlist_songs_count, resolved.size, resolved.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = { renaming = true }) {
                Icon(Icons.Outlined.Edit, contentDescription = stringResource(R.string.rename))
            }
            IconButton(onClick = {
                MusicPlaylists.delete(context, playlist.id)
                onDeleted()
            }) {
                Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.delete))
            }
        }

        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                enabled = resolved.isNotEmpty(),
                onClick = { onPlay(resolved, false) },
                modifier = Modifier.weight(1f),
                shape = com.comfort.app.theme.ContinuousCapsuleShape,
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.play_all), fontFamily = HeaderFontFamily)
            }
            FilledTonalButton(
                enabled = resolved.isNotEmpty(),
                onClick = { onPlay(resolved, true) },
                modifier = Modifier.weight(1f),
                shape = com.comfort.app.theme.ContinuousCapsuleShape,
            ) {
                Icon(Icons.Rounded.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.shuffle), fontFamily = HeaderFontFamily)
            }
        }

        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            onClick = { pickingSongs = true },
            modifier = Modifier.fillMaxWidth(),
            shape = com.comfort.app.theme.ContinuousCapsuleShape,
        ) {
            Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.playlist_add_songs), fontFamily = HeaderFontFamily)
        }

        Spacer(Modifier.height(14.dp))
        if (resolved.isEmpty()) {
            Text(
                stringResource(R.string.playlist_no_songs),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp),
            )
        } else {
            Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    resolved.forEachIndexed { idx, track ->
                        if (idx > 0) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onPlayFrom(resolved, track.id) }
                                .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    songTitle(track.title, track.artist),
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                track.artist?.takeIf { it.isNotBlank() }?.let { artist ->
                                    Text(
                                        artist,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (idx > 0) {
                                IconButton(
                                    onClick = {
                                        val from = playlist.songIds.indexOfFirst { it == track.id || it.substringBefore('#') == track.id }
                                        val targetId = resolved[idx - 1].id
                                        val to = playlist.songIds.indexOfFirst { it == targetId || it.substringBefore('#') == targetId }
                                        if (from >= 0 && to >= 0) MusicPlaylists.moveSong(context, playlist.id, from, to)
                                    },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(
                                        Icons.Outlined.ArrowUpward,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            if (idx < resolved.lastIndex) {
                                IconButton(
                                    onClick = {
                                        val from = playlist.songIds.indexOfFirst { it == track.id || it.substringBefore('#') == track.id }
                                        val targetId = resolved[idx + 1].id
                                        val to = playlist.songIds.indexOfFirst { it == targetId || it.substringBefore('#') == targetId }
                                        if (from >= 0 && to >= 0) MusicPlaylists.moveSong(context, playlist.id, from, to)
                                    },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(
                                        Icons.Outlined.ArrowDownward,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            IconButton(
                                onClick = { MusicPlaylists.removeSong(context, playlist.id, track.id) },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    Icons.Outlined.Close,
                                    contentDescription = stringResource(R.string.delete),
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (withNavPadding) {
            Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
        }
    }

    if (renaming) {
        CreatePlaylistDialog(
            initialName = playlist.name,
            title = stringResource(R.string.rename),
            confirmLabel = stringResource(R.string.action_save),
            onDismiss = { renaming = false },
            onCreate = { updated ->
                MusicPlaylists.rename(context, playlist.id, updated)
                renaming = false
            },
        )
    }

    if (pickingSongs) {
        val currentIds = remember(playlist.songIds) {
            playlist.songIds.mapTo(HashSet()) { it.substringBefore('#') }
        }
        PickPlaylistSongsDialog(
            playlistName = playlist.name,
            audioDownloads = audioDownloads,
            initialPickedIds = currentIds,
            onDismiss = { pickingSongs = false },
            onSave = { picked ->
                val toAdd = picked - currentIds
                val toRemove = currentIds - picked
                if (toAdd.isNotEmpty()) MusicPlaylists.addSongs(context, playlist.id, toAdd)
                toRemove.forEach { MusicPlaylists.removeSong(context, playlist.id, it) }
                pickingSongs = false
            },
        )
    }
}

@Composable
private fun PickPlaylistSongsDialog(
    playlistName: String,
    audioDownloads: List<DownloadEntity>,
    initialPickedIds: Set<String>,
    onDismiss: () -> Unit,
    onSave: (Set<String>) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    var picked by remember(initialPickedIds) { mutableStateOf(initialPickedIds) }
    var query by remember { mutableStateOf("") }
    val showSearch = audioDownloads.size > 6
    val filteredSongs = remember(audioDownloads, query) {
        val q = query.trim()
        if (q.isEmpty()) audioDownloads
        else audioDownloads.filter { song ->
            songTitle(song.title, song.artist).contains(q, ignoreCase = true) ||
                (song.artist?.contains(q, ignoreCase = true) == true)
        }
    }
    val allFilteredSelected = filteredSongs.isNotEmpty() && filteredSongs.all { it.id in picked }
    val cardShape = remember { ContinuousRoundedRectShape(16.dp) }

    SoftPopupDialog(
        onDismissRequest = onDismiss,
        horizontalPadding = 24.dp,
        maxWidth = 420.dp,
    ) { close ->
            Column(modifier = Modifier.padding(20.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.QueueMusic,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.playlist_add_songs),
                            style = MaterialTheme.typography.titleLarge.copy(fontFamily = HeaderFontFamily),
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "$playlistName · ${pluralStringResource(R.plurals.playlist_songs_count, picked.size, picked.size)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (filteredSongs.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                val ids = filteredSongs.mapTo(HashSet()) { it.id }
                                picked = if (allFilteredSelected) picked - ids else picked + ids
                            },
                            shape = com.comfort.app.theme.ContinuousCapsuleShape,
                        ) {
                            Text(
                                stringResource(if (allFilteredSelected) R.string.deselect_all else R.string.select_all),
                                fontFamily = HeaderFontFamily,
                            )
                        }
                    }
                }

                if (showSearch) {
                    Spacer(Modifier.height(14.dp))
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text(stringResource(R.string.search)) },
                        leadingIcon = {
                            Icon(
                                Icons.Rounded.Search,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                            )
                        },
                        trailingIcon = if (query.isNotEmpty()) {
                            {
                                IconButton(onClick = { query = "" }) {
                                    Icon(
                                        Icons.Outlined.Close,
                                        contentDescription = stringResource(R.string.clear_search),
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        } else null,
                        singleLine = true,
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Spacer(Modifier.height(14.dp))
                if (filteredSongs.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            stringResource(
                                if (audioDownloads.isEmpty()) R.string.playlist_no_songs
                                else R.string.search_no_results_short,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(filteredSongs, key = { it.id }) { song ->
                            val isChecked = song.id in picked
                            val thumbModel = remember(song.thumbnailPath) {
                                song.thumbnailPath?.takeIf { it.isNotBlank() }?.let { p ->
                                    if (p.startsWith("content://") || p.startsWith("file://") || p.startsWith("http")) p else File(p)
                                }
                            }
                            Surface(
                                shape = cardShape,
                                color = if (isChecked) {
                                    MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerLow
                                },
                                border = if (isChecked) {
                                    BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                                } else null,
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    picked = if (isChecked) picked - song.id else picked + song.id
                                },
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(44.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            Icons.Outlined.MusicNote,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(20.dp),
                                        )
                                        if (thumbModel != null) {
                                            AsyncImage(
                                                model = thumbModel,
                                                contentDescription = null,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize(),
                                            )
                                        }
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            songTitle(song.title, song.artist),
                                            style = MaterialTheme.typography.bodyLarge.copy(fontFamily = HeaderFontFamily),
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        song.artist?.takeIf { it.isNotBlank() }?.let { artist ->
                                            Text(
                                                artist,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    Box(
                                        modifier = Modifier
                                            .size(24.dp)
                                            .clip(CircleShape)
                                            .then(
                                                if (isChecked) {
                                                    Modifier.background(MaterialTheme.colorScheme.primary)
                                                } else {
                                                    Modifier.border(
                                                        width = 1.5.dp,
                                                        color = MaterialTheme.colorScheme.outlineVariant,
                                                        shape = CircleShape,
                                                    )
                                                },
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (isChecked) {
                                            Icon(
                                                Icons.Rounded.Check,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onPrimary,
                                                modifier = Modifier.size(15.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = { close(onDismiss) }, shape = com.comfort.app.theme.ContinuousCapsuleShape) {
                        Text(stringResource(R.string.action_cancel), fontFamily = HeaderFontFamily)
                    }
                    Button(
                        onClick = { close { onSave(picked) } },
                        shape = com.comfort.app.theme.ContinuousCapsuleShape,
                    ) {
                        Text(stringResource(R.string.action_save), fontFamily = HeaderFontFamily)
                    }
                }
            }
    }
}

@Composable
private fun CreatePlaylistDialog(
    initialName: String = "",
    title: String = stringResource(R.string.playlist_new),
    confirmLabel: String = stringResource(R.string.playlist_create),
    onDismiss: () -> Unit,
    onCreate: (String) -> Unit,
) {
    var name by remember(initialName) { mutableStateOf(initialName) }
    SoftPopupDialog(
        onDismissRequest = onDismiss,
        horizontalPadding = 48.dp,
        maxWidth = 300.dp,
    ) { close ->
        Column(modifier = Modifier.padding(20.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge.copy(fontFamily = HeaderFontFamily),
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                placeholder = { Text(stringResource(R.string.playlist_new_hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onDone = { if (name.isNotBlank()) close { onCreate(name) } },
                ),
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { close(onDismiss) }, shape = com.comfort.app.theme.ContinuousCapsuleShape) {
                    Text(stringResource(R.string.action_cancel), fontFamily = HeaderFontFamily)
                }
                Button(
                    enabled = name.isNotBlank(),
                    onClick = { close { onCreate(name) } },
                    shape = com.comfort.app.theme.ContinuousCapsuleShape,
                ) {
                    Text(confirmLabel, fontFamily = HeaderFontFamily)
                }
            }
        }
    }
}
