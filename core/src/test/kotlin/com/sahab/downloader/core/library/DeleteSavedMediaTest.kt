package com.sahab.downloader.core.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DeleteSavedMediaTest {
    @Test fun aStaleSelectionDoesNotDeleteItsReplacement() {
        val store = TestStore()
        val delete = DeleteSavedMedia(store, { error("Unexpected deletion") }, { error("Unexpected checkpoint cleanup") })

        assertFalse(delete.execute(7, "old-reference"))
        assertEquals("current-reference", store.reference)
    }

    @Test fun deletingAFileClearsTheLibraryRecordBeforeItsCheckpoint() {
        val store = TestStore()
        val delete = DeleteSavedMedia(store, { reference ->
            assertEquals(store.reference, reference)
        }, { id ->
            assertEquals(7L, id)
            assertEquals(null, store.reference)
        })

        assertTrue(delete.execute(7, "current-reference"))
        assertFalse(delete.execute(7, "current-reference"))
    }

    @Test fun aFileDeletionFailureKeepsTheLibraryRecordAndCheckpoint() {
        val store = TestStore()
        val delete = DeleteSavedMedia(store, { error("File provider failed") }, { error("Unexpected checkpoint cleanup") })

        assertThrows(IllegalStateException::class.java) { delete.execute(7, "current-reference") }
        assertEquals("current-reference", store.reference)
    }

    private class TestStore : SavedMediaStore {
        var reference: String? = "current-reference"

        override fun savedFileReference(id: Long): String? = reference.takeIf { id == 7L }

        override fun removeSavedFile(id: Long, fileReference: String): Boolean {
            if (savedFileReference(id) != fileReference) return false
            reference = null
            return true
        }
    }
}
