package com.comfort.app.ui.main

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import com.comfort.app.ui.icons.outlined.Public
import com.comfort.app.ui.icons.outlined.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.comfort.app.R
import com.comfort.app.data.AudioFormat
import com.comfort.app.data.GalleryDlPreferences
import com.comfort.app.data.ImageSaveFormat
import com.comfort.app.data.OutputFormat
import com.comfort.app.data.SiteProfile
import com.comfort.app.data.SiteProfiles
import com.comfort.app.data.VideoQuality
import com.comfort.app.theme.AppBottomSheet
import com.comfort.app.theme.HeaderFontFamily

private val SUGGESTED_PROFILE_SITES = listOf(
    "youtube.com",
    "music.youtube.com",
    "instagram.com",
    "tiktok.com",
    "x.com",
    "reddit.com",
    "soundcloud.com",
    "pixiv.net",
)

/** Settings › Downloads › Per-site download rules. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SiteProfilesSection() {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    val profiles = remember(revision) { SiteProfiles.all(context) }

    SettingsSection(
        title = stringResource(R.string.site_profiles_title),
        icon = Icons.Outlined.Tune,
        onClick = { open = true },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Outlined.Public,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.site_profiles_title),
                    style = MaterialTheme.typography.bodyLarge.copy(fontFamily = HeaderFontFamily),
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    if (profiles.isEmpty()) {
                        stringResource(R.string.site_profiles_subtitle)
                    } else {
                        pluralStringResource(R.plurals.site_profiles_count, profiles.size, profiles.size)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (!open) return

    var editing by remember { mutableStateOf<SiteProfile?>(null) }

    AppBottomSheet(
        onDismissRequest = { open = false },
        sheetState = rememberSturdySheetState(),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        var input by remember { mutableStateOf("") }
        val normalized = SiteProfiles.normalizeHost(input)
        val focusManager = LocalFocusManager.current
        val existingHosts = remember(profiles) { profiles.mapTo(HashSet()) { it.host } }

        fun openEditorFor(host: String) {
            editing = profiles.firstOrNull { it.host == host } ?: SiteProfile(host = host)
        }

        Column(
            modifier = Modifier
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp)
                .imePadding()
                .verticalScroll(rememberScrollState()),
        ) {
            SheetHeader(
                icon = Icons.Outlined.Tune,
                title = stringResource(R.string.site_profiles_title),
                subtitle = stringResource(R.string.site_profiles_subtitle),
                modifier = Modifier.padding(top = 8.dp),
            )

            Spacer(Modifier.height(18.dp))
            Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
                    Text(
                        stringResource(R.string.site_profiles_add_site),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = input,
                            onValueChange = { input = it },
                            placeholder = { Text("youtube.com, instagram.com…") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = {
                                normalized?.let {
                                    focusManager.clearFocus()
                                    input = ""
                                    openEditorFor(it)
                                }
                            }),
                            shape = RoundedCornerShape(18.dp),
                            modifier = Modifier.weight(1f),
                        )
                        FilledTonalIconButton(
                            onClick = {
                                normalized?.let {
                                    focusManager.clearFocus()
                                    input = ""
                                    openEditorFor(it)
                                }
                            },
                            enabled = normalized != null,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(Icons.Outlined.Add, contentDescription = stringResource(R.string.site_profiles_add_site))
                        }
                    }

                    val suggestions = remember(existingHosts) { SUGGESTED_PROFILE_SITES.filterNot { it in existingHosts } }
                    if (suggestions.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            suggestions.forEach { host ->
                                AssistChip(
                                    onClick = { openEditorFor(host) },
                                    label = { Text(host) },
                                )
                            }
                        }
                    }
                }
            }

            if (profiles.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        profiles.forEachIndexed { idx, profile ->
                            if (idx > 0) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                )
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { openEditorFor(profile.host) }
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        profile.host,
                                        style = MaterialTheme.typography.bodyLarge.copy(fontFamily = HeaderFontFamily),
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        summarizeProfile(profile),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(onClick = {
                                    SiteProfiles.delete(context, profile.host)
                                    revision++
                                }) {
                                    Icon(
                                        Icons.Outlined.Delete,
                                        contentDescription = stringResource(R.string.delete),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
        }
    }

    editing?.let { target ->
        SiteProfileEditorSheet(
            initial = target,
            isExisting = profiles.any { it.host == target.host },
            onSave = { updated ->
                SiteProfiles.save(context, updated)
                revision++
                editing = null
            },
            onDelete = {
                SiteProfiles.delete(context, target.host)
                revision++
                editing = null
            },
            onDismiss = { editing = null },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SiteProfileEditorSheet(
    initial: SiteProfile,
    isExisting: Boolean,
    onSave: (SiteProfile) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    var videoQuality by remember(initial) { mutableStateOf(initial.videoQuality) }
    var outputFormat by remember(initial) { mutableStateOf(initial.outputFormat) }
    var audioFormat by remember(initial) { mutableStateOf(initial.audioFormat) }
    var imageSaveFormat by remember(initial) { mutableStateOf(initial.imageSaveFormat) }
    var isPrivate by remember(initial) { mutableStateOf(initial.isPrivate) }
    var sponsorBlockMode by remember(initial) { mutableStateOf(initial.sponsorBlockMode) }
    var filenameTemplate by remember(initial) { mutableStateOf(initial.filenameTemplate.orEmpty()) }

    val defaultLabel = stringResource(R.string.site_profiles_default)

    AppBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberSturdySheetState(),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding(),
        ) {
            // Scrollable body — chip rows bleed edge-to-edge (padding inside horizontalScroll)
            // so chips are never clipped by left/right margins.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 12.dp),
            ) {
                SheetHeader(
                    icon = Icons.Outlined.Public,
                    title = initial.host,
                    subtitle = stringResource(R.string.site_profiles_editor_hint),
                    modifier = Modifier.padding(horizontal = 20.dp).padding(top = 8.dp),
                )

                Spacer(Modifier.height(16.dp))

                ProfileChipGroup(
                    label = stringResource(R.string.video_quality),
                    options = listOf(null to defaultLabel) + VideoQuality.entries.map { it.name to it.label },
                    selected = videoQuality,
                    onSelect = { videoQuality = it },
                )

                ProfileChipGroup(
                    label = stringResource(R.string.site_profiles_video_format),
                    options = listOf(null to defaultLabel) + OutputFormat.entries.map { it.name to it.label },
                    selected = outputFormat,
                    onSelect = { outputFormat = it },
                )

                ProfileChipGroup(
                    label = stringResource(R.string.audio_format),
                    options = listOf(null to defaultLabel) + AudioFormat.entries.map { it.name to it.label },
                    selected = audioFormat,
                    onSelect = { audioFormat = it },
                )

                ProfileChipGroup(
                    label = stringResource(R.string.site_profiles_image_format),
                    options = listOf(null to defaultLabel) + ImageSaveFormat.entries
                        .filter { it != ImageSaveFormat.ORIGINAL }
                        .map { it.storedValue to it.label },
                    selected = imageSaveFormat,
                    onSelect = { imageSaveFormat = it },
                )

                ProfileChipGroup(
                    label = stringResource(R.string.site_profiles_private),
                    options = listOf(
                        null to defaultLabel,
                        true to stringResource(R.string.site_profiles_always_private),
                        false to stringResource(R.string.site_profiles_never_private),
                    ),
                    selected = isPrivate,
                    onSelect = { isPrivate = it },
                )

                ProfileChipGroup(
                    label = stringResource(R.string.sponsorblock_section),
                    options = listOf(
                        null to defaultLabel,
                        GalleryDlPreferences.SPONSORBLOCK_OFF to stringResource(R.string.sponsorblock_off),
                        GalleryDlPreferences.SPONSORBLOCK_MARK to stringResource(R.string.sponsorblock_mark),
                        GalleryDlPreferences.SPONSORBLOCK_REMOVE to stringResource(R.string.sponsorblock_remove),
                    ),
                    selected = sponsorBlockMode,
                    onSelect = { sponsorBlockMode = it },
                )

                Spacer(Modifier.height(12.dp))
                Text(
                    stringResource(R.string.filename_format),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = filenameTemplate,
                    onValueChange = { filenameTemplate = it },
                    placeholder = { Text(stringResource(R.string.site_profiles_filename_placeholder)) },
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                )
            }

            // Pinned action bar stays right above the keyboard when editing Filename format.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .navigationBarsPadding(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (isExisting) {
                    OutlinedButton(
                        onClick = onDelete,
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = com.comfort.app.theme.ContinuousCapsuleShape,
                    ) {
                        Text(stringResource(R.string.delete), fontFamily = HeaderFontFamily)
                    }
                }
                Button(
                    onClick = {
                        onSave(
                            SiteProfile(
                                host = initial.host,
                                videoQuality = videoQuality,
                                outputFormat = outputFormat,
                                audioFormat = audioFormat,
                                imageSaveFormat = imageSaveFormat,
                                isPrivate = isPrivate,
                                filenameTemplate = filenameTemplate.trim().ifBlank { null },
                                sponsorBlockMode = sponsorBlockMode,
                            ),
                        )
                    },
                    modifier = Modifier.weight(1f).height(48.dp),
                    shape = com.comfort.app.theme.ContinuousCapsuleShape,
                ) {
                    Text(stringResource(R.string.action_save), fontFamily = HeaderFontFamily)
                }
            }
        }
    }
}

@Composable
private fun <T> ProfileChipGroup(
    label: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    Spacer(Modifier.height(10.dp))
    Text(
        label,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 20.dp),
    )
    Spacer(Modifier.height(6.dp))
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { (value, title) ->
            FilterChip(
                selected = selected == value,
                onClick = { onSelect(value) },
                label = { Text(title) },
            )
        }
    }
}

@Composable
private fun summarizeProfile(profile: SiteProfile): String {
    val parts = buildList {
        profile.resolvedVideoQuality()?.let { add(it.label) }
        profile.resolvedOutputFormat()?.let { add(it.label) }
        profile.resolvedAudioFormat()?.let { add(it.label) }
        profile.resolvedImageSaveFormat()?.let { add(it.label) }
        when (profile.isPrivate) {
            true -> add(stringResource(R.string.site_profiles_always_private))
            false -> add(stringResource(R.string.site_profiles_never_private))
            null -> Unit
        }
        when (profile.sponsorBlockMode) {
            GalleryDlPreferences.SPONSORBLOCK_OFF -> add("${stringResource(R.string.sponsorblock_section)}: ${stringResource(R.string.sponsorblock_off)}")
            GalleryDlPreferences.SPONSORBLOCK_MARK -> add("${stringResource(R.string.sponsorblock_section)}: ${stringResource(R.string.sponsorblock_mark)}")
            GalleryDlPreferences.SPONSORBLOCK_REMOVE -> add("${stringResource(R.string.sponsorblock_section)}: ${stringResource(R.string.sponsorblock_remove)}")
        }
        if (!profile.filenameTemplate.isNullOrBlank()) {
            add(stringResource(R.string.filename_format))
        }
    }
    return parts.joinToString(" · ")
}
