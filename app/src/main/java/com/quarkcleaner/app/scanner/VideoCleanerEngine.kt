package com.quarkcleaner.app.scanner

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.quarkcleaner.app.model.CleanProgress
import com.quarkcleaner.app.model.CleanResult
import com.quarkcleaner.app.model.EmptyFolderItem
import com.quarkcleaner.app.model.EmptyFolderTarget
import com.quarkcleaner.app.model.FileTarget
import com.quarkcleaner.app.model.VideoSegmentGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

class VideoCleanerEngine(private val context: Context) {

    suspend fun cleanGroups(
        groups: List<VideoSegmentGroup>,
        deleteCompanionM3u8: Boolean = true,
        onProgress: (CleanProgress) -> Unit
    ): CleanResult = withContext(Dispatchers.IO) {
        val totalFiles = groups.sumOf { it.fileCount }.coerceAtLeast(1)
        var deletedFiles = 0
        var freedBytes = 0L
        var deletedGroups = 0
        var failedGroups = 0

        for (group in groups) {
            coroutineContext.ensureActive()
            onProgress(
                CleanProgress(
                    deletedFiles = deletedFiles,
                    totalFiles = totalFiles,
                    freedBytes = freedBytes,
                    currentGroupName = group.displayName
                )
            )

            val (groupDeleted, groupBytes, success) = when (val target = group.target) {
                is FileTarget.LocalDirectory -> deleteLocalGroup(
                    target = target,
                    deleteCompanion = deleteCompanionM3u8,
                    onFileDeleted = { bytes ->
                        deletedFiles++
                        freedBytes += bytes
                        if (deletedFiles % 10 == 0 || deletedFiles == totalFiles) {
                            onProgress(
                                CleanProgress(
                                    deletedFiles = deletedFiles,
                                    totalFiles = totalFiles,
                                    freedBytes = freedBytes,
                                    currentGroupName = group.displayName
                                )
                            )
                        }
                    }
                )

                is FileTarget.SafDirectory -> deleteSafGroup(
                    target = target,
                    deleteCompanion = deleteCompanionM3u8,
                    onFileDeleted = { bytes ->
                        deletedFiles++
                        freedBytes += bytes
                        if (deletedFiles % 5 == 0 || deletedFiles == totalFiles) {
                            onProgress(
                                CleanProgress(
                                    deletedFiles = deletedFiles,
                                    totalFiles = totalFiles,
                                    freedBytes = freedBytes,
                                    currentGroupName = group.displayName
                                )
                            )
                        }
                    }
                )
            }

            if (success || groupDeleted > 0) {
                deletedGroups++
            } else {
                failedGroups++
            }
        }

        onProgress(
            CleanProgress(
                deletedFiles = deletedFiles,
                totalFiles = totalFiles,
                freedBytes = freedBytes,
                currentGroupName = "清理完成"
            )
        )

        CleanResult(
            deletedGroups = deletedGroups,
            deletedFiles = deletedFiles,
            freedBytes = freedBytes,
            failedGroups = failedGroups
        )
    }

    suspend fun cleanEmptyFolders(items: List<EmptyFolderItem>): Int = withContext(Dispatchers.IO) {
        var deletedCount = 0
        // Sort deepest paths first so child empty folders are deleted before parent empty folders
        val sorted = items.sortedByDescending { it.displayPath.length }
        for (item in sorted) {
            coroutineContext.ensureActive()
            val deleted = when (val target = item.target) {
                is EmptyFolderTarget.LocalPath -> {
                    val dir = File(target.path)
                    dir.exists() && dir.isDirectory && (dir.listFiles()?.isEmpty() == true) && dir.delete()
                }
                is EmptyFolderTarget.SafPath -> {
                    val doc = resolveSafDirectory(target.treeUri, target.relativePathSegments)
                    doc != null && doc.exists() && doc.isDirectory && doc.listFiles().isEmpty() && doc.delete()
                }
            }
            if (deleted) deletedCount++
        }
        deletedCount
    }

    private suspend fun deleteLocalGroup(
        target: FileTarget.LocalDirectory,
        deleteCompanion: Boolean,
        onFileDeleted: (Long) -> Unit
    ): Triple<Int, Long, Boolean> {
        var count = 0
        var bytes = 0L
        val dir = File(target.directoryPath)

        if (dir.exists() && dir.isDirectory) {
            val files = dir.listFiles().orEmpty()
            for (file in files) {
                coroutineContext.ensureActive()
                val size = if (file.isFile) file.length().coerceAtLeast(0L) else 0L
                val ok = if (file.isDirectory) file.deleteRecursively() else file.delete()
                if (ok) {
                    count++
                    bytes += size
                    onFileDeleted(size)
                }
            }
            dir.delete()
        }

        if (deleteCompanion) {
            for (companionPath in target.companionFilePaths) {
                coroutineContext.ensureActive()
                val companion = File(companionPath)
                if (companion.exists() && companion.isFile) {
                    val size = companion.length().coerceAtLeast(0L)
                    if (companion.delete()) {
                        count++
                        bytes += size
                        onFileDeleted(size)
                    }
                }
            }
        }

        val dirRemoved = !dir.exists()
        return Triple(count, bytes, dirRemoved)
    }

    private suspend fun deleteSafGroup(
        target: FileTarget.SafDirectory,
        deleteCompanion: Boolean,
        onFileDeleted: (Long) -> Unit
    ): Triple<Int, Long, Boolean> {
        var count = 0
        var bytes = 0L

        val dirDoc = resolveSafDirectory(target.treeUri, target.relativePathSegments)

        if (dirDoc != null && dirDoc.exists()) {
            val children = dirDoc.listFiles()
            for (child in children) {
                coroutineContext.ensureActive()
                val size = if (!child.isDirectory) child.length().coerceAtLeast(0L) else 0L
                val deleted = runCatching {
                    DocumentsContract.deleteDocument(context.contentResolver, child.uri)
                }.getOrDefault(false) || child.delete()
                if (deleted) {
                    count++
                    bytes += size
                    onFileDeleted(size)
                }
            }
            // Only remove the directory itself if it is a subdirectory (never delete the user's root tree)
            if (target.relativePathSegments.isNotEmpty()) {
                runCatching {
                    DocumentsContract.deleteDocument(context.contentResolver, dirDoc.uri)
                }.getOrDefault(false) || dirDoc.delete()
            }
        }

        if (deleteCompanion) {
            for (uriStr in target.companionFileUris) {
                coroutineContext.ensureActive()
                val uri = Uri.parse(uriStr)
                val companion = DocumentFile.fromSingleUri(context, uri)
                val size = companion?.length()?.coerceAtLeast(0L) ?: 0L
                val deleted = runCatching {
                    DocumentsContract.deleteDocument(context.contentResolver, uri)
                }.getOrDefault(false) || (companion?.delete() == true)
                if (deleted) {
                    count++
                    bytes += size
                    onFileDeleted(size)
                }
            }
        }

        val dirRemoved = target.relativePathSegments.isEmpty() || dirDoc == null || !dirDoc.exists()
        return Triple(count, bytes, dirRemoved)
    }

    private fun resolveSafDirectory(treeUri: String, relativePathSegments: List<String>): DocumentFile? {
        var current = DocumentFile.fromTreeUri(context, Uri.parse(treeUri)) ?: return null
        for (segment in relativePathSegments) {
            current = current.findFile(segment) ?: return null
        }
        return current
    }
}
