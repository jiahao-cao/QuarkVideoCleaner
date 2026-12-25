package com.quarkcleaner.app.model

enum class ScanMode(val label: String, val subtitle: String) {
    QUARK_ONLY("夸克专清", "极速扫描夸克常见目录与自定义目录"),
    FULL_STORAGE("全盘扫描", "扫描整个手机内部存储，清理分段视频、缓存日志、临时文件与残留安装包")
}

enum class StorageSource(val label: String) {
    PUBLIC_QUARK("夸克默认目录"),
    FULL_DEVICE("全盘存储"),
    CUSTOM_SAF("自定义目录")
}

enum class MatchCategory(val label: String, val description: String, val defaultSelected: Boolean = true) {
    M3U8_PACKAGE("M3U8 分段", "包含 M3U8 索引与多个视频分片文件", true),
    TS_SEGMENTS("TS/M4S 碎片", "包含大量 TS 或 M4S 分段视频文件", true),
    QUARK_CHUNK_CACHE("视频分片缓存", "下载目录中的大量数字/无后缀分片文件", true),
    INCOMPLETE_DOWNLOAD("未完成碎片", "残留的临时/未完成下载分片文件", true),
    APP_CACHE_RESIDUAL("缓存/日志目录", "应用残留的 cache、temp、log、广告缓存等目录", true),
    UNINSTALLED_APP_RESIDUAL("卸载残留", "已卸载软件遗留在 Android/data、obb 或 media 中的残留目录", true),
    JUNK_FILES("残留垃圾文件", "混合目录中残留的 .log / .tmp / .bak 等垃圾文件（仅删垃圾，不碰正常文件）", true),
    APK_LEFTOVERS("残留安装包", "下载或聊天目录中残留的 .apk 安装包（默认不勾选，按需清理）", false)
}

enum class SortOrder(val label: String) {
    SIZE_DESC("按体积从大到小"),
    COUNT_DESC("按文件数从多到少"),
    TIME_DESC("按修改时间最新"),
    NAME_ASC("按名称排序")
}

sealed class FileTarget {
    /** Deletes the entire directory and optional companion files (e.g. sibling .m3u8). */
    data class LocalDirectory(
        val directoryPath: String,
        val companionFilePaths: List<String> = emptyList()
    ) : FileTarget()

    /** Deletes ONLY the specific matched residual files inside a shared directory (never deletes the directory). */
    data class LocalFileList(
        val parentDirectoryPath: String,
        val filePaths: List<String>
    ) : FileTarget()

    /** Deletes a SAF directory (one-shot folder delete with parallel fallback). */
    data class SafDirectory(
        val treeUri: String,
        val documentId: String,
        val isTreeRoot: Boolean = false,
        val companionFileUris: List<String> = emptyList()
    ) : FileTarget()
}

data class VideoSegmentGroup(
    val id: String,
    val displayName: String,
    val rawFolderName: String,
    val displayPath: String,
    val source: StorageSource,
    val category: MatchCategory,
    val fileCount: Int,
    val totalBytes: Long,
    val lastModified: Long,
    val extensionSummary: Map<String, Int>,
    val sampleFileNames: List<String>,
    val target: FileTarget,
    val isSelected: Boolean = category.defaultSelected
)

sealed class EmptyFolderTarget {
    data class LocalPath(val path: String) : EmptyFolderTarget()
    data class SafDocument(val treeUri: String, val documentId: String) : EmptyFolderTarget()
}

data class EmptyFolderItem(
    val id: String,
    val displayName: String,
    val displayPath: String,
    val source: StorageSource,
    val target: EmptyFolderTarget
)

data class CustomDirectory(
    val uriString: String,
    val displayName: String,
    val addedAt: Long
)

data class ScanProgress(
    val scannedDirectories: Int = 0,
    val currentLocation: String = "",
    val foundGroups: Int = 0,
    val foundBytes: Long = 0L
)

data class ScanSummary(
    val groups: List<VideoSegmentGroup>,
    val emptyFolders: List<EmptyFolderItem>,
    val scannedDirectories: Int,
    val scannedRoots: List<String>
)

data class CleanProgress(
    val deletedFiles: Int = 0,
    val totalFiles: Int = 0,
    val freedBytes: Long = 0L,
    val currentGroupName: String = ""
)

data class CleanResult(
    val deletedGroups: Int,
    val deletedFiles: Int,
    val freedBytes: Long,
    val failedGroups: Int
)
