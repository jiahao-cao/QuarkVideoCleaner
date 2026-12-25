package com.quarkcleaner.app.scanner

import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.documentfile.provider.DocumentFile
import com.quarkcleaner.app.model.CustomDirectory
import com.quarkcleaner.app.model.EmptyFolderItem
import com.quarkcleaner.app.model.EmptyFolderTarget
import com.quarkcleaner.app.model.FileTarget
import com.quarkcleaner.app.model.ScanProgress
import com.quarkcleaner.app.model.ScanSummary
import com.quarkcleaner.app.model.StorageSource
import com.quarkcleaner.app.model.VideoSegmentGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

class QuarkVideoScanner(private val context: Context) {

    companion object {
        private const val MAX_SCAN_DEPTH = 6

        /**
         * Well-known Quark / UC segmented video download paths relative to external storage root.
         */
        val DEFAULT_QUARK_RELATIVE_PATHS = listOf(
            "Quark/Download",
            "Quark/Download/Video",
            "QuarkDownloads",
            "Download/Quark",
            "Movies/Quark",
            "UCDownloads",
            "Android/data/com.quark.browser/files/Quark/Download"
        )
    }

    suspend fun scan(
        includePublicQuarkDirs: Boolean,
        customDirectories: List<CustomDirectory>,
        minChunkThreshold: Int = 8,
        onProgress: (ScanProgress) -> Unit
    ): ScanSummary = withContext(Dispatchers.IO) {
        val groups = mutableListOf<VideoSegmentGroup>()
        val emptyFolders = mutableListOf<EmptyFolderItem>()
        val visitedLocalPaths = hashSetOf<String>()
        val scannedRoots = mutableListOf<String>()

        var scannedDirCount = 0
        var totalFoundBytes = 0L

        fun emitProgress(location: String) {
            onProgress(
                ScanProgress(
                    scannedDirectories = scannedDirCount,
                    currentLocation = location,
                    foundGroups = groups.size,
                    foundBytes = totalFoundBytes
                )
            )
        }

        // 1. Scan known public Quark directories
        if (includePublicQuarkDirs) {
            val externalRoot = Environment.getExternalStorageDirectory()
            val candidateRoots = DEFAULT_QUARK_RELATIVE_PATHS
                .map { rel -> File(externalRoot, rel) }
                .filter { it.exists() && it.isDirectory && it.canRead() }
                // Avoid scanning a child root twice if its parent root is already in the list
                .let { existing ->
                    existing.filter { candidate ->
                        val cPath = candidate.canonicalPath
                        existing.none { other ->
                            val oPath = other.canonicalPath
                            oPath != cPath && cPath.startsWith(oPath + File.separator)
                        }
                    }
                }

            for (root in candidateRoots) {
                coroutineContext.ensureActive()
                val relativeRoot = toReadableLocalPath(root, externalRoot)
                scannedRoots.add(relativeRoot)

                scanLocalDirectory(
                    dir = root,
                    externalRoot = externalRoot,
                    parentSiblingFileNames = emptyList(),
                    parentDir = null,
                    depth = 0,
                    minChunkThreshold = minChunkThreshold,
                    visitedPaths = visitedLocalPaths,
                    groups = groups,
                    emptyFolders = emptyFolders,
                    onDirVisited = { pathLabel ->
                        scannedDirCount++
                        emitProgress(pathLabel)
                    },
                    onGroupFound = { bytes ->
                        totalFoundBytes += bytes
                        emitProgress(relativeRoot)
                    }
                )
            }
        }

        // 2. Scan user-selected SAF custom directories
        for (customDir in customDirectories) {
            coroutineContext.ensureActive()
            val treeUri = Uri.parse(customDir.uriString)
            val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
            if (rootDoc == null || !rootDoc.exists() || !rootDoc.isDirectory || !rootDoc.canRead()) {
                continue
            }

            val rootLabel = customDir.displayName.ifBlank { rootDoc.name ?: "自定义目录" }
            scannedRoots.add("授权目录: $rootLabel")

            scanSafDirectory(
                docDir = rootDoc,
                treeUriString = customDir.uriString,
                relativePathSegments = emptyList(),
                pathPrefix = rootLabel,
                parentSiblingFiles = emptyList(),
                depth = 0,
                minChunkThreshold = minChunkThreshold,
                groups = groups,
                emptyFolders = emptyFolders,
                onDirVisited = { pathLabel ->
                    scannedDirCount++
                    emitProgress(pathLabel)
                },
                onGroupFound = { bytes ->
                    totalFoundBytes += bytes
                    emitProgress(rootLabel)
                }
            )
        }

        val sortedGroups = groups.sortedByDescending { it.totalBytes }
        ScanSummary(
            groups = sortedGroups,
            emptyFolders = emptyFolders,
            scannedDirectories = scannedDirCount,
            scannedRoots = scannedRoots
        )
    }

