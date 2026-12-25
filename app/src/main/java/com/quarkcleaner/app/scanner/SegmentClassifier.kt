package com.quarkcleaner.app.scanner

import com.quarkcleaner.app.model.MatchCategory
import java.util.Locale

/**
 * Lightweight file metadata used by [SegmentClassifier] so the detection heuristics
 * work identically for both `java.io.File` and Android SAF `DocumentFile` (and unit tests).
 */
data class FileEntryInfo(
    val name: String,
    val sizeBytes: Long,
    val isDirectory: Boolean,
    val lastModified: Long = 0L
)

data class ClassificationResult(
    val category: MatchCategory,
    val fileCount: Int,
    val totalBytes: Long,
    val extensionSummary: Map<String, Int>,
    val sampleFileNames: List<String>,
    val latestModified: Long
)

object SegmentClassifier {

    private val videoSegmentExtensions = setOf("ts", "m4s", "m4v", "f4v", "seg", "vseg", "ts_tmp")
    private val auxiliaryM3u8Extensions = setOf("m3u8", "key", "iv", "meta", "idx", "info")
    private val incompleteExtensions = setOf("qkdownload", "downloading", "part", "tmp", "uc!", "crdownload", "aria2", "qk")
    private val genericChunkExtensions = setOf("dat", "bin", "cache", "vcache", "chunk", "slice", "frag")

    // Normal user files that should NOT be mistaken for segmented video caches
    private val protectedUserExtensions = setOf(
        "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "raw",
        "mp3", "flac", "wav", "aac", "ogg", "m4a",
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md",
        "zip", "rar", "7z", "tar", "gz", "apk", "aab"
    )

    private val numericChunkRegex = Regex("^(?:seg|chunk|part|slice|frag|video|index|file)?[_\\-.]?\\d{1,7}$", RegexOption.IGNORE_CASE)
    private val hexHashRegex = Regex("^[0-9a-f]{8,64}$", RegexOption.IGNORE_CASE)

    // Residual cache/temp/log directory names safe to clean in full-phone scan
    private val residualCacheFolderNames = setOf(
        "cache", ".cache", "temp", ".temp", "tmp", ".tmp",
        "log", "logs", ".log", ".logs", "xlog", "tbslog", "crash", "tombstones",
        "ad_cache", "adcache", "splash_ad", "splashad", "pangle", "bytedance_ad",
        "image_cache", "img_cache", "video_cache", "webview_cache", "http_cache",
        "bugly", "umeng", "tlog", "alog", "anet_log", "miui_log"
    )

    // Individual junk file extensions safe to delete inside mixed folders (e.g. /Download)
    private val residualJunkFileExtensions = setOf(
        "log", "tmp", "temp", "bak", "old", "dmp", "chk",
        "crdownload", "qkdownload", "downloading", "part", "uc!", "aria2"
    )

    private val residualJunkExactNames = setOf("thumbs.db", ".ds_store", "desktop.ini")

    fun isResidualCacheFolderName(folderName: String): Boolean {
        return folderName.lowercase(Locale.ROOT) in residualCacheFolderNames
    }

    fun isResidualJunkFileName(fileName: String): Boolean {
        val lower = fileName.lowercase(Locale.ROOT)
        if (lower in residualJunkExactNames) return true
        val ext = extractExtension(lower)
        return ext in residualJunkFileExtensions
    }

    fun isApkFileName(fileName: String): Boolean {
        return fileName.lowercase(Locale.ROOT).endsWith(".apk")
    }

    // Upper bound for a single video segment chunk (50 MB)
    private const val MAX_SINGLE_CHUNK_BYTES = 50L * 1024L * 1024L

