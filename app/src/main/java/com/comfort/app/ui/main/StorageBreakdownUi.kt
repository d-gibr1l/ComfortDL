package com.comfort.app.ui.main

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.comfort.app.R
import com.comfort.app.data.PrivateVault
import com.comfort.app.theme.AppBottomSheet
import com.comfort.app.theme.ContinuousCapsuleShape
import com.comfort.app.theme.ContinuousRoundedRectShape
import com.comfort.app.theme.HeaderFontFamily
import com.comfort.app.theme.SoftPopupDialog
import com.comfort.app.ui.icons.outlined.CleaningServices
import com.comfort.app.ui.icons.outlined.Database
import com.comfort.app.ui.icons.outlined.Download
import com.comfort.app.ui.icons.outlined.LockOpen
import com.comfort.app.ui.icons.outlined.Memory
import com.comfort.app.ui.icons.outlined.Public
import com.comfort.app.ui.icons.outlined.SdStorage
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.comfort.app.util.LocalFormat
import com.comfort.app.util.RuntimeComponentKind
import com.comfort.app.util.RuntimeComponentUsage
import com.comfort.app.util.SiteStorageUsage
import com.comfort.app.util.StorageBreakdown
import com.comfort.app.util.StorageUsage
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val DEFAULT_VISIBLE_SITES = 5

/** Bottom sheet opened from the Library header's top-left Database button: presents the visual
 * storage breakdown (total used, phone free space, segmented bar, category cards with tappable
 * Cache & temp confirmation cleanup, expandable engines/offloaded status, and per-website usage). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StorageBreakdownSheet(
    onRequestUnlockPrivate: () -> Unit,
    onDismiss: () -> Unit,
    initialBreakdown: StorageBreakdown? = StorageUsage.lastBreakdown,
) {
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.86f).dp
    AppBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberSturdySheetState(),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight)
                .padding(horizontal = 20.dp),
        ) {
            SheetHeader(
                icon = Icons.Outlined.Database,
                title = stringResource(R.string.storage),
                subtitle = stringResource(R.string.how_much_space_downloads_are_using),
                modifier = Modifier.padding(top = 8.dp),
            )
            Spacer(Modifier.height(14.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
            ) {
                StorageBreakdownCard(
                    initialBreakdown = initialBreakdown,
                    onRequestUnlockPrivate = onRequestUnlockPrivate,
                )
                Spacer(Modifier.height(16.dp))
                Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
            }
        }
    }
}

/** Aesthetic Material 3 Expressive storage breakdown card: shows total space used with phone free
 * space, an animated segmented bar across Downloads / Private vault / Engines & runtime / Cache &
 * temp, an expandable per-engine view showing offloaded vs active components, a per-website
 * download breakdown, and a confirmation dialog when tapping Cache & temp. Private vault size and
 * item count stay hidden (and excluded from the total/bar) until [PrivateVault.unlocked] is true. */
