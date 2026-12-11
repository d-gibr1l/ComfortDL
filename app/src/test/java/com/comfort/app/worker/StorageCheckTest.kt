package com.comfort.app.worker

import org.junit.Assert.assertEquals
import org.junit.Test

class StorageCheckTest {
    private val mb = 1024L * 1024

    @Test fun unknownOrSmallSizeNeedsTheFloor() {
        assertEquals(StorageCheck.MIN_FREE_BYTES, StorageCheck.neededBytes(0))
        assertEquals(StorageCheck.MIN_FREE_BYTES, StorageCheck.neededBytes(100 * mb))
    }

    @Test fun bigFileNeedsItsSizeAndAFifth() {
        assertEquals(1200 * mb, StorageCheck.neededBytes(1000 * mb))
    }
}
