package com.comfort.app.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * One item's own settings in a download of several (the Configure sheet: select only that item and
 * change anything). Same meaning as the [DownloadEntity] fields of the same names; each is the
 * whole value for that item, not a change on top of the download's.
 */
@Serializable
data class ItemSettings(
    val videoQuality: String? = null,
    val outputFormat: String? = null,
    val audioFormat: String? = null,
    val saveThumbnail: Boolean? = null,
    val extraCommands: String? = null,
    val clipRange: String? = null,
    val filenameTemplate: String? = null,
    val audioLanguage: String? = null,
    val subtitleLanguages: String? = null,
) {
    /** [entity] with these settings instead of its own. */
    fun applyTo(entity: DownloadEntity): DownloadEntity = entity.copy(
        videoQuality = videoQuality,
        outputFormat = outputFormat,
        audioFormat = audioFormat,
        saveThumbnail = saveThumbnail,
        extraCommands = extraCommands,
        clipRange = clipRange,
        filenameTemplate = filenameTemplate,
        audioLanguage = audioLanguage,
        subtitleLanguages = subtitleLanguages,
    )

    companion object {
        /** [entity]'s own settings, as an item's. */
        fun of(entity: DownloadEntity) = ItemSettings(
            entity.videoQuality, entity.outputFormat, entity.audioFormat, entity.saveThumbnail, entity.extraCommands,
            entity.clipRange, entity.filenameTemplate, entity.audioLanguage, entity.subtitleLanguages,
        )
    }
}

/** [DownloadEntity.itemSettings]: item number (1-based, as in itemFilter) to its own settings. */
object ItemOverrides {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    fun encode(byItem: Map<Int, ItemSettings>): String? =
        byItem.takeIf { it.isNotEmpty() }?.mapKeys { it.key.toString() }?.let { json.encodeToString(it) }

    fun decode(text: String?): Map<Int, ItemSettings> {
        if (text.isNullOrBlank()) return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, ItemSettings>>(text).mapNotNull { (k, v) -> k.toIntOrNull()?.let { it to v } }.toMap()
        }.getOrDefault(emptyMap())
    }

    /** "num in {1,3,4}" (the itemFilter the sheet writes), as its numbers. */
    fun numbers(itemFilter: String?): Set<Int>? {
        val inner = Regex("""^\s*num\s+in\s*\{([\d\s,]*)\}\s*$""").find(itemFilter ?: return null)?.groupValues?.get(1) ?: return null
        return inner.split(',').mapNotNull { it.trim().toIntOrNull() }.toSet().ifEmpty { null }
    }

    fun filterOf(nums: Collection<Int>): String = "num in {${nums.sorted().joinToString(",")}}"

    /**
     * The runs [entity] is downloaded in: the items on the download's own settings first, then
     * each item with settings of its own, alone. Null when there's nothing to split (no item
     * settings, or no item list to split them from): it runs once, as before.
     */
    fun passes(entity: DownloadEntity): List<DownloadEntity>? {
        val byItem = decode(entity.itemSettings)
        if (byItem.isEmpty()) return null
        val selected = numbers(entity.itemFilter) ?: return null
        val own = byItem.filterKeys { it in selected }
        if (own.isEmpty()) return null
        val rest = selected - own.keys
        return buildList {
            if (rest.isNotEmpty()) add(entity.copy(itemFilter = filterOf(rest), itemSettings = null))
            own.toSortedMap().forEach { (num, settings) ->
                add(settings.applyTo(entity).copy(itemFilter = filterOf(listOf(num)), itemSettings = null))
            }
        }
    }
}
