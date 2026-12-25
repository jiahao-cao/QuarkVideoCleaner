package com.quarkcleaner.app.scanner

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import com.quarkcleaner.app.model.CleanProgress
import com.quarkcleaner.app.model.CleanResult
import com.quarkcleaner.app.model.EmptyFolderItem
import com.quarkcleaner.app.model.EmptyFolderTarget
import com.quarkcleaner.app.model.FileTarget
import com.quarkcleaner.app.model.VideoSegmentGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

class VideoCleanerEngine(private val context: Context) {

    companion object {
        private const val LOCAL_DELETE_WORKERS = 8
        private const val SAF_DELETE_WORKERS = 6
        private const val PROGRESS_THROTTLE_MS = 100L
        private val DOC_ID_ONLY_PROJECTION = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
    }

    suspend fun cleanGroups(
        groups: List<VideoSegmentGroup>,
        deleteCompanionM3u8: Boolean = true,
        onProgress: (CleanProgress) -> Unit
    ): CleanResult = withContext(Dispatchers.IO) {
        val totalFiles = groups.sumOf { it.fileCount }.coerceAtLeast(1)
        val deletedFilesAtomic = AtomicInteger(0)
        val freedBytesAtomic = AtomicLong(0L)
        val lastEmitMs = AtomicLong(0L)

        var deletedGroups = 0
        var failedGroups = 0

        fun emitProgress(groupName: String, force: Boolean = false) {
            val now = SystemClock.elapsedRealtime()
            val prev = lastEmitMs.get()
            if (force || now - prev >= PROGRESS_THROTTLE_MS) {
                if (force || lastEmitMs.compareAndSet(prev, now)) {
                    onProgress(
                        CleanProgress(
                            deletedFiles = deletedFilesAtomic.get().coerceAtMost(totalFiles),
                            totalFiles = totalFiles,
                            freedBytes = freedBytesAtomic.get(),
                            currentGroupName = groupName
                        )
                    )
                }
            }
        }

        for (group in groups) {
            coroutineContext.ensureActive()
            emitProgress(group.displayName, force = true)

            val avgBytesPerFile = if (group.fileCount > 0) {
                (group.totalBytes / group.fileCount).coerceAtLeast(0L)
            } else {
                0L
            }

            val (groupDeleted, success) = when (val target = group.target) {
                is FileTarget.LocalDirectory -> deleteLocalGroupParallel(
                    target = target,
                    deleteCompanion = deleteCompanionM3u8,
                    onBatchDeleted = { count ->
                        deletedFilesAtomic.addAndGet(count)
                        freedBytesAtomic.addAndGet(count * avgBytesPerFile)
                        emitProgress(group.displayName)
                    }
                )

                is FileTarget.SafDirectory -> deleteSafGroupFast(
                    group = group,
                    target = target,
                    deleteCompanion = deleteCompanionM3u8,
                    onBatchDeleted = { count, bytes ->
                        deletedFilesAtomic.addAndGet(count)
                        freedBytesAtomic.addAndGet(bytes)
                        emitProgress(group.displayName)
                    }
                )
            }

            if (success || groupDeleted > 0) {
                deletedGroups++
            } else {
                failedGroups++
            }
        }

        val finalDeletedFiles = deletedFilesAtomic.get()
        // If all groups succeeded, report exact known total bytes rather than integer-division approximation
        val exactFreedBytes = if (failedGroups == 0) {
            groups.sumOf { it.totalBytes }
        } else {
            freedBytesAtomic.get()
        }

        onProgress(
            CleanProgress(
                deletedFiles = finalDeletedFiles.coerceAtLeast(totalFiles),
                totalFiles = totalFiles,
                freedBytes = exactFreedBytes,
                currentGroupName = "清理完成"
            )
        )

        CleanResult(
            deletedGroups = deletedGroups,
            deletedFiles = finalDeletedFiles,
            freedBytes = exactFreedBytes,
            failedGroups = failedGroups
        )
    }