    private suspend fun scanLocalDirectory(
        dir: File,
        externalRoot: File,
        parentSiblingFileNames: List<String>,
        parentDir: File?,
        depth: Int,
        minChunkThreshold: Int,
        visitedPaths: MutableSet<String>,
        groups: MutableList<VideoSegmentGroup>,
        emptyFolders: MutableList<EmptyFolderItem>,
        onDirVisited: (String) -> Unit,
        onGroupFound: (Long) -> Unit
    ): Boolean {
        coroutineContext.ensureActive()
        if (depth > MAX_SCAN_DEPTH) return false

        val canonical = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
        if (!visitedPaths.add(canonical)) return false

        val readablePath = toReadableLocalPath(dir, externalRoot)
        onDirVisited(readablePath)

        val children = dir.listFiles() ?: return false
        if (children.isEmpty()) {
            // Only treat sub-folders (not the top-level Quark root itself) as cleanable empty folders
            if (depth > 0) {
                emptyFolders.add(
                    EmptyFolderItem(
                        id = "empty_local_$canonical",
                        displayName = dir.name,
                        displayPath = readablePath,
                        source = StorageSource.PUBLIC_QUARK,
                        target = EmptyFolderTarget.LocalPath(dir.absolutePath)
                    )
                )
            }
            return true
        }

        val directFiles = mutableListOf<FileEntryInfo>()
        val subDirs = mutableListOf<File>()

        for (child in children) {
            if (child.isDirectory) {
                subDirs.add(child)
            } else {
                directFiles.add(
                    FileEntryInfo(
                        name = child.name,
                        sizeBytes = child.length(),
                        isDirectory = false,
                        lastModified = child.lastModified()
                    )
                )
            }
        }

        // Check if this directory itself is a segmented video package
        val matchingM3u8Names = if (parentDir != null) {
            SegmentClassifier.findMatchingSiblingM3u8Names(dir.name, parentSiblingFileNames)
        } else {
            emptyList()
        }

        val classification = SegmentClassifier.classifyDirectory(
            folderName = dir.name,
            directFiles = directFiles,
            hasSiblingM3u8 = matchingM3u8Names.isNotEmpty(),
            isQuarkContext = true,
            minChunkThreshold = minChunkThreshold
        )

        if (classification != null && subDirs.isEmpty()) {
            val companionFiles = if (parentDir != null) {
                matchingM3u8Names.mapNotNull { name ->
                    val f = File(parentDir, name)
                    if (f.exists() && f.isFile) f else null
                }
            } else {
                emptyList()
            }

            val companionBytes = companionFiles.sumOf { it.length().coerceAtLeast(0L) }
            val totalBytes = classification.totalBytes + companionBytes
            val totalCount = classification.fileCount + companionFiles.size

            groups.add(
                VideoSegmentGroup(
                    id = "local_$canonical",
                    displayName = SegmentClassifier.cleanDisplayName(dir.name),
                    rawFolderName = dir.name,
                    displayPath = readablePath,
                    source = StorageSource.PUBLIC_QUARK,
                    category = classification.category,
                    fileCount = totalCount,
                    totalBytes = totalBytes,
                    lastModified = maxOf(classification.latestModified, dir.lastModified()),
                    extensionSummary = classification.extensionSummary,
                    sampleFileNames = classification.sampleFileNames,
                    target = FileTarget.LocalDirectory(
                        directoryPath = dir.absolutePath,
                        companionFilePaths = companionFiles.map { it.absolutePath }
                    ),
                    isSelected = true
                )
            )
            onGroupFound(totalBytes)
            return false
        }

        // Otherwise recurse into subdirectories
        val currentFileNames = directFiles.map { it.name }
        var allSubDirsEmpty = true
        for (sub in subDirs) {
            val subWasEmpty = scanLocalDirectory(
                dir = sub,
                externalRoot = externalRoot,
                parentSiblingFileNames = currentFileNames,
                parentDir = dir,
                depth = depth + 1,
                minChunkThreshold = minChunkThreshold,
                visitedPaths = visitedPaths,
                groups = groups,
                emptyFolders = emptyFolders,
                onDirVisited = onDirVisited,
                onGroupFound = onGroupFound
            )
            if (!subWasEmpty) {
                allSubDirsEmpty = false
            }
        }

        // If this folder has no files and all its children were empty folders, it is effectively empty too
        if (directFiles.isEmpty() && allSubDirsEmpty && depth > 0) {
            emptyFolders.add(
                EmptyFolderItem(
                    id = "empty_local_$canonical",
                    displayName = dir.name,
                    displayPath = readablePath,
                    source = StorageSource.PUBLIC_QUARK,
                    target = EmptyFolderTarget.LocalPath(dir.absolutePath)
                )
            )
            return true
        }

        return false
    }

