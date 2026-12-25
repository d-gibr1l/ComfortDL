package com.comfort.app.ui.main

import com.comfort.app.data.DownloadEntity
import com.comfort.app.data.DownloadStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class QueueExitMergeTest {
    private fun item(id: String) = DownloadEntity(
        id = id,
        url = "https://example.com/$id",
        title = "Item $id",
        thumbnailPath = null,
        status = DownloadStatus.QUEUED,
        progress = 0f,
        downloadedItems = 0,
        totalItems = 1,
        speedMbs = 0f,
        etaSeconds = 0,
        errorMessage = null,
        dateAdded = 0L,
    )

    @Test
    fun keepsSingleAndMultiDeletedItemsAtOriginalPositions() {
        val prev = listOf(item("a"), item("b"), item("c"), item("d"), item("e"))
        val curr = listOf(item("a"), item("c"), item("e"))
        val merged = mergeQueueDisplayItems(prev, curr, exitingIds = setOf("b", "d"))
        assertEquals(listOf("a", "b", "c", "d", "e"), merged.map { it.id })
    }

    @Test
    fun keepsTrailingAndAllDeletedItemsInOrder() {
        val prev = listOf(item("a"), item("b"), item("c"))
        val trailing = mergeQueueDisplayItems(prev, listOf(item("a")), exitingIds = setOf("b", "c"))
        assertEquals(listOf("a", "b", "c"), trailing.map { it.id })

        val allGone = mergeQueueDisplayItems(prev, emptyList(), exitingIds = setOf("a", "b", "c"))
        assertEquals(listOf("a", "b", "c"), allGone.map { it.id })
    }

    @Test
    fun doesNotDuplicateItemStillInLiveListDuringPendingDeleteWindow() {
        val prev = listOf(item("a"), item("b"), item("c"))
        val merged = mergeQueueDisplayItems(prev, prev, exitingIds = setOf("b"))
        assertEquals(listOf("a", "b", "c"), merged.map { it.id })
    }

    @Test
    fun dropsExitingItemOnceFinishedOrUndone() {
        val prev = listOf(item("a"), item("b"), item("c"))
        val afterFinish = mergeQueueDisplayItems(prev, listOf(item("a"), item("c")), exitingIds = emptySet())
        assertEquals(listOf("a", "c"), afterFinish.map { it.id })

        val afterUndo = mergeQueueDisplayItems(prev, listOf(item("a"), item("b"), item("c")), exitingIds = emptySet())
        assertEquals(listOf("a", "b", "c"), afterUndo.map { it.id })
    }

    @Test
    fun insertsNewArrivalWhileAnotherItemExits() {
        val prev = listOf(item("a"), item("b"), item("c"))
        val curr = listOf(item("new"), item("a"), item("c"))
        val merged = mergeQueueDisplayItems(prev, curr, exitingIds = setOf("b"))
        assertEquals(listOf("new", "a", "b", "c"), merged.map { it.id })
    }
}