@Composable
internal fun StorageBreakdownCard(
    initialBreakdown: StorageBreakdown? = StorageUsage.lastBreakdown,
    onRequestUnlockPrivate: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val privateUnlocked by PrivateVault.unlocked.collectAsStateWithLifecycle()

    var breakdown by remember { mutableStateOf(initialBreakdown ?: StorageUsage.lastBreakdown) }
    var isRefreshing by remember { mutableStateOf(false) }
    var isClearingCache by remember { mutableStateOf(false) }
    var cacheCleared by remember { mutableStateOf(false) }
    var confirmClearCache by remember { mutableStateOf(false) }
    var enginesExpanded by remember { mutableStateOf(false) }
    var showAllSites by remember { mutableStateOf(false) }

    fun reload(showSpinner: Boolean) {
        if (isRefreshing) return
        if (showSpinner) isRefreshing = true
        scope.launch {
            breakdown = StorageUsage.scan(context)
            isRefreshing = false
        }
    }

    LaunchedEffect(Unit) {
        if (breakdown == null) {
            breakdown = StorageUsage.scan(context)
        } else if (System.nanoTime() - StorageUsage.lastScanNanos >= 2_000_000_000L) {
            // Wait for the sheet's opening spring to settle before silently refreshing in place.
            kotlinx.coroutines.delay(320)
            breakdown = StorageUsage.scan(context)
        }
    }

    val scheme = MaterialTheme.colorScheme
    val downloadsColor = scheme.primary
    val enginesColor = scheme.secondary
    // buildLight/buildDark themes (including Yin & Yang monochrome) share tertiary == secondary;
    // step Private vault cleanly toward outline so all 4 storage segments stay visually distinct.
    val privateColor = if (scheme.tertiary != scheme.secondary) {
        scheme.tertiary
    } else {
        lerp(scheme.secondary, scheme.outline, 0.55f)
    }
    val cacheColor = scheme.error

    val data = breakdown
    if (data == null) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(12.dp))
            Text(
                stringResource(R.string.storage_scanning),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    val visiblePrivateBytes = if (privateUnlocked) data.privateVaultBytes else 0L
    val visibleTotalBytes = data.downloadsBytes + visiblePrivateBytes + data.enginesBytes + data.cacheBytes

    Column(modifier = Modifier.fillMaxWidth()) {
        // 1. Hero header: total storage used + refresh button + phone free space pill
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.storage_total_used).uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    letterSpacing = 0.8.sp,
                )
                Spacer(Modifier.height(2.dp))
                AnimatedContent(
                    targetState = formatFileSize(visibleTotalBytes),
                    transitionSpec = {
                        fadeIn(tween(220)) togetherWith fadeOut(tween(140))
                    },
                    label = "storageTotalUsed",
                ) { sizeText ->
                    Text(
                        text = sizeText,
                        style = MaterialTheme.typography.headlineLarge.copy(
                            fontFamily = HeaderFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                    )
                }
            }
            IconButton(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    cacheCleared = false
                    reload(showSpinner = true)
                },
                enabled = !isRefreshing && !isClearingCache,
            ) {
                if (isRefreshing) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = stringResource(R.string.storage_refresh),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (data.deviceFreeBytes > 0L) {
            Spacer(Modifier.height(8.dp))
            Surface(
                shape = ContinuousCapsuleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.SdStorage,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.storage_free_on_phone, formatFileSize(data.deviceFreeBytes)),
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // 2. Animated segmented storage proportion bar
        Spacer(Modifier.height(16.dp))
        val targetFractions = remember(data.downloadsBytes, visiblePrivateBytes, data.enginesBytes, data.cacheBytes) {
            StorageUsage.normalizedBarFractions(
                listOf(data.downloadsBytes, visiblePrivateBytes, data.enginesBytes, data.cacheBytes),
            )
        }
        val segmentColors = listOf(downloadsColor, privateColor, enginesColor, cacheColor)
        SegmentedStorageBar(
            fractions = targetFractions,
            colors = segmentColors,
        )

        // 3. Four category breakdown tiles
        Spacer(Modifier.height(14.dp))
        val total = visibleTotalBytes.coerceAtLeast(1L)
        fun sharePercent(bytes: Long): String? {
            if (visibleTotalBytes <= 0L || bytes <= 0L) return null
            val pct = ((bytes.toDouble() / total.toDouble()) * 100.0).roundToInt().coerceIn(1, 100)
            return LocalFormat.percent(pct)
        }

        val activeEngines = data.components.count { it.installed }
        val offloadedEngines = data.components.count { !it.installed }
        val enginesSubtitle = if (offloadedEngines > 0) {
            stringResource(R.string.storage_engines_active_offloaded, activeEngines, offloadedEngines)
        } else {
            stringResource(R.string.storage_engines_active_only, activeEngines)
        }

        val cacheSubtitle = if (data.cleanableCacheBytes > 0L) {
            stringResource(R.string.storage_cache_cleanable, formatFileSize(data.cleanableCacheBytes))
        } else {
            stringResource(R.string.storage_cache_nothing_to_clear)
        }

        val privateSubtitle = when {
            !privateUnlocked -> stringResource(R.string.storage_private_locked)
            data.privateVaultCount > 0 ->
                pluralStringResource(R.plurals.download_archive_site_items, data.privateVaultCount, data.privateVaultCount)
            else -> stringResource(R.string.storage_private_empty)
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            StorageCategoryTile(
                icon = Icons.Outlined.Download,
                accent = downloadsColor,
                title = stringResource(R.string.downloads),
                subtitle = pluralStringResource(R.plurals.backup_history_count, data.downloadsCount, data.downloadsCount),
                sizeText = formatFileSize(data.downloadsBytes),
                percentText = sharePercent(data.downloadsBytes),
            )

            StorageCategoryTile(
                icon = if (privateUnlocked) Icons.Outlined.LockOpen else Icons.Outlined.Lock,
                accent = privateColor,
                title = stringResource(R.string.storage_cat_private),
                subtitle = privateSubtitle,
                sizeText = if (privateUnlocked) formatFileSize(data.privateVaultBytes) else null,
                percentText = if (privateUnlocked) sharePercent(data.privateVaultBytes) else null,
                lockedBadge = if (!privateUnlocked) stringResource(R.string.storage_private_locked_badge) else null,
                onClick = if (!privateUnlocked && onRequestUnlockPrivate != null) {
                    {
                        haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                        onRequestUnlockPrivate()
                    }
                } else null,
            )

            StorageEnginesExpandableTile(
                accent = enginesColor,
                subtitle = enginesSubtitle,
                sizeText = formatFileSize(data.enginesBytes),
                percentText = sharePercent(data.enginesBytes),
                components = data.components,
                expanded = enginesExpanded,
                onToggle = {
                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    enginesExpanded = !enginesExpanded
                },
            )

            StorageCategoryTile(
                icon = Icons.Outlined.CleaningServices,
                accent = cacheColor,
                title = stringResource(R.string.storage_cat_cache),
                subtitle = if (isClearingCache) stringResource(R.string.clearing_cache) else cacheSubtitle,
                sizeText = formatFileSize(data.cacheBytes),
                percentText = sharePercent(data.cacheBytes),
                loading = isClearingCache,
                onClick = if (!isClearingCache && !isRefreshing && data.cleanableCacheBytes > 0L) {
                    {
                        haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                        confirmClearCache = true
                    }
                } else null,
            )

            ToggleReveal(cacheCleared) {
                StatusRow(
                    icon = Icons.Outlined.CheckCircle,
                    text = stringResource(R.string.cache_cleared),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }

        // 4. Downloads by website breakdown (non-private only)
        if (data.sites.isNotEmpty()) {
            Spacer(Modifier.height(20.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Public,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.storage_by_website),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    shape = ContinuousCapsuleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Text(
                        text = pluralStringResource(R.plurals.site_count, data.sites.size, data.sites.size),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))

            val maxSiteBytes = data.sites.maxOf { it.bytes }.coerceAtLeast(1L)
            val visibleSites = if (showAllSites) data.sites else data.sites.take(DEFAULT_VISIBLE_SITES)

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = ContinuousRoundedRectShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    visibleSites.forEach { site ->
                        SiteStorageRow(
                            site = site,
                            maxBytes = maxSiteBytes,
                            barColor = downloadsColor,
                        )
                    }
                    if (data.sites.size > DEFAULT_VISIBLE_SITES) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            TextButton(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                    showAllSites = !showAllSites
                                },
                                shape = com.comfort.app.theme.ContinuousCapsuleShape,
                            ) {
                                Text(
                                    text = if (showAllSites) {
                                        stringResource(R.string.storage_show_less)
                                    } else {
                                        stringResource(R.string.storage_show_all_sites, data.sites.size)
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                        }
                    }
                }
            }
        }

    }

    if (confirmClearCache) {
        SoftPopupDialog(
            onDismissRequest = { confirmClearCache = false },
            maxWidth = 340.dp,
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
                            .background(cacheColor.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CleaningServices,
                            contentDescription = null,
                            tint = cacheColor,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = stringResource(R.string.clear_cache),
                        style = MaterialTheme.typography.titleLarge.copy(fontFamily = HeaderFontFamily),
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    text = stringResource(R.string.storage_cache_cleanable, formatFileSize(data.cleanableCacheBytes)),
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.leftover_temp_files_from_interrupted_downloads),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(20.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FilledTonalButton(
                        onClick = { close { confirmClearCache = false } },
                        modifier = Modifier.weight(1f),
                        shape = ContinuousCapsuleShape,
                        contentPadding = PaddingValues(horizontal = 14.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.action_cancel),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Button(
                        onClick = {
                            close {
                                confirmClearCache = false
                                haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                                isClearingCache = true
                                scope.launch {
                                    breakdown = StorageUsage.clearCacheAndRescan(context)
                                    cacheCleared = true
                                    isClearingCache = false
                                }
                            }
                        },
                        modifier = Modifier.weight(1f),
                        shape = ContinuousCapsuleShape,
                        contentPadding = PaddingValues(horizontal = 14.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Delete,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.clear_cache),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SegmentedStorageBar(
    fractions: List<Float>,
    colors: List<Color>,
) {
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val animFractions = fractions.mapIndexed { idx, target ->
        animateFloatAsState(
            targetValue = target,
            animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow),
            label = "storageSeg$idx",
        ).value
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(14.dp)
            .clip(ContinuousCapsuleShape)
            .background(trackColor),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val activeIndices = animFractions.indices.filter { animFractions[it] > 0.002f }
            if (activeIndices.isEmpty()) return@Canvas
            val gapPx = 3.dp.toPx()
            val totalGap = gapPx * (activeIndices.size - 1).coerceAtLeast(0)
            val usableWidth = (size.width - totalGap).coerceAtLeast(0f)
            val sumActive = activeIndices.sumOf { animFractions[it].toDouble() }.toFloat().coerceAtLeast(0.0001f)
            val corner = CornerRadius(4.dp.toPx(), 4.dp.toPx())
            var x = 0f
            activeIndices.forEachIndexed { pos, idx ->
                val segW = (usableWidth * (animFractions[idx] / sumActive)).coerceAtLeast(0f)
                if (segW > 0f) {
                    drawRoundRect(
                        color = colors[idx],
                        topLeft = Offset(x, 0f),
                        size = Size(segW, size.height),
                        cornerRadius = corner,
                    )
                    x += segW
                    if (pos < activeIndices.lastIndex) x += gapPx
                }
            }
        }
    }
}

@Composable
private fun StorageCategoryTile(
    icon: ImageVector,
    accent: Color,
    title: String,
    subtitle: String,
    sizeText: String?,
    percentText: String?,
    lockedBadge: String? = null,
    loading: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = ContinuousRoundedRectShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(18.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(10.dp))
            if (loading) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            } else if (lockedBadge != null) {
                Surface(
                    shape = ContinuousCapsuleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                ) {
                    Text(
                        text = lockedBadge,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            } else if (sizeText != null) {
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = sizeText,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (percentText != null) {
                        Text(
                            text = percentText,
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StorageEnginesExpandableTile(
    accent: Color,
    subtitle: String,
    sizeText: String,
    percentText: String?,
    components: List<RuntimeComponentUsage>,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
        label = "enginesChevron",
    )

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = ContinuousRoundedRectShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Memory,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.storage_cat_engines),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = sizeText,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (percentText != null) {
                        Text(
                            text = percentText,
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Outlined.KeyboardArrowDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(20.dp)
                        .graphicsLayer { rotationZ = chevronRotation },
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(tween(220)) + fadeIn(tween(180)),
                exit = shrinkVertically(tween(180)) + fadeOut(tween(120)),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    Spacer(Modifier.height(2.dp))
                    components.forEach { item ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (item.installed) accent
                                        else MaterialTheme.colorScheme.outlineVariant,
                                    ),
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = componentLabel(item.kind),
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (item.installed) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.width(8.dp))
                            if (item.installed) {
                                Text(
                                    text = formatFileSize(item.bytes),
                                    style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                Surface(
                                    shape = ContinuousCapsuleShape,
                                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                ) {
                                    Text(
                                        text = stringResource(R.string.storage_component_offloaded),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun componentLabel(kind: RuntimeComponentKind): String = when (kind) {
    RuntimeComponentKind.PYTHON_CORE -> stringResource(R.string.storage_component_python)
    RuntimeComponentKind.YT_DLP -> "yt-dlp"
    RuntimeComponentKind.GALLERY_DL -> "gallery-dl"
    RuntimeComponentKind.INSTALOADER -> "Instaloader"
    RuntimeComponentKind.CURL_CFFI -> stringResource(R.string.storage_component_curl_cffi)
    RuntimeComponentKind.ARIA2 -> "aria2"
}

@Composable
private fun SiteStorageRow(
    site: SiteStorageUsage,
    maxBytes: Long,
    barColor: Color,
) {
    val targetFraction = (site.bytes.toFloat() / maxBytes.toFloat()).coerceIn(0.03f, 1f)
    val animatedFraction by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow),
        label = "siteBar_${site.siteName}",
    )

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = site.siteName,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = pluralStringResource(R.plurals.download_archive_site_items, site.itemCount, site.itemCount),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = formatFileSize(site.bytes),
                style = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                ),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Spacer(Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(ContinuousCapsuleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(animatedFraction)
                    .height(6.dp)
                    .clip(ContinuousCapsuleShape)
                    .background(barColor.copy(alpha = 0.85f)),
            )
        }
    }
}