    suspend fun cleanEmptyFolders(items: List<EmptyFolderItem>): Int = withContext(Dispatchers.IO) {
        var deletedCount = 0
        val sorted = items.sortedByDescending { it.displayPath.length }
        for (item in sorted) {
            coroutineContext.ensureActive()
            val deleted = when (val target = item.target) {
                is EmptyFolderTarget.LocalPath -> {
                    val dir = File(target.path)
                    dir.exists() && dir.isDirectory && (dir.list()?.isEmpty() == true) && dir.delete()
                }
                is EmptyFolderTarget.SafDocument -> {
                    val treeUri = Uri.parse(target.treeUri)
                    val isEmpty = isSafDirEmpty(treeUri, target.documentId)
                    if (isEmpty) {
                        val dirUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, target.documentId)
                        runCatching {
                            DocumentsContract.deleteDocument(context.contentResolver, dirUri)
                        }.getOrDefault(false)
                    } else {
                        false
                    }
                }
            }
            if (deleted) deletedCount++
        }
        deletedCount
    }

    private suspend fun deleteLocalGroupParallel(
        target: FileTarget.LocalDirectory,
        deleteCompanion: Boolean,
        onBatchDeleted: (Int) -> Unit
    ): Pair<Int, Boolean> {
        val dir = File(target.directoryPath)
        val deletedTotal = AtomicInteger(0)

        if (dir.exists() && dir.isDirectory) {
            val entries = mutableListOf<Path>()
            runCatching {
                Files.newDirectoryStream(dir.toPath()).use { stream ->
                    for (entry in stream) {
                        entries.add(entry)
                    }
                }
            }.onFailure {
                dir.listFiles()?.forEach { entries.add(it.toPath()) }
            }

            if (entries.isNotEmpty()) {
                val workerCount = LOCAL_DELETE_WORKERS.coerceAtMost(entries.size)
                val chunkSize = ((entries.size + workerCount - 1) / workerCount).coerceAtLeast(1)
                val chunks = entries.chunked(chunkSize)

                coroutineScope {
                    chunks.map { chunk ->
                        async(Dispatchers.IO) {
                            var localBatch = 0
                            for (path in chunk) {
                                coroutineContext.ensureActive()
                                val ok = runCatching {
                                    Files.deleteIfExists(path)
                                }.getOrElse {
                                    path.toFile().deleteRecursively()
                                }
                                if (ok) {
                                    deletedTotal.incrementAndGet()
                                    localBatch++
                                    if (localBatch >= 25) {
                                        onBatchDeleted(localBatch)
                                        localBatch = 0
                                    }
                                }
                            }
                            if (localBatch > 0) {
                                onBatchDeleted(localBatch)
                            }
                        }
                    }.awaitAll()
                }
            }

            // Remove the now-empty video directory
            runCatching { Files.deleteIfExists(dir.toPath()) }.onFailure { dir.delete() }
        }

        if (deleteCompanion) {
            var companionDeleted = 0
            for (companionPath in target.companionFilePaths) {
                coroutineContext.ensureActive()
                val ok = runCatching {
                    Files.deleteIfExists(File(companionPath).toPath())
                }.getOrDefault(false)
                if (ok) {
                    deletedTotal.incrementAndGet()
                    companionDeleted++
                }
            }
            if (companionDeleted > 0) {
                onBatchDeleted(companionDeleted)
            }
        }

        return deletedTotal.get() to !dir.exists()
    }

    /**
     * Ultra-fast SAF deletion:
     * 1. Attempts ONE-SHOT folder deletion (`DocumentsContract.deleteDocument` on the directory URI),
     *    which deletes the entire folder and all segments natively inside ExternalStorageProvider.
     * 2. Falls back to single-query + parallel coroutine deletion if the provider doesn't allow
     *    deleting non-empty directories directly (or if the target is the tree root itself).
     */
    private suspend fun deleteSafGroupFast(
        group: VideoSegmentGroup,
        target: FileTarget.SafDirectory,
        deleteCompanion: Boolean,
        onBatchDeleted: (Int, Long) -> Unit
    ): Pair<Int, Boolean> {
        val treeUri = Uri.parse(target.treeUri)
        val dirUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, target.documentId)
        val deletedTotal = AtomicInteger(0)
        var folderDeleted = false

        // Fast path: delete the entire folder in ONE IPC call when it's not the tree root
        if (!target.isTreeRoot) {
            folderDeleted = runCatching {
                DocumentsContract.deleteDocument(context.contentResolver, dirUri)
            }.getOrDefault(false)

            if (folderDeleted) {
                val estimatedFiles = (group.fileCount - target.companionFileUris.size).coerceAtLeast(1)
                deletedTotal.addAndGet(estimatedFiles)
                onBatchDeleted(estimatedFiles, group.totalBytes)
            }
        }

        // Fallback path: query all child document IDs in ONE call and delete in parallel
        if (!folderDeleted) {
            val childDocIds = querySafChildDocumentIds(treeUri, target.documentId)
            val avgBytes = if (childDocIds.isNotEmpty()) group.totalBytes / childDocIds.size else 0L

            if (childDocIds.isNotEmpty()) {
                val workerCount = SAF_DELETE_WORKERS.coerceAtMost(childDocIds.size)
                val chunkSize = ((childDocIds.size + workerCount - 1) / workerCount).coerceAtLeast(1)
                val chunks = childDocIds.chunked(chunkSize)

                coroutineScope {
                    chunks.map { chunk ->
                        async(Dispatchers.IO) {
                            var localBatch = 0
                            for (childDocId in chunk) {
                                coroutineContext.ensureActive()
                                val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childDocId)
                                val ok = runCatching {
                                    DocumentsContract.deleteDocument(context.contentResolver, childUri)
                                }.getOrDefault(false)
                                if (ok) {
                                    deletedTotal.incrementAndGet()
                                    localBatch++
                                    if (localBatch >= 10) {
                                        onBatchDeleted(localBatch, localBatch * avgBytes)
                                        localBatch = 0
                                    }
                                }
                            }
                            if (localBatch > 0) {
                                onBatchDeleted(localBatch, localBatch * avgBytes)
                            }
                        }
                    }.awaitAll()
                }
            }

            if (!target.isTreeRoot) {
                folderDeleted = runCatching {
                    DocumentsContract.deleteDocument(context.contentResolver, dirUri)
                }.getOrDefault(false)
            } else {
                folderDeleted = deletedTotal.get() > 0
            }
        }

        if (deleteCompanion && target.companionFileUris.isNotEmpty()) {
            var companionCount = 0
            for (uriStr in target.companionFileUris) {
                coroutineContext.ensureActive()
                val ok = runCatching {
                    DocumentsContract.deleteDocument(context.contentResolver, Uri.parse(uriStr))
                }.getOrDefault(false)
                if (ok) {
                    deletedTotal.incrementAndGet()
                    companionCount++
                }
            }
            if (companionCount > 0) {
                onBatchDeleted(companionCount, 0L)
            }
        }

        return deletedTotal.get() to folderDeleted
    }

    private fun querySafChildDocumentIds(treeUri: Uri, parentDocId: String): List<String> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val ids = mutableListOf<String>()
        runCatching {
            context.contentResolver.query(
                childrenUri,
                DOC_ID_ONLY_PROJECTION,
                null,
                null,
                null
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                while (cursor.moveToNext()) {
                    if (idIdx >= 0) {
                        cursor.getString(idIdx)?.let { ids.add(it) }
                    }
                }
            }
        }
        return ids
    }

    private fun isSafDirEmpty(treeUri: Uri, parentDocId: String): Boolean {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        return runCatching {
            context.contentResolver.query(
                childrenUri,
                DOC_ID_ONLY_PROJECTION,
                null,
                null,
                null
            )?.use { cursor ->
                !cursor.moveToFirst()
            } ?: false
        }.getOrDefault(false)
    }
}
