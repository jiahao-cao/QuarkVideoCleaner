package com.quarkcleaner.app.scanner

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.DocumentsContract
import com.quarkcleaner.app.model.CustomDirectory
import com.quarkcleaner.app.model.EmptyFolderItem
import com.quarkcleaner.app.model.EmptyFolderTarget
import com.quarkcleaner.app.model.FileTarget
import com.quarkcleaner.app.model.MatchCategory
import com.quarkcleaner.app.model.ScanMode
import com.quarkcleaner.app.model.ScanProgress
import com.quarkcleaner.app.model.ScanSummary
import com.quarkcleaner.app.model.StorageSource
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
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class QuarkVideoScanner(private val context: Context) {

    companion object {
        private const val MAX_SCAN_DEPTH_QUARK = 6
        private const val MAX_SCAN_DEPTH_FULL = 7
        private const val MAX_CONCURRENT_SCANS = 16
        private const val PROGRESS_THROTTLE_MS = 120L

        private val SAF_CHILD_PROJECTION = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )

        /**
         * Top-level personal media / system folders skipped during Full-Storage scan
         * for both safety (never touch user photos/music/chat media/game OBBs) and huge speed gains.
         */
        private val FULL_SCAN_PROTECTED_TOP_DIRS = setOf(
            "android", "dcim", "pictures", "music", "alarms", "notifications",
            "ringtones", "podcasts", "audiobooks", "recordings", "lost.dir"
        )

        /**
         * Deep chat/gallery folders skipped anywhere during Full-Storage scan
         * (often contain 50,000+ chat images/thumbnails that stall scanning).
         */
        private val FULL_SCAN_SKIP_SUBDIR_NAMES = setOf(
            "micromsg", "weixin", ".thumbnails", ".gallery", "cloudclone"
        )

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

    private data class SafChildRecord(
        val documentId: String,
        val name: String,
        val isDirectory: Boolean,
        val sizeBytes: Long,
        val lastModified: Long
    )

    private data class DirStats(
        val fileCount: Int,
        val totalBytes: Long,
        val latestModified: Long,
        val extSummary: Map<String, Int>,
        val samples: List<String>
    )

    private val scanDispatcher = Dispatchers.IO.limitedParallelism(MAX_CONCURRENT_SCANS)

    suspend fun scan(
        scanMode: ScanMode,
        includePublicStorage: Boolean,
        customDirectories: List<CustomDirectory>,
        minChunkThreshold: Int = 8,
        onProgress: (ScanProgress) -> Unit
    ): ScanSummary = withContext(scanDispatcher) {
        val groups = Collections.synchronizedList(mutableListOf<VideoSegmentGroup>())
        val emptyFolders = Collections.synchronizedList(mutableListOf<EmptyFolderItem>())
        val visitedLocalPaths = ConcurrentHashMap.newKeySet<String>()
        val scannedRoots = Collections.synchronizedList(mutableListOf<String>())

        val scannedDirCount = AtomicInteger(0)
        val totalFoundBytes = AtomicLong(0L)
        val lastEmitMs = AtomicLong(0L)
        val concurrencyGate = Semaphore(MAX_CONCURRENT_SCANS)

        fun emitProgress(location: String, force: Boolean = false) {
            val now = SystemClock.elapsedRealtime()
            val prev = lastEmitMs.get()
            if (force || now - prev >= PROGRESS_THROTTLE_MS) {
                if (force || lastEmitMs.compareAndSet(prev, now)) {
                    onProgress(
                        ScanProgress(
                            scannedDirectories = scannedDirCount.get(),
                            currentLocation = location,
                            foundGroups = groups.size,
                            foundBytes = totalFoundBytes.get()
                        )
                    )
                }
            }
        }

        val externalRoot = Environment.getExternalStorageDirectory()
        val isFullScan = (scanMode == ScanMode.FULL_STORAGE)
        val maxDepth = if (isFullScan) MAX_SCAN_DEPTH_FULL else MAX_SCAN_DEPTH_QUARK

        val localRootTasks = mutableListOf<Pair<File, StorageSource>>()
        val safOnlyDirs = mutableListOf<CustomDirectory>()

        if (includePublicStorage) {
            if (isFullScan) {
                // Full-phone scan: scan all top-level directories under /storage/emulated/0/ in parallel
                if (externalRoot.exists() && externalRoot.isDirectory && externalRoot.canRead()) {
                    scannedRoots.add("全盘内部存储 (/storage/emulated/0)")
                    val topChildren = externalRoot.listFiles().orEmpty()
                    for (child in topChildren) {
                        if (!child.isDirectory || !child.canRead()) continue
                        val lower = child.name.lowercase(Locale.ROOT)
                        if (lower in FULL_SCAN_PROTECTED_TOP_DIRS) continue
                        localRootTasks.add(child to StorageSource.FULL_DEVICE)
                    }
                }
            } else {
                // Quark-only fast scan
                val candidateRoots = DEFAULT_QUARK_RELATIVE_PATHS
                    .map { rel -> File(externalRoot, rel) }
                    .filter { it.exists() && it.isDirectory && it.canRead() }
                    .let { existing ->
                        existing.filter { candidate ->
                            val cPath = candidate.absolutePath
                            existing.none { other ->
                                val oPath = other.absolutePath
                                oPath != cPath && cPath.startsWith(oPath + File.separator)
                            }
                        }
                    }
                candidateRoots.forEach { localRootTasks.add(it to StorageSource.PUBLIC_QUARK) }
            }
        }

        for (customDir in customDirectories) {
            val fastLocalFile = if (includePublicStorage) {
                tryResolvePrimarySafToLocalFile(customDir.uriString, externalRoot)
            } else {
                null
            }
            if (fastLocalFile != null && fastLocalFile.exists() && fastLocalFile.isDirectory && fastLocalFile.canRead() && fastLocalFile.canWrite()) {
                localRootTasks.add(fastLocalFile to StorageSource.CUSTOM_SAF)
            } else {
                safOnlyDirs.add(customDir)
            }
        }

        coroutineScope {
            // In Full-Storage mode, run targeted fast scan of Android/data, Android/obb, Android/media
            // (detects uninstalled app leftovers + installed app cache/ folders without crawling 50k chat photos!)
            val androidResidualJob = if (includePublicStorage && isFullScan) {
                async(scanDispatcher) {
                    scanAndroidResidualsFast(
                        externalRoot = externalRoot,
                        groups = groups,
                        emptyFolders = emptyFolders,
                        onDirVisited = { pathLabel ->
                            scannedDirCount.incrementAndGet()
                            emitProgress(pathLabel)
                        },
                        onGroupFound = { bytes, pathLabel ->
                            totalFoundBytes.addAndGet(bytes)
                            emitProgress(pathLabel)
                        }
                    )
                }
            } else {
                null
            }

            val localJobs = localRootTasks.map { (root, source) ->
                async(scanDispatcher) {
                    val relativeRoot = toReadableLocalPath(root, externalRoot)
                    if (!isFullScan) {
                        scannedRoots.add(relativeRoot)
                    }
                    scanLocalDirectory(
                        dir = root,
                        externalRoot = externalRoot,
                        source = source,
                        isFullScan = isFullScan,
                        parentSiblingFileNames = emptyList(),
                        parentDir = null,
                        depth = if (isFullScan) 1 else 0,
                        maxDepth = maxDepth,
                        minChunkThreshold = minChunkThreshold,
                        visitedPaths = visitedLocalPaths,
                        groups = groups,
                        emptyFolders = emptyFolders,
                        concurrencyGate = concurrencyGate,
                        onDirVisited = { pathLabel ->
                            scannedDirCount.incrementAndGet()
                            emitProgress(pathLabel)
                        },
                        onGroupFound = { bytes, pathLabel ->
                            totalFoundBytes.addAndGet(bytes)
                            emitProgress(pathLabel)
                        }
                    )
                }
            }

            val safJobs = safOnlyDirs.map { customDir ->
                async(scanDispatcher) {
                    val treeUri = Uri.parse(customDir.uriString)
                    val rootDocId = runCatching {
                        DocumentsContract.getTreeDocumentId(treeUri)
                    }.getOrNull() ?: return@async

                    val rootLabel = customDir.displayName.ifBlank { "自定义目录" }
                    scannedRoots.add("授权目录: $rootLabel")

                    scanSafDirectoryFast(
                        treeUri = treeUri,
                        treeUriString = customDir.uriString,
                        documentId = rootDocId,
                        folderName = rootLabel,
                        pathPrefix = rootLabel,
                        parentSiblingFiles = emptyList(),
                        depth = 0,
                        maxDepth = maxDepth,
                        minChunkThreshold = minChunkThreshold,
                        groups = groups,
                        emptyFolders = emptyFolders,
                        concurrencyGate = concurrencyGate,
                        onDirVisited = { pathLabel ->
                            scannedDirCount.incrementAndGet()
                            emitProgress(pathLabel)
                        },
                        onGroupFound = { bytes, pathLabel ->
                            totalFoundBytes.addAndGet(bytes)
                            emitProgress(pathLabel)
                        }
                    )
                }
            }

            localJobs.awaitAll()
            safJobs.awaitAll()
            androidResidualJob?.await()
        }

        emitProgress("扫描完成", force = true)

        val sortedGroups = groups.toList().sortedByDescending { it.totalBytes }
        ScanSummary(
            groups = sortedGroups,
            emptyFolders = emptyFolders.toList(),
            scannedDirectories = scannedDirCount.get(),
            scannedRoots = scannedRoots.toList()
        )
    }

    private fun tryResolvePrimarySafToLocalFile(uriString: String, externalRoot: File): File? {
        return runCatching {
            val uri = Uri.parse(uriString)
            if (uri.authority != "com.android.externalstorage.documents") return null
            val docId = DocumentsContract.getTreeDocumentId(uri)
            if (!docId.startsWith("primary:", ignoreCase = true)) return null
            val relPath = docId.substringAfter(':')
            val normalizedRel = relPath.lowercase(Locale.ROOT)
            if (normalizedRel.startsWith("android/data") || normalizedRel.startsWith("android/obb")) {
                return null
            }
            if (relPath.isEmpty()) externalRoot else File(externalRoot, relPath)
        }.getOrNull()
    }

    private suspend fun scanLocalDirectory(
        dir: File,
        externalRoot: File,
        source: StorageSource,
        isFullScan: Boolean,
        parentSiblingFileNames: List<String>,
        parentDir: File?,
        depth: Int,
        maxDepth: Int,
        minChunkThreshold: Int,
        visitedPaths: MutableSet<String>,
        groups: MutableList<VideoSegmentGroup>,
        emptyFolders: MutableList<EmptyFolderItem>,
        concurrencyGate: Semaphore,
        onDirVisited: (String) -> Unit,
        onGroupFound: (Long, String) -> Unit
    ): Boolean {
        coroutineContext.ensureActive()
        if (depth > maxDepth) return false

        val absPath = dir.absolutePath
        if (!visitedPaths.add(absPath)) return false

        val readablePath = toReadableLocalPath(dir, externalRoot)
        if (isFullScan) {
            val lowerName = dir.name.lowercase(Locale.ROOT)
            if (lowerName in FULL_SCAN_SKIP_SUBDIR_NAMES) {
                return false
            }
        }

        onDirVisited(readablePath)

        // In full-phone scan, if this folder is explicitly a residual cache/temp/log directory,
        // aggregate its entire subtree in one pass and don't recurse further!
        if (isFullScan && depth >= 2 && SegmentClassifier.isResidualCacheFolderName(dir.name)) {
            val stats = computeSubtreeStatsFast(dir)
            if (stats.fileCount > 0 && stats.totalBytes > 0L) {
                groups.add(
                    VideoSegmentGroup(
                        id = "cache_local_$absPath",
                        displayName = "${dir.parentFile?.name ?: "应用"} / ${dir.name}",
                        rawFolderName = dir.name,
                        displayPath = readablePath,
                        source = source,
                        category = MatchCategory.APP_CACHE_RESIDUAL,
                        fileCount = stats.fileCount,
                        totalBytes = stats.totalBytes,
                        lastModified = maxOf(stats.latestModified, dir.lastModified()),
                        extensionSummary = stats.extSummary,
                        sampleFileNames = stats.samples,
                        target = FileTarget.LocalDirectory(directoryPath = absPath),
                        isSelected = true
                    )
                )
                onGroupFound(stats.totalBytes, readablePath)
                return false
            }
        }

        // Fast listing: separate directories and files WITHOUT calling length()/lastModified()
        // on unrelated files (avoids tens of thousands of slow FUSE stat syscalls!).
        val children = dir.listFiles() ?: return false
        if (children.isEmpty()) {
            if (depth > 0) {
                emptyFolders.add(
                    EmptyFolderItem(
                        id = "empty_local_$absPath",
                        displayName = dir.name,
                        displayPath = readablePath,
                        source = source,
                        target = EmptyFolderTarget.LocalPath(absPath)
                    )
                )
            }
            return true
        }

        val directFileObjects = mutableListOf<File>()
        val subDirs = mutableListOf<File>()

        for (child in children) {
            if (child.isDirectory) {
                subDirs.add(child)
            } else {
                directFileObjects.add(child)
            }
        }

        // 1. Check if this leaf folder is a segmented video package (pre-check by filename first!)
        if (subDirs.isEmpty() && directFileObjects.isNotEmpty()) {
            val matchingM3u8Names = if (parentDir != null) {
                SegmentClassifier.findMatchingSiblingM3u8Names(dir.name, parentSiblingFileNames)
            } else {
                emptyList()
            }

            val isQuarkContext = !isFullScan ||
                readablePath.contains("quark", ignoreCase = true) ||
                readablePath.contains("ucdownload", ignoreCase = true) ||
                readablePath.contains("m3u8", ignoreCase = true) ||
                readablePath.contains("video", ignoreCase = true)

            // Zero-stat pre-check using placeholder size 1L
            val preCheckInfos = directFileObjects.map { f ->
                FileEntryInfo(name = f.name, sizeBytes = 1L, isDirectory = false, lastModified = 0L)
            }
            val preMatch = SegmentClassifier.classifyDirectory(
                folderName = dir.name,
                directFiles = preCheckInfos,
                hasSiblingM3u8 = matchingM3u8Names.isNotEmpty(),
                isQuarkContext = isQuarkContext,
                minChunkThreshold = minChunkThreshold
            )

            if (preMatch != null) {
                // Only now stat the matched segment files to get exact bytes & timestamps
                val exactInfos = directFileObjects.map { f ->
                    FileEntryInfo(
                        name = f.name,
                        sizeBytes = f.length(),
                        isDirectory = false,
                        lastModified = f.lastModified()
                    )
                }
                val classification = SegmentClassifier.classifyDirectory(
                    folderName = dir.name,
                    directFiles = exactInfos,
                    hasSiblingM3u8 = matchingM3u8Names.isNotEmpty(),
                    isQuarkContext = isQuarkContext,
                    minChunkThreshold = minChunkThreshold
                )

                if (classification != null) {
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
                            id = "local_$absPath",
                            displayName = SegmentClassifier.cleanDisplayName(dir.name),
                            rawFolderName = dir.name,
                            displayPath = readablePath,
                            source = source,
                            category = classification.category,
                            fileCount = totalCount,
                            totalBytes = totalBytes,
                            lastModified = maxOf(classification.latestModified, dir.lastModified()),
                            extensionSummary = classification.extensionSummary,
                            sampleFileNames = classification.sampleFileNames,
                            target = FileTarget.LocalDirectory(
                                directoryPath = absPath,
                                companionFilePaths = companionFiles.map { it.absolutePath }
                            ),
                            isSelected = true
                        )
                    )
                    onGroupFound(totalBytes, readablePath)
                    return false
                }
            }
        }

        // 2. In Full-Storage scan, detect residual junk files (.log/.tmp/.bak/etc.) & leftover .apk files
        //    ONLY stat files whose filename matches junk or APK rules!
        if (isFullScan && directFileObjects.isNotEmpty()) {
            val junkEntries = mutableListOf<Pair<File, FileEntryInfo>>()
            val apkEntries = mutableListOf<Pair<File, FileEntryInfo>>()

            for (fileObj in directFileObjects) {
                val name = fileObj.name
                when {
                    SegmentClassifier.isResidualJunkFileName(name) -> {
                        junkEntries.add(
                            fileObj to FileEntryInfo(
                                name = name,
                                sizeBytes = fileObj.length(),
                                isDirectory = false,
                                lastModified = fileObj.lastModified()
                            )
                        )
                    }
                    SegmentClassifier.isApkFileName(name) -> {
                        apkEntries.add(
                            fileObj to FileEntryInfo(
                                name = name,
                                sizeBytes = fileObj.length(),
                                isDirectory = false,
                                lastModified = fileObj.lastModified()
                            )
                        )
                    }
                }
            }

            if (junkEntries.isNotEmpty()) {
                val totalJunkBytes = junkEntries.sumOf { it.second.sizeBytes.coerceAtLeast(0L) }
                if (totalJunkBytes > 0L || junkEntries.size >= 2) {
                    val extMap = junkEntries.groupingBy {
                        val dot = it.second.name.lastIndexOf('.')
                        if (dot > 0) it.second.name.substring(dot).lowercase(Locale.ROOT) else "杂项"
                    }.eachCount()

                    groups.add(
                        VideoSegmentGroup(
                            id = "junk_files_$absPath",
                            displayName = "${dir.name} 中的残留垃圾文件",
                            rawFolderName = dir.name,
                            displayPath = readablePath,
                            source = source,
                            category = MatchCategory.JUNK_FILES,
                            fileCount = junkEntries.size,
                            totalBytes = totalJunkBytes,
                            lastModified = junkEntries.maxOfOrNull { it.second.lastModified } ?: dir.lastModified(),
                            extensionSummary = extMap,
                            sampleFileNames = junkEntries.take(6).map { it.second.name },
                            target = FileTarget.LocalFileList(
                                parentDirectoryPath = absPath,
                                filePaths = junkEntries.map { it.first.absolutePath }
                            ),
                            isSelected = true
                        )
                    )
                    onGroupFound(totalJunkBytes, readablePath)
                }
            }

            if (apkEntries.isNotEmpty()) {
                val totalApkBytes = apkEntries.sumOf { it.second.sizeBytes.coerceAtLeast(0L) }
                groups.add(
                    VideoSegmentGroup(
                        id = "apk_files_$absPath",
                        displayName = "${dir.name} 中的残留安装包",
                        rawFolderName = dir.name,
                        displayPath = readablePath,
                        source = source,
                        category = MatchCategory.APK_LEFTOVERS,
                        fileCount = apkEntries.size,
                        totalBytes = totalApkBytes,
                        lastModified = apkEntries.maxOfOrNull { it.second.lastModified } ?: dir.lastModified(),
                        extensionSummary = mapOf(".apk" to apkEntries.size),
                        sampleFileNames = apkEntries.take(6).map { it.second.name },
                        target = FileTarget.LocalFileList(
                            parentDirectoryPath = absPath,
                            filePaths = apkEntries.map { it.first.absolutePath }
                        ),
                        isSelected = false
                    )
                )
                onGroupFound(totalApkBytes, readablePath)
            }
        }

        // 3. Recurse into subdirectories in parallel across ALL levels (bounded by semaphore)
        val currentFileNames = directFileObjects.map { it.name }
        val allSubDirsEmpty = if (subDirs.size >= 2 && depth <= 3) {
            coroutineScope {
                subDirs.map { sub ->
                    async(scanDispatcher) {
                        concurrencyGate.withPermit {
                            scanLocalDirectory(
                                dir = sub,
                                externalRoot = externalRoot,
                                source = source,
                                isFullScan = isFullScan,
                                parentSiblingFileNames = currentFileNames,
                                parentDir = dir,
                                depth = depth + 1,
                                maxDepth = maxDepth,
                                minChunkThreshold = minChunkThreshold,
                                visitedPaths = visitedPaths,
                                groups = groups,
                                emptyFolders = emptyFolders,
                                concurrencyGate = concurrencyGate,
                                onDirVisited = onDirVisited,
                                onGroupFound = onGroupFound
                            )
                        }
                    }
                }.awaitAll().all { it }
            }
        } else {
            var allEmpty = true
            for (sub in subDirs) {
                val subEmpty = scanLocalDirectory(
                    dir = sub,
                    externalRoot = externalRoot,
                    source = source,
                    isFullScan = isFullScan,
                    parentSiblingFileNames = currentFileNames,
                    parentDir = dir,
                    depth = depth + 1,
                    maxDepth = maxDepth,
                    minChunkThreshold = minChunkThreshold,
                    visitedPaths = visitedPaths,
                    groups = groups,
                    emptyFolders = emptyFolders,
                    concurrencyGate = concurrencyGate,
                    onDirVisited = onDirVisited,
                    onGroupFound = onGroupFound
                )
                if (!subEmpty) allEmpty = false
            }
            allEmpty
        }

        if (directFileObjects.isEmpty() && allSubDirsEmpty && depth > 0) {
            emptyFolders.add(
                EmptyFolderItem(
                    id = "empty_local_$absPath",
                    displayName = dir.name,
                    displayPath = readablePath,
                    source = source,
                    target = EmptyFolderTarget.LocalPath(absPath)
                )
            )
            return true
        }

        return false
    }

    /**
     * Targeted, super-fast scan of `/Android/data`, `/Android/obb`, and `/Android/media`:
     * 1. Detects uninstalled app leftovers by comparing folder package names against installed packages.
     * 2. For installed apps in `Android/data/<pkg>`, only inspects known `cache`/`temp`/`log` subdirs
     *    (never crawls tens of thousands of chat photos or active game data).
     */
    private suspend fun scanAndroidResidualsFast(
        externalRoot: File,
        groups: MutableList<VideoSegmentGroup>,
        emptyFolders: MutableList<EmptyFolderItem>,
        onDirVisited: (String) -> Unit,
        onGroupFound: (Long, String) -> Unit
    ) {
        val installedPackages = runCatching {
            context.packageManager.getInstalledApplications(0)
                .map { it.packageName.lowercase(Locale.ROOT) }
                .toHashSet()
        }.getOrDefault(emptySet())

        val androidZones = listOf(
            Triple(File(externalRoot, "Android/data"), "Android/data", true),
            Triple(File(externalRoot, "Android/obb"), "Android/obb", true),
            Triple(File(externalRoot, "Android/media"), "Android/media", false)
        )

        val safeCacheRelPaths = listOf("cache", "files/cache", "files/temp", "files/tmp", "files/log", "files/logs")

        for ((zoneDir, zoneLabel, defaultSelectUninstalled) in androidZones) {
            coroutineContext.ensureActive()
            if (!zoneDir.exists() || !zoneDir.isDirectory || !zoneDir.canRead()) continue
            onDirVisited(zoneLabel)

            val pkgDirs = zoneDir.listFiles() ?: continue
            for (pkgDir in pkgDirs) {
                coroutineContext.ensureActive()
                if (!pkgDir.isDirectory || !pkgDir.canRead()) continue

                val pkgName = pkgDir.name
                val lowerPkg = pkgName.lowercase(Locale.ROOT)
                val readablePkgPath = "$zoneLabel/$pkgName"
                onDirVisited(readablePkgPath)

                // Check if folder is empty
                val pkgChildren = pkgDir.list()
                if (pkgChildren != null && pkgChildren.isEmpty()) {
                    emptyFolders.add(
                        EmptyFolderItem(
                            id = "empty_android_${pkgDir.absolutePath}",
                            displayName = pkgName,
                            displayPath = readablePkgPath,
                            source = StorageSource.FULL_DEVICE,
                            target = EmptyFolderTarget.LocalPath(pkgDir.absolutePath)
                        )
                    )
                    continue
                }

                // Only treat folders containing '.' as Android package directories
                val looksLikePackage = lowerPkg.contains('.') && !lowerPkg.startsWith('.')
                val isInstalled = installedPackages.isEmpty() || (lowerPkg in installedPackages)

                if (looksLikePackage && !isInstalled) {
                    // Uninstalled app leftover!
                    val stats = computeSubtreeStatsFast(pkgDir)
                    if (stats.fileCount > 0 && stats.totalBytes > 0L) {
                        groups.add(
                            VideoSegmentGroup(
                                id = "uninstalled_${pkgDir.absolutePath}",
                                displayName = "已卸载残留: $pkgName",
                                rawFolderName = pkgName,
                                displayPath = readablePkgPath,
                                source = StorageSource.FULL_DEVICE,
                                category = MatchCategory.UNINSTALLED_APP_RESIDUAL,
                                fileCount = stats.fileCount,
                                totalBytes = stats.totalBytes,
                                lastModified = maxOf(stats.latestModified, pkgDir.lastModified()),
                                extensionSummary = stats.extSummary,
                                sampleFileNames = stats.samples,
                                target = FileTarget.LocalDirectory(directoryPath = pkgDir.absolutePath),
                                isSelected = defaultSelectUninstalled
                            )
                        )
                        onGroupFound(stats.totalBytes, readablePkgPath)
                    }
                    continue
                }

                // For installed apps inside Android/data, ONLY check targeted cache/temp/log folders
                if (zoneLabel == "Android/data") {
                    for (rel in safeCacheRelPaths) {
                        val cacheDir = File(pkgDir, rel)
                        if (!cacheDir.exists() || !cacheDir.isDirectory || !cacheDir.canRead()) continue
                        val stats = computeSubtreeStatsFast(cacheDir)
                        if (stats.fileCount > 0 && stats.totalBytes >= 16 * 1024L) {
                            val cachePath = "$readablePkgPath/$rel"
                            groups.add(
                                VideoSegmentGroup(
                                    id = "android_cache_${cacheDir.absolutePath}",
                                    displayName = "$pkgName 外部缓存",
                                    rawFolderName = cacheDir.name,
                                    displayPath = cachePath,
                                    source = StorageSource.FULL_DEVICE,
                                    category = MatchCategory.APP_CACHE_RESIDUAL,
                                    fileCount = stats.fileCount,
                                    totalBytes = stats.totalBytes,
                                    lastModified = maxOf(stats.latestModified, cacheDir.lastModified()),
                                    extensionSummary = stats.extSummary,
                                    sampleFileNames = stats.samples,
                                    target = FileTarget.LocalDirectory(directoryPath = cacheDir.absolutePath),
                                    isSelected = true
                                )
                            )
                            onGroupFound(stats.totalBytes, cachePath)
                        }
                    }
                }
            }
        }
    }

    private fun computeSubtreeStatsFast(root: File): DirStats {
        var fileCount = 0
        var totalBytes = 0L
        var latestModified = 0L
        val extCounts = linkedMapOf<String, Int>()
        val samples = mutableListOf<String>()

        val stack = ArrayDeque<File>()
        stack.add(root)

        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            val children = current.listFiles() ?: continue
            for (child in children) {
                if (child.isDirectory) {
                    stack.add(child)
                } else {
                    fileCount++
                    totalBytes += child.length().coerceAtLeast(0L)
                    val mod = child.lastModified()
                    if (mod > latestModified) latestModified = mod
                    if (samples.size < 6) samples.add(child.name)
                    val dot = child.name.lastIndexOf('.')
                    val ext = if (dot > 0 && dot < child.name.length - 1) {
                        child.name.substring(dot).lowercase(Locale.ROOT)
                    } else {
                        "无后缀"
                    }
                    extCounts[ext] = (extCounts[ext] ?: 0) + 1
                }
            }
        }

        return DirStats(
            fileCount = fileCount,
            totalBytes = totalBytes,
            latestModified = latestModified,
            extSummary = extCounts.entries.sortedByDescending { it.value }.take(6).associate { it.key to it.value },
            samples = samples
        )
    }

    private suspend fun scanSafDirectoryFast(
        treeUri: Uri,
        treeUriString: String,
        documentId: String,
        folderName: String,
        pathPrefix: String,
        parentSiblingFiles: List<SafChildRecord>,
        depth: Int,
        maxDepth: Int,
        minChunkThreshold: Int,
        groups: MutableList<VideoSegmentGroup>,
        emptyFolders: MutableList<EmptyFolderItem>,
        concurrencyGate: Semaphore,
        onDirVisited: (String) -> Unit,
        onGroupFound: (Long, String) -> Unit
    ): Boolean {
        coroutineContext.ensureActive()
        if (depth > maxDepth) return false

        onDirVisited(pathPrefix)

        val children = querySafChildrenBatch(treeUri, documentId)
        if (children.isEmpty()) {
            if (depth > 0) {
                emptyFolders.add(
                    EmptyFolderItem(
                        id = "empty_saf_${treeUriString}_$documentId",
                        displayName = folderName,
                        displayPath = pathPrefix,
                        source = StorageSource.CUSTOM_SAF,
                        target = EmptyFolderTarget.SafDocument(
                            treeUri = treeUriString,
                            documentId = documentId
                        )
                    )
                )
            }
            return true
        }

        val directFiles = mutableListOf<FileEntryInfo>()
        val directSafFiles = mutableListOf<SafChildRecord>()
        val subDirs = mutableListOf<SafChildRecord>()

        for (child in children) {
            if (child.isDirectory) {
                subDirs.add(child)
            } else {
                directSafFiles.add(child)
                directFiles.add(
                    FileEntryInfo(
                        name = child.name,
                        sizeBytes = child.sizeBytes,
                        isDirectory = false,
                        lastModified = child.lastModified
                    )
                )
            }
        }

        if (subDirs.isEmpty()) {
            val parentFileNames = parentSiblingFiles.map { it.name }
            val matchingM3u8Names = SegmentClassifier.findMatchingSiblingM3u8Names(folderName, parentFileNames)

            val classification = SegmentClassifier.classifyDirectory(
                folderName = folderName,
                directFiles = directFiles,
                hasSiblingM3u8 = matchingM3u8Names.isNotEmpty(),
                isQuarkContext = true,
                minChunkThreshold = minChunkThreshold
            )

            if (classification != null) {
                val companionRecords = parentSiblingFiles.filter { rec ->
                    matchingM3u8Names.any { it.equals(rec.name, ignoreCase = true) }
                }
                val companionBytes = companionRecords.sumOf { it.sizeBytes.coerceAtLeast(0L) }
                val totalBytes = classification.totalBytes + companionBytes
                val totalCount = classification.fileCount + companionRecords.size
                val companionUris = companionRecords.map { rec ->
                    DocumentsContract.buildDocumentUriUsingTree(treeUri, rec.documentId).toString()
                }

                groups.add(
                    VideoSegmentGroup(
                        id = "saf_${treeUriString}_$documentId",
                        displayName = SegmentClassifier.cleanDisplayName(folderName),
                        rawFolderName = folderName,
                        displayPath = pathPrefix,
                        source = StorageSource.CUSTOM_SAF,
                        category = classification.category,
                        fileCount = totalCount,
                        totalBytes = totalBytes,
                        lastModified = classification.latestModified,
                        extensionSummary = classification.extensionSummary,
                        sampleFileNames = classification.sampleFileNames,
                        target = FileTarget.SafDirectory(
                            treeUri = treeUriString,
                            documentId = documentId,
                            isTreeRoot = (depth == 0),
                            companionFileUris = companionUris
                        ),
                        isSelected = true
                    )
                )
                onGroupFound(totalBytes, pathPrefix)
                return false
            }
        }

        val allSubDirsEmpty = if (subDirs.size >= 2 && depth <= 2) {
            coroutineScope {
                subDirs.map { sub ->
                    async(scanDispatcher) {
                        concurrencyGate.withPermit {
                            scanSafDirectoryFast(
                                treeUri = treeUri,
                                treeUriString = treeUriString,
                                documentId = sub.documentId,
                                folderName = sub.name,
                                pathPrefix = "$pathPrefix/${sub.name}",
                                parentSiblingFiles = directSafFiles,
                                depth = depth + 1,
                                maxDepth = maxDepth,
                                minChunkThreshold = minChunkThreshold,
                                groups = groups,
                                emptyFolders = emptyFolders,
                                concurrencyGate = concurrencyGate,
                                onDirVisited = onDirVisited,
                                onGroupFound = onGroupFound
                            )
                        }
                    }
                }.awaitAll().all { it }
            }
        } else {
            var allEmpty = true
            for (sub in subDirs) {
                val subEmpty = scanSafDirectoryFast(
                    treeUri = treeUri,
                    treeUriString = treeUriString,
                    documentId = sub.documentId,
                    folderName = sub.name,
                    pathPrefix = "$pathPrefix/${sub.name}",
                    parentSiblingFiles = directSafFiles,
                    depth = depth + 1,
                    maxDepth = maxDepth,
                    minChunkThreshold = minChunkThreshold,
                    groups = groups,
                    emptyFolders = emptyFolders,
                    concurrencyGate = concurrencyGate,
                    onDirVisited = onDirVisited,
                    onGroupFound = onGroupFound
                )
                if (!subEmpty) allEmpty = false
            }
            allEmpty
        }

        if (directFiles.isEmpty() && allSubDirsEmpty && depth > 0) {
            emptyFolders.add(
                EmptyFolderItem(
                    id = "empty_saf_${treeUriString}_$documentId",
                    displayName = folderName,
                    displayPath = pathPrefix,
                    source = StorageSource.CUSTOM_SAF,
                    target = EmptyFolderTarget.SafDocument(
                        treeUri = treeUriString,
                        documentId = documentId
                    )
                )
            )
            return true
        }

        return false
    }

    private fun querySafChildrenBatch(treeUri: Uri, parentDocId: String): List<SafChildRecord> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val result = mutableListOf<SafChildRecord>()
        runCatching {
            context.contentResolver.query(
                childrenUri,
                SAF_CHILD_PROJECTION,
                null,
                null,
                null
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

                while (cursor.moveToNext()) {
                    val docId = if (idIdx >= 0) cursor.getString(idIdx) else null
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                    if (docId == null || name == null) continue
                    val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) else null
                    val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                    val modified = if (modIdx >= 0 && !cursor.isNull(modIdx)) cursor.getLong(modIdx) else 0L

                    result.add(
                        SafChildRecord(
                            documentId = docId,
                            name = name,
                            isDirectory = (mime == DocumentsContract.Document.MIME_TYPE_DIR),
                            sizeBytes = size,
                            lastModified = modified
                        )
                    )
                }
            }
        }
        return result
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