    private suspend fun scanSafDirectory(
        docDir: DocumentFile,
        treeUriString: String,
        relativePathSegments: List<String>,
        pathPrefix: String,
        parentSiblingFiles: List<DocumentFile>,
        depth: Int,
        minChunkThreshold: Int,
        groups: MutableList<VideoSegmentGroup>,
        emptyFolders: MutableList<EmptyFolderItem>,
        onDirVisited: (String) -> Unit,
        onGroupFound: (Long) -> Unit
    ): Boolean {
        coroutineContext.ensureActive()
        if (depth > MAX_SCAN_DEPTH) return false

        onDirVisited(pathPrefix)

        val children = docDir.listFiles()
        if (children.isEmpty()) {
            if (depth > 0) {
                emptyFolders.add(
                    EmptyFolderItem(
                        id = "empty_saf_${docDir.uri}",
                        displayName = docDir.name ?: "未命名目录",
                        displayPath = pathPrefix,
                        source = StorageSource.CUSTOM_SAF,
                        target = EmptyFolderTarget.SafPath(
                            treeUri = treeUriString,
                            relativePathSegments = relativePathSegments
                        )
                    )
                )
            }
            return true
        }

        val directFiles = mutableListOf<FileEntryInfo>()
        val directDocFiles = mutableListOf<DocumentFile>()
        val subDirs = mutableListOf<DocumentFile>()

        for (child in children) {
            val childName = child.name ?: continue
            if (child.isDirectory) {
                subDirs.add(child)
            } else {
                directDocFiles.add(child)
                directFiles.add(
                    FileEntryInfo(
                        name = childName,
                        sizeBytes = child.length(),
                        isDirectory = false,
                        lastModified = child.lastModified()
                    )
                )
            }
        }

        val folderName = docDir.name ?: pathPrefix
        val parentFileNames = parentSiblingFiles.mapNotNull { it.name }
        val matchingM3u8Names = SegmentClassifier.findMatchingSiblingM3u8Names(folderName, parentFileNames)

        val classification = SegmentClassifier.classifyDirectory(
            folderName = folderName,
            directFiles = directFiles,
            hasSiblingM3u8 = matchingM3u8Names.isNotEmpty(),
            isQuarkContext = true,
            minChunkThreshold = minChunkThreshold
        )

        if (classification != null && subDirs.isEmpty()) {
            val companionDocs = parentSiblingFiles.filter { doc ->
                val name = doc.name
                name != null && matchingM3u8Names.any { it.equals(name, ignoreCase = true) }
            }
            val companionBytes = companionDocs.sumOf { it.length().coerceAtLeast(0L) }
            val totalBytes = classification.totalBytes + companionBytes
            val totalCount = classification.fileCount + companionDocs.size

            groups.add(
                VideoSegmentGroup(
                    id = "saf_${docDir.uri}",
                    displayName = SegmentClassifier.cleanDisplayName(folderName),
                    rawFolderName = folderName,
                    displayPath = pathPrefix,
                    source = StorageSource.CUSTOM_SAF,
                    category = classification.category,
                    fileCount = totalCount,
                    totalBytes = totalBytes,
                    lastModified = maxOf(classification.latestModified, docDir.lastModified()),
                    extensionSummary = classification.extensionSummary,
                    sampleFileNames = classification.sampleFileNames,
                    target = FileTarget.SafDirectory(
                        treeUri = treeUriString,
                        relativePathSegments = relativePathSegments,
                        companionFileUris = companionDocs.map { it.uri.toString() }
                    ),
                    isSelected = true
                )
            )
            onGroupFound(totalBytes)
            return false
        }

        var allSubDirsEmpty = true
        for (sub in subDirs) {
            val subName = sub.name ?: "目录"
            val subWasEmpty = scanSafDirectory(
                docDir = sub,
                treeUriString = treeUriString,
                relativePathSegments = relativePathSegments + subName,
                pathPrefix = "$pathPrefix/$subName",
                parentSiblingFiles = directDocFiles,
                depth = depth + 1,
                minChunkThreshold = minChunkThreshold,
                groups = groups,
                emptyFolders = emptyFolders,
                onDirVisited = onDirVisited,
                onGroupFound = onGroupFound
            )
            if (!subWasEmpty) {
                allSubDirsEmpty = false
            }
        }

        if (directFiles.isEmpty() && allSubDirsEmpty && depth > 0) {
            emptyFolders.add(
                EmptyFolderItem(
                    id = "empty_saf_${docDir.uri}",
                    displayName = folderName,
                    displayPath = pathPrefix,
                    source = StorageSource.CUSTOM_SAF,
                    target = EmptyFolderTarget.SafPath(
                        treeUri = treeUriString,
                        relativePathSegments = relativePathSegments
                    )
                )
            )
            return true
        }

        return false
    }

    private fun toReadableLocalPath(file: File, externalRoot: File): String {
        val rootPath = externalRoot.absolutePath
        val fullPath = file.absolutePath
        return if (fullPath.startsWith(rootPath)) {
            fullPath.removePrefix(rootPath).removePrefix(File.separator).ifEmpty { "内部存储" }
        } else {
            fullPath
        }
    }
}
