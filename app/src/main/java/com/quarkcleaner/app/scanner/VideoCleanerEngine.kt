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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class VideoCleanerEngine(private val context: Context) {

    companion object {
        // 16 concurrent workers saturate Android 11+ MediaProvider FUSE thread pool
        private const val LOCAL_DELETE_WORKERS = 16
        private const val SAF_DELETE_WORKERS = 8
        private const val PROGRESS_THROTTLE_MS = 100L
        private val DOC_ID_ONLY_PROJECTION = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
    }

    private val localDeleteDispatcher = Dispatchers.IO.limitedParallelism(LOCAL_DELETE_WORKERS)
    private val safDeleteDispatcher = Dispatchers.IO.limitedParallelism(SAF_DELETE_WORKERS)

    suspend fun cleanGroups(
        groups: List<VideoSegmentGroup>,
        deleteCompanionM3u8: Boolean = true,
        onProgress: (CleanProgress) -> Unit
    ): CleanResult = withContext(localDeleteDispatcher) {
        val totalFiles = groups.sumOf { it.fileCount }.coerceAtLeast(1)
        val totalPlannedBytes = groups.sumOf { it.totalBytes }
        val avgBytesGlobal = (totalPlannedBytes / totalFiles).coerceAtLeast(0L)

        val deletedFilesAtomic = AtomicInteger(0)
        val freedBytesAtomic = AtomicLong(0L)
        val deletedGroupsAtomic = AtomicInteger(0)
        val failedGroupsAtomic = AtomicInteger(0)
        val lastEmitMs = AtomicLong(0L)

        fun emitProgress(label: String, force: Boolean = false) {
            val now = SystemClock.elapsedRealtime()
            val prev = lastEmitMs.get()
            if (force || now - prev >= PROGRESS_THROTTLE_MS) {
                if (force || lastEmitMs.compareAndSet(prev, now)) {
                    onProgress(
                        CleanProgress(
                            deletedFiles = deletedFilesAtomic.get().coerceAtMost(totalFiles),
                            totalFiles = totalFiles,
                            freedBytes = freedBytesAtomic.get().coerceAtMost(totalPlannedBytes),
                            currentGroupName = label
                        )
                    )
                }
            }
        }

        emitProgress("正在准备 16 路并发清理...", force = true)

        val localDirGroups = mutableListOf<Pair<VideoSegmentGroup, FileTarget.LocalDirectory>>()
        val localFileListGroups = mutableListOf<Pair<VideoSegmentGroup, FileTarget.LocalFileList>>()
        val safGroups = mutableListOf<Pair<VideoSegmentGroup, FileTarget.SafDirectory>>()

        for (group in groups) {
            when (val target = group.target) {
                is FileTarget.LocalDirectory -> localDirGroups.add(group to target)
                is FileTarget.LocalFileList -> localFileListGroups.add(group to target)
                is FileTarget.SafDirectory -> safGroups.add(group to target)
            }
        }

        coroutineScope {
            // 1. Cross-group flattened 16-worker parallel deletion for ALL local files!
            val localJob = async(localDeleteDispatcher) {
                if (localDirGroups.isEmpty() && localFileListGroups.isEmpty()) return@async

                val allFilesToDelete = mutableListOf<File>()
                val dirsToRemoveBottomUp = mutableListOf<File>()

                // Collect files from LocalDirectory groups (including nested cache subdirs)
                for ((_, target) in localDirGroups) {
                    coroutineContext.ensureActive()
                    val rootDir = File(target.directoryPath)
                    if (rootDir.exists() && rootDir.isDirectory) {
                        collectFilesAndDirs(rootDir, allFilesToDelete, dirsToRemoveBottomUp)
                    }
                    if (deleteCompanionM3u8) {
                        target.companionFilePaths.forEach { allFilesToDelete.add(File(it)) }
                    }
                }

                // Collect specific matched files from LocalFileList groups (never touches parent folder!)
                for ((_, target) in localFileListGroups) {
                    target.filePaths.forEach { allFilesToDelete.add(File(it)) }
                }

                // Delete ALL files across ALL groups in 16 parallel workers
                if (allFilesToDelete.isNotEmpty()) {
                    val workerCount = LOCAL_DELETE_WORKERS.coerceAtMost(allFilesToDelete.size)
                    val chunkSize = ((allFilesToDelete.size + workerCount - 1) / workerCount).coerceAtLeast(1)
                    val chunks = allFilesToDelete.chunked(chunkSize)

                    coroutineScope {
                        chunks.map { chunk ->
                            async(localDeleteDispatcher) {
                                var batch = 0
                                for (file in chunk) {
                                    coroutineContext.ensureActive()
                                    if (file.delete() || !file.exists()) {
                                        batch++
                                        if (batch >= 30) {
                                            deletedFilesAtomic.addAndGet(batch)
                                            freedBytesAtomic.addAndGet(batch * avgBytesGlobal)
                                            emitProgress("16 路并发极速清理中...")
                                            batch = 0
                                        }
                                    }
                                }
                                if (batch > 0) {
                                    deletedFilesAtomic.addAndGet(batch)
                                    freedBytesAtomic.addAndGet(batch * avgBytesGlobal)
                                    emitProgress("16 路并发极速清理中...")
                                }
                            }
                        }.awaitAll()
                    }
                }

                // Remove now-empty directories deepest-first
                dirsToRemoveBottomUp
                    .sortedByDescending { it.absolutePath.length }
                    .forEach { dir ->
                        runCatching { dir.delete() }
                    }

                // Tally local group success
                for ((_, target) in localDirGroups) {
                    if (!File(target.directoryPath).exists()) {
                        deletedGroupsAtomic.incrementAndGet()
                    } else {
                        failedGroupsAtomic.incrementAndGet()
                    }
                }
                for ((_, target) in localFileListGroups) {
                    val anyDeleted = target.filePaths.any { !File(it).exists() }
                    if (anyDeleted) deletedGroupsAtomic.incrementAndGet() else failedGroupsAtomic.incrementAndGet()
                }
            }

            // 2. Concurrent SAF group deletion (one-shot folder delete + parallel fallback)
            val safJob = async(safDeleteDispatcher) {
                if (safGroups.isEmpty()) return@async
                val gate = Semaphore(4)
                coroutineScope {
                    safGroups.map { (group, target) ->
                        async(safDeleteDispatcher) {
                            gate.withPermit {
                                val (count, ok) = deleteSafGroupFast(
                                    group = group,
                                    target = target,
                                    deleteCompanion = deleteCompanionM3u8,
                                    onBatchDeleted = { c, b ->
                                        deletedFilesAtomic.addAndGet(c)
                                        freedBytesAtomic.addAndGet(b)
                                        emitProgress("正在清理 ${group.displayName}")
                                    }
                                )
                                if (ok || count > 0) {
                                    deletedGroupsAtomic.incrementAndGet()
                                } else {
                                    failedGroupsAtomic.incrementAndGet()
                                }
                            }
                        }
                    }.awaitAll()
                }
            }

            localJob.await()
            safJob.await()
        }

        val failedGroups = failedGroupsAtomic.get()
        val finalDeletedFiles = deletedFilesAtomic.get()
        val exactFreedBytes = if (failedGroups == 0) totalPlannedBytes else freedBytesAtomic.get()

        onProgress(
            CleanProgress(
                deletedFiles = finalDeletedFiles.coerceAtLeast(totalFiles),
                totalFiles = totalFiles,
                freedBytes = exactFreedBytes,
                currentGroupName = "清理完成"
            )
        )

        CleanResult(
            deletedGroups = deletedGroupsAtomic.get(),
            deletedFiles = finalDeletedFiles,
            freedBytes = exactFreedBytes,
            failedGroups = failedGroups
        )
    }

    suspend fun cleanEmptyFolders(items: List<EmptyFolderItem>): Int = withContext(localDeleteDispatcher) {
        val deletedCount = AtomicInteger(0)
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
                    if (isSafDirEmpty(treeUri, target.documentId)) {
                        val dirUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, target.documentId)
                        runCatching {
                            DocumentsContract.deleteDocument(context.contentResolver, dirUri)
                        }.getOrDefault(false)
                    } else {
                        false
                    }
                }
            }
            if (deleted) deletedCount.incrementAndGet()
        }
        deletedCount.get()
    }

    private fun collectFilesAndDirs(
        rootDir: File,
        filesOut: MutableList<File>,
        dirsOut: MutableList<File>
    ) {
        val stack = ArrayDeque<File>()
        stack.add(rootDir)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            dirsOut.add(current)
            val children = current.listFiles() ?: continue
            for (child in children) {
                if (child.isDirectory) {
                    stack.add(child)
                } else {
                    filesOut.add(child)
                }
            }
        }
    }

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

        if (!folderDeleted) {
            val childDocIds = querySafChildDocumentIds(treeUri, target.documentId)
            val avgBytes = if (childDocIds.isNotEmpty()) group.totalBytes / childDocIds.size else 0L

            if (childDocIds.isNotEmpty()) {
                val workerCount = SAF_DELETE_WORKERS.coerceAtMost(childDocIds.size)
                val chunkSize = ((childDocIds.size + workerCount - 1) / workerCount).coerceAtLeast(1)
                val chunks = childDocIds.chunked(chunkSize)

                coroutineScope {
                    chunks.map { chunk ->
                        async(safDeleteDispatcher) {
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