    /**
     * Classifies whether a directory represents a segmented video folder (e.g. Quark M3U8/TS download).
     *
     * @param folderName The name of the folder being evaluated.
     * @param directFiles Direct non-directory files inside this folder.
     * @param hasSiblingM3u8 True if the parent directory has a `.m3u8` file matching this folder's name.
     * @param isQuarkContext True if this folder is inside a known Quark directory or a user-selected folder.
     * @param minChunkThreshold Minimum number of generic/extensionless chunks to classify as a cache group.
     */
    fun classifyDirectory(
        folderName: String,
        directFiles: List<FileEntryInfo>,
        hasSiblingM3u8: Boolean = false,
        isQuarkContext: Boolean = true,
        minChunkThreshold: Int = 8
    ): ClassificationResult? {
        val files = directFiles.filter { !it.isDirectory }
        if (files.isEmpty()) return null

        val totalFiles = files.size
        var m3u8Count = 0
        var tsM4sCount = 0
        var incompleteCount = 0
        var chunkLikeCount = 0
        var protectedCount = 0
        var totalBytes = 0L
        var latestModified = 0L

        val extCounts = linkedMapOf<String, Int>()

        for (file in files) {
            totalBytes += file.sizeBytes.coerceAtLeast(0L)
            if (file.lastModified > latestModified) {
                latestModified = file.lastModified
            }

            val lowerName = file.name.lowercase(Locale.ROOT)
            val ext = extractExtension(lowerName)
            val extLabel = if (ext.isEmpty()) "无后缀" else ".$ext"
            extCounts[extLabel] = (extCounts[extLabel] ?: 0) + 1

            when {
                ext == "m3u8" || lowerName.endsWith(".m3u8.txt") -> {
                    m3u8Count++
                    chunkLikeCount++
                }
                ext in videoSegmentExtensions -> {
                    tsM4sCount++
                    chunkLikeCount++
                }
                ext in incompleteExtensions -> {
                    incompleteCount++
                    chunkLikeCount++
                }
                ext in auxiliaryM3u8Extensions -> {
                    chunkLikeCount++
                }
                ext in genericChunkExtensions && file.sizeBytes <= MAX_SINGLE_CHUNK_BYTES -> {
                    chunkLikeCount++
                }
                ext.isEmpty() && isExtensionlessSegment(file.name, file.sizeBytes) -> {
                    chunkLikeCount++
                }
                ext in protectedUserExtensions -> {
                    protectedCount++
                }
            }
        }

        val hasM3u8 = m3u8Count > 0 || hasSiblingM3u8
        val protectedRatio = protectedCount.toFloat() / totalFiles.toFloat()

        // Safety guard: never classify folders dominated by photos, music, documents, or APKs
        if (!hasM3u8 && (protectedRatio >= 0.30f || protectedCount >= 3)) {
            return null
        }

        val category: MatchCategory? = when {
            // Rule 1: Explicit M3U8 playlist (inside folder or sibling) + at least 2 segment-like files
            hasM3u8 && chunkLikeCount >= 2 -> MatchCategory.M3U8_PACKAGE

            // Rule 2: 5 or more .ts / .m4s files making up >= 60% of the directory
            tsM4sCount >= 5 && (tsM4sCount.toFloat() / totalFiles.toFloat()) >= 0.60f -> MatchCategory.TS_SEGMENTS

            // Rule 3: Quark/custom directory containing many numeric/hash/extensionless chunk files
            isQuarkContext &&
                chunkLikeCount >= minChunkThreshold &&
                (chunkLikeCount.toFloat() / totalFiles.toFloat()) >= 0.75f -> MatchCategory.QUARK_CHUNK_CACHE

            // Rule 4: Incomplete/temporary download fragments
            incompleteCount >= 3 && (incompleteCount.toFloat() / totalFiles.toFloat()) >= 0.70f -> MatchCategory.INCOMPLETE_DOWNLOAD

            else -> null
        }

        if (category == null) return null

        val sortedExtensions = extCounts.entries
            .sortedByDescending { it.value }
            .associate { it.key to it.value }

        val samples = files
            .sortedBy { it.name }
            .take(6)
            .map { it.name }

        return ClassificationResult(
            category = category,
            fileCount = totalFiles,
            totalBytes = totalBytes,
            extensionSummary = sortedExtensions,
            sampleFileNames = samples,
            latestModified = latestModified
        )
    }

    /**
     * Checks if a folder name corresponds to a sibling `.m3u8` file in the same parent directory.
     * Quark often creates `movie.m3u8` alongside `.movie/` or `movie/` or `movie_ts/`.
     */
    fun findMatchingSiblingM3u8Names(folderName: String, parentFileNames: Collection<String>): List<String> {
        val normalizedFolder = normalizeTitleKey(folderName)
        if (normalizedFolder.isEmpty()) return emptyList()

        return parentFileNames.filter { fileName ->
            val lower = fileName.lowercase(Locale.ROOT)
            if (!lower.endsWith(".m3u8") && !lower.endsWith(".m3u8.txt")) return@filter false
            val base = lower
                .removeSuffix(".txt")
                .removeSuffix(".m3u8")
            normalizeTitleKey(base) == normalizedFolder
        }
    }

    /**
     * Produces a clean, human-readable video title from a raw segment folder name.
     */
    fun cleanDisplayName(rawFolderName: String): String {
        val cleaned = rawFolderName
            .removePrefix(".")
            .removeSuffix("_m3u8")
            .removeSuffix(".m3u8")
            .removeSuffix("_ts")
            .trim()
        return cleaned.ifEmpty { rawFolderName }
    }

    private fun normalizeTitleKey(name: String): String {
        return name.lowercase(Locale.ROOT)
            .removePrefix(".")
            .removeSuffix("_m3u8")
            .removeSuffix("_ts")
            .removeSuffix("_cache")
            .trim()
    }

    private fun isExtensionlessSegment(fileName: String, sizeBytes: Long): Boolean {
        if (fileName.startsWith(".nomedia", ignoreCase = true)) return false
        if (sizeBytes <= 0L || sizeBytes > MAX_SINGLE_CHUNK_BYTES) return false
        val stripped = fileName.removePrefix(".")
        return numericChunkRegex.matches(stripped) || hexHashRegex.matches(stripped)
    }

    private fun extractExtension(lowerName: String): String {
        val effectiveName = lowerName.removePrefix(".")
        val lastDot = effectiveName.lastIndexOf('.')
        if (lastDot <= 0 || lastDot == effectiveName.length - 1) return ""
        val ext = effectiveName.substring(lastDot + 1)
        // Ignore overly long "extensions" that are actually dots inside a video title
        return if (ext.length <= 12) ext else ""
    }
}
