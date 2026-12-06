package com.sahab.downloader.core.library

fun checkedFolderName(name: String): String = name.trim().also {
    require(it.isNotEmpty()) { "Enter a folder name." }
    require(it.length <= 4096) { "The folder name is too long." }
}

interface SavedMediaStore {
    fun savedFileReference(id: Long): String?
    fun removeSavedFile(id: Long, fileReference: String): Boolean
}

fun interface SavedFileDeletion {
    fun delete(fileReference: String)
}

class DeleteSavedMedia(
    private val store: SavedMediaStore,
    private val files: SavedFileDeletion,
    private val forgetPlayback: (Long) -> Unit,
) {
    fun execute(id: Long, expectedFileReference: String?): Boolean {
        val reference = store.savedFileReference(id) ?: return false
        if (reference != expectedFileReference) return false
        files.delete(reference)
        if (!store.removeSavedFile(id, reference)) return false
        forgetPlayback(id)
        return true
    }
}
