package com.comfort.app.ui.main

import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.comfort.app.R
import com.comfort.app.data.LibraryCollection
import com.comfort.app.data.LibraryCollections
import com.comfort.app.theme.AppBottomSheet
import com.comfort.app.theme.HeaderFontFamily
import com.comfort.app.ui.icons.automirrored.outlined.HelpOutline
import com.comfort.app.ui.icons.outlined.BookmarkAdd
import com.comfort.app.ui.icons.outlined.Bookmarks

/**
 * Sheet opened from the Library header's Collections chip: pick a collection to filter by,
 * clear the active collection filter, or create / rename / delete collections.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryCollectionsBrowserSheet(
    activeCollectionId: String?,
    availableItemIds: Set<String>,
    onSelectCollection: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { LibraryCollections.ensureLoaded(context) }
    val collections by LibraryCollections.collections.collectAsState()
    var newName by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf<LibraryCollection?>(null) }
    var showHowToUse by remember { mutableStateOf(!LibraryCollections.hasSeenHowToUse(context)) }
    val focusManager = LocalFocusManager.current
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.82f).dp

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
                .imePadding()
                .verticalScroll(rememberScrollState()),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SheetHeader(
                    icon = Icons.Outlined.Bookmarks,
                    title = stringResource(R.string.collections_title),
                    subtitle = stringResource(R.string.collections_subtitle),
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { showHowToUse = true }) {
                    Icon(
                        Icons.AutoMirrored.Outlined.HelpOutline,
                        contentDescription = stringResource(R.string.collections_how_to_use_title),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.height(16.dp))
            Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        placeholder = { Text(stringResource(R.string.collection_new_hint)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = {
                            if (LibraryCollections.create(context, newName) != null) {
                                newName = ""
                                focusManager.clearFocus()
                            }
                        }),
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalIconButton(
                        onClick = {
                            if (LibraryCollections.create(context, newName) != null) {
                                newName = ""
                                focusManager.clearFocus()
                            }
                        },
                        enabled = newName.isNotBlank(),
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = stringResource(R.string.collection_create))
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onSelectCollection(null)
                                onDismiss()
                            }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.collections_all_items),
                            style = MaterialTheme.typography.bodyLarge.copy(fontFamily = HeaderFontFamily),
                            fontWeight = if (activeCollectionId == null) FontWeight.Bold else FontWeight.Medium,
                            color = if (activeCollectionId == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        if (activeCollectionId == null) {
                            Icon(Icons.Outlined.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        }
                    }

                    collections.forEach { col ->
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        )
                        val selected = col.id == activeCollectionId
                        val count = remember(col.itemIds, availableItemIds) {
                            col.itemIds.count { it in availableItemIds }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSelectCollection(col.id)
                                    onDismiss()
                                }
                                .padding(start = 16.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    col.name,
                                    style = MaterialTheme.typography.bodyLarge.copy(fontFamily = HeaderFontFamily),
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    pluralStringResource(R.plurals.item_count, count, count),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (selected) {
                                Icon(
                                    Icons.Outlined.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(end = 4.dp),
                                )
                            }
                            IconButton(onClick = { renaming = col }) {
                                Icon(
                                    Icons.Outlined.Edit,
                                    contentDescription = stringResource(R.string.rename),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(onClick = {
                                if (activeCollectionId == col.id) onSelectCollection(null)
                                LibraryCollections.delete(context, col.id)
                            }) {
                                Icon(
                                    Icons.Outlined.Delete,
                                    contentDescription = stringResource(R.string.delete),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    if (collections.isEmpty()) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        )
                        Text(
                            stringResource(R.string.collections_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
        }
    }

    renaming?.let { target ->
        RenameCollectionDialog(
            currentName = target.name,
            onDismiss = { renaming = null },
            onConfirm = { updated ->
                LibraryCollections.rename(context, target.id, updated)
                renaming = null
            },
        )
    }
    if (showHowToUse) {
        CollectionsHowToUseDialog(
            onDismiss = {
                LibraryCollections.markHowToUseSeen(context)
                showHowToUse = false
            },
        )
    }
}

@Composable
private fun CollectionsHowToUseDialog(onDismiss: () -> Unit) {
    val steps = listOf(
        stringResource(R.string.collections_how_to_use_step_create),
        stringResource(R.string.collections_how_to_use_step_add),
        stringResource(R.string.collections_how_to_use_step_filter),
        stringResource(R.string.collections_how_to_use_step_manage),
    )
    com.comfort.app.theme.SoftActionDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.collections_how_to_use_title),
        icon = Icons.Outlined.Bookmarks,
        confirmLabel = stringResource(R.string.collections_how_to_use_ok),
        onConfirm = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            steps.forEachIndexed { index, text ->
                Row(verticalAlignment = Alignment.Top) {
                    Text(
                        "${index + 1}.",
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = HeaderFontFamily),
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.width(20.dp),
                    )
                    Text(
                        text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

/**
 * Sheet to assign one or more Library downloads into custom collections (opened from a card's
 * ⋮ menu or from multi-select mode).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AssignCollectionsSheet(
    itemIds: Set<String>,
    onDismiss: () -> Unit,
) {
    if (itemIds.isEmpty()) return
    val context = LocalContext.current
    LaunchedEffect(Unit) { LibraryCollections.ensureLoaded(context) }
    val collections by LibraryCollections.collections.collectAsState()
    val singleId = itemIds.singleOrNull()
    var checkedIds by remember(itemIds, collections.size) {
        val initial = if (singleId != null) {
            LibraryCollections.collectionsContaining(singleId, collections)
        } else {
            collections.filter { col -> itemIds.all { it in col.itemIds } }.mapTo(HashSet()) { it.id }
        }
        mutableStateOf(initial)
    }
    var newName by remember { mutableStateOf("") }
    val focusManager = LocalFocusManager.current
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.82f).dp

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
                .imePadding()
                .verticalScroll(rememberScrollState()),
        ) {
            SheetHeader(
                icon = Icons.Outlined.BookmarkAdd,
                title = stringResource(R.string.add_to_collection),
                subtitle = if (itemIds.size > 1) {
                    pluralStringResource(R.plurals.item_count, itemIds.size, itemIds.size)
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
                        placeholder = { Text(stringResource(R.string.collection_new_hint)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = {
                            val created = LibraryCollections.create(context, newName, initialItemIds = itemIds)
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
                            val created = LibraryCollections.create(context, newName, initialItemIds = itemIds)
                            if (created != null) {
                                checkedIds = checkedIds + created.id
                                newName = ""
                                focusManager.clearFocus()
                            }
                        },
                        enabled = newName.isNotBlank(),
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = stringResource(R.string.collection_create))
                    }
                }
            }

            if (collections.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        collections.forEachIndexed { idx, col ->
                            if (idx > 0) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                )
                            }
                            val checked = col.id in checkedIds
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        checkedIds = if (checked) checkedIds - col.id else checkedIds + col.id
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { on ->
                                        checkedIds = if (on) checkedIds + col.id else checkedIds - col.id
                                    },
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    col.name,
                                    style = MaterialTheme.typography.bodyLarge.copy(fontFamily = HeaderFontFamily),
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    col.itemIds.size.toString(),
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
                    val created = if (newName.isNotBlank()) {
                        LibraryCollections.create(context, newName, initialItemIds = itemIds)
                    } else null
                    val finalChecked = if (created != null) checkedIds + created.id else checkedIds
                    if (singleId != null) {
                        LibraryCollections.setItemCollections(context, singleId, finalChecked)
                    } else {
                        collections.forEach { col ->
                            if (col.id in finalChecked) {
                                LibraryCollections.addItems(context, col.id, itemIds)
                            } else if (itemIds.all { it in col.itemIds }) {
                                LibraryCollections.removeItems(context, col.id, itemIds)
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

            Spacer(Modifier.height(12.dp))
            Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
        }
    }
}

@Composable
private fun RenameCollectionDialog(
    currentName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember(currentName) { mutableStateOf(currentName) }
    com.comfort.app.theme.SoftActionDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.rename),
        icon = Icons.Outlined.Edit,
        dismissLabel = stringResource(R.string.action_cancel),
        confirmLabel = stringResource(R.string.action_save),
        confirmEnabled = text.isNotBlank(),
        onConfirm = { onConfirm(text) },
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            singleLine = true,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
