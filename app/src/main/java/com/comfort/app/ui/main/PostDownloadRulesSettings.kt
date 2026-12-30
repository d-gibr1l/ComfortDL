package com.comfort.app.ui.main

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.comfort.app.R
import com.comfort.app.data.ImageSaveFormat
import com.comfort.app.data.PostDownloadConfig
import com.comfort.app.data.PostDownloadRules
import com.comfort.app.data.PostDownloadSiteRule
import com.comfort.app.data.SiteProfiles
import com.comfort.app.theme.AppBottomSheet
import com.comfort.app.theme.HeaderFontFamily
import com.comfort.app.ui.icons.outlined.Compress
import com.comfort.app.ui.icons.outlined.Public
import com.comfort.app.ui.icons.outlined.Tune

private val SUGGESTED_POST_RULE_SITES = listOf(
    "instagram.com",
    "pixiv.net",
    "x.com",
    "reddit.com",
    "tiktok.com",
    "youtube.com",
)

/** Settings › Processing › Post-download automation rules (#52). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PostDownloadRulesSection() {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var config by remember { mutableStateOf(PostDownloadRules.load(context)) }
    val activeCount = config.activeRuleCount()

    SettingsSection(
        title = stringResource(R.string.post_rules_title),
        icon = Icons.Outlined.Compress,
        onClick = {
            config = PostDownloadRules.load(context)
            open = true
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Outlined.Compress,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.post_rules_title),
                    style = MaterialTheme.typography.bodyLarge.copy(fontFamily = HeaderFontFamily),
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    if (activeCount == 0) {
                        stringResource(R.string.post_rules_subtitle)
                    } else {
                        pluralStringResource(R.plurals.post_rules_active_count, activeCount, activeCount)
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

    var editingSite by remember { mutableStateOf<PostDownloadSiteRule?>(null) }
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.86f).dp

    fun updateConfig(next: PostDownloadConfig) {
        PostDownloadRules.save(context, next)
        config = PostDownloadRules.load(context)
    }

    AppBottomSheet(
        onDismissRequest = { open = false },
        sheetState = rememberSturdySheetState(),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        var siteInput by remember { mutableStateOf("") }
        val normalizedInput = SiteProfiles.normalizeHost(siteInput)
        val focusManager = LocalFocusManager.current
        val existingHosts = remember(config.siteRules) { config.siteRules.mapTo(HashSet()) { it.host } }

        fun openSiteEditor(host: String) {
            editingSite = config.siteRules.firstOrNull { it.host == host } ?: PostDownloadSiteRule(host = host)
        }

        Column(
            modifier = Modifier
                .heightIn(max = maxHeight)
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp)
                .imePadding()
                .verticalScroll(rememberScrollState()),
        ) {
            SheetHeader(
                icon = Icons.Outlined.Compress,
                title = stringResource(R.string.post_rules_title),
                subtitle = stringResource(R.string.post_rules_subtitle),
                modifier = Modifier.padding(top = 8.dp),
            )

            Spacer(Modifier.height(16.dp))
            Surface(shape = RoundedCornerShape(26.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                    SheetToggleRow(
                        icon = Icons.Outlined.Compress,
                        title = stringResource(R.string.post_rules_compress_title),
                        subtitle = stringResource(R.string.post_rules_compress_subtitle),
                        checked = config.autoCompressEnabled,
                        onCheckedChange = { on -> updateConfig(config.copy(autoCompressEnabled = on)) },
                    )
                    ToggleReveal(config.autoCompressEnabled) {
                        Spacer(Modifier.height(14.dp))
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Spacer(Modifier.height(14.dp))

                        Text(
                            stringResource(R.string.post_rules_compress_threshold),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PostDownloadRules.SIZE_THRESHOLD_MB_CHOICES.forEach { mb ->
                                FilterChip(
                                    selected = config.autoCompressMinMb == mb,
                                    onClick = { updateConfig(config.copy(autoCompressMinMb = mb)) },
                                    label = { Text(stringResource(R.string.post_rules_mb_value, mb)) },
                                )
                            }
                        }

                        Spacer(Modifier.height(12.dp))
                        Text(
                            stringResource(R.string.post_rules_compress_resolution),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PostDownloadRules.TARGET_HEIGHT_CHOICES.forEach { h ->
                                FilterChip(
                                    selected = config.autoCompressTargetHeight == h,
                                    onClick = { updateConfig(config.copy(autoCompressTargetHeight = h)) },
                                    label = { Text("${h}p") },
                                )
                            }
                        }

                        Spacer(Modifier.height(12.dp))
                        SheetToggleRow(
                            icon = Icons.Outlined.Tune,
                            title = stringResource(R.string.post_rules_replace_original),
                            subtitle = stringResource(R.string.post_rules_replace_original_subtitle),
                            checked = config.autoCompressReplaceOriginal,
                            onCheckedChange = { on -> updateConfig(config.copy(autoCompressReplaceOriginal = on)) },
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            Surface(shape = RoundedCornerShape(26.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(
                        stringResource(R.string.post_rules_image_convert_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.post_rules_image_convert_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val currentFmt = ImageSaveFormat.fromStored(config.defaultImageFormat)
                        PostDownloadRules.IMAGE_FORMAT_CHOICES.forEach { fmt ->
                            val label = if (fmt == ImageSaveFormat.ORIGINAL) {
                                stringResource(R.string.subtitles_off_short)
                            } else {
                                fmt.label
                            }
                            FilterChip(
                                selected = currentFmt == fmt,
                                onClick = { updateConfig(config.copy(defaultImageFormat = fmt.storedValue.orEmpty())) },
                                label = { Text(label) },
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            Surface(shape = RoundedCornerShape(26.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Outlined.Public,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(R.string.post_rules_site_overrides),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = siteInput,
                            onValueChange = { siteInput = it },
                            placeholder = { Text("instagram.com, pixiv.net…") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = {
                                normalizedInput?.let {
                                    focusManager.clearFocus()
                                    siteInput = ""
                                    openSiteEditor(it)
                                }
                            }),
                            shape = RoundedCornerShape(18.dp),
                            modifier = Modifier.weight(1f),
                        )
                        FilledTonalIconButton(
                            onClick = {
                                normalizedInput?.let {
                                    focusManager.clearFocus()
                                    siteInput = ""
                                    openSiteEditor(it)
                                }
                            },
                            enabled = normalizedInput != null,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(Icons.Outlined.Add, contentDescription = stringResource(R.string.site_profiles_add_site))
                        }
                    }

                    val suggestions = remember(existingHosts) {
                        SUGGESTED_POST_RULE_SITES.filterNot { it in existingHosts }
                    }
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
                                AssistChip(onClick = { openSiteEditor(host) }, label = { Text(host) })
                            }
                        }
                    }

                    config.siteRules.forEach { rule ->
                        Spacer(Modifier.height(8.dp))
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { openSiteEditor(rule.host) }
                                .padding(start = 16.dp, end = 6.dp, top = 10.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    rule.host,
                                    style = MaterialTheme.typography.bodyLarge.copy(fontFamily = HeaderFontFamily),
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    summarizePostSiteRule(rule),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(onClick = { config = PostDownloadRules.deleteSiteRule(context, rule.host) }) {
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

            Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
        }
    }

    editingSite?.let { target ->
        PostSiteRuleEditorSheet(
            initial = target,
            isExisting = config.siteRules.any { it.host == target.host },
            onSave = { updated ->
                config = PostDownloadRules.saveSiteRule(context, updated)
                editingSite = null
            },
            onDelete = {
                config = PostDownloadRules.deleteSiteRule(context, target.host)
                editingSite = null
            },
            onDismiss = { editingSite = null },
        )
    }
}

@Composable
private fun SheetToggleRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(2.dp))
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun summarizePostSiteRule(rule: PostDownloadSiteRule): String {
    val parts = buildList {
        rule.imageFormat?.let { fmt ->
            add(
                if (fmt.isEmpty()) stringResource(R.string.post_rules_keep_original)
                else stringResource(R.string.post_rules_images_to_x, ImageSaveFormat.fromStored(fmt).label),
            )
        }
        when (rule.autoCompressEnabled) {
            true -> {
                val extra = buildList {
                    rule.autoCompressMinMb?.let { add("> ${it} MB") }
                    rule.autoCompressTargetHeight?.let { add("${it}p") }
                }.joinToString(" · ")
                add(
                    if (extra.isEmpty()) stringResource(R.string.post_rules_compress_on)
                    else "${stringResource(R.string.post_rules_compress_on)} ($extra)",
                )
            }
            false -> add(stringResource(R.string.post_rules_compress_off))
            null -> {
                val extra = buildList {
                    rule.autoCompressMinMb?.let { add("> ${it} MB") }
                    rule.autoCompressTargetHeight?.let { add("${it}p") }
                }.joinToString(" · ")
                if (extra.isNotEmpty()) add(extra)
            }
        }
    }
    return parts.joinToString(" · ")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PostSiteRuleEditorSheet(
    initial: PostDownloadSiteRule,
    isExisting: Boolean,
    onSave: (PostDownloadSiteRule) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    var imageFormat by remember(initial) { mutableStateOf(initial.imageFormat) }
    var compressEnabled by remember(initial) { mutableStateOf(initial.autoCompressEnabled) }
    var minMb by remember(initial) { mutableStateOf(initial.autoCompressMinMb) }
    var targetHeight by remember(initial) { mutableStateOf(initial.autoCompressTargetHeight) }
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.85f).dp

    AppBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberSturdySheetState(),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        Column(
            modifier = Modifier
                .heightIn(max = maxHeight)
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            SheetHeader(
                icon = Icons.Outlined.Public,
                title = initial.host,
                subtitle = stringResource(R.string.post_rules_site_overrides),
                modifier = Modifier.padding(top = 8.dp),
            )

            Spacer(Modifier.height(16.dp))
            Text(
                stringResource(R.string.post_rules_image_convert_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = imageFormat == null,
                    onClick = { imageFormat = null },
                    label = { Text(stringResource(R.string.post_rules_inherit)) },
                )
                FilterChip(
                    selected = imageFormat == "",
                    onClick = { imageFormat = "" },
                    label = { Text(stringResource(R.string.post_rules_keep_original)) },
                )
                listOf(ImageSaveFormat.JPG, ImageSaveFormat.PNG, ImageSaveFormat.WEBP).forEach { fmt ->
                    FilterChip(
                        selected = imageFormat == fmt.storedValue,
                        onClick = { imageFormat = fmt.storedValue },
                        label = { Text(fmt.label) },
                    )
                }
            }

            Spacer(Modifier.height(16.dp))
            Text(
                stringResource(R.string.post_rules_compress_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = compressEnabled == null,
                    onClick = { compressEnabled = null },
                    label = { Text(stringResource(R.string.post_rules_inherit)) },
                )
                FilterChip(
                    selected = compressEnabled == true,
                    onClick = { compressEnabled = true },
                    label = { Text(stringResource(R.string.post_rules_compress_on)) },
                )
                FilterChip(
                    selected = compressEnabled == false,
                    onClick = { compressEnabled = false },
                    label = { Text(stringResource(R.string.post_rules_compress_off)) },
                )
            }

            if (compressEnabled != false) {
                Spacer(Modifier.height(12.dp))
                Text(
                    stringResource(R.string.post_rules_compress_threshold),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = minMb == null,
                        onClick = { minMb = null },
                        label = { Text(stringResource(R.string.post_rules_inherit)) },
                    )
                    PostDownloadRules.SIZE_THRESHOLD_MB_CHOICES.forEach { mb ->
                        FilterChip(
                            selected = minMb == mb,
                            onClick = { minMb = mb },
                            label = { Text(stringResource(R.string.post_rules_mb_value, mb)) },
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                Text(
                    stringResource(R.string.post_rules_compress_resolution),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = targetHeight == null,
                        onClick = { targetHeight = null },
                        label = { Text(stringResource(R.string.post_rules_inherit)) },
                    )
                    PostDownloadRules.TARGET_HEIGHT_CHOICES.forEach { h ->
                        FilterChip(
                            selected = targetHeight == h,
                            onClick = { targetHeight = h },
                            label = { Text("${h}p") },
                        )
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (isExisting) {
                    OutlinedButton(
                        onClick = onDelete,
                        modifier = Modifier.weight(1f),
                        shape = com.comfort.app.theme.ContinuousCapsuleShape,
                    ) {
                        Text(stringResource(R.string.delete))
                    }
                }
                Button(
                    onClick = {
                        onSave(
                            PostDownloadSiteRule(
                                host = initial.host,
                                imageFormat = imageFormat,
                                autoCompressEnabled = compressEnabled,
                                autoCompressMinMb = if (compressEnabled == false) null else minMb,
                                autoCompressTargetHeight = if (compressEnabled == false) null else targetHeight,
                            ),
                        )
                    },
                    modifier = Modifier.weight(1f),
                    shape = com.comfort.app.theme.ContinuousCapsuleShape,
                ) {
                    Text(stringResource(R.string.action_save))
                }
            }

            Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
        }
    }
}
