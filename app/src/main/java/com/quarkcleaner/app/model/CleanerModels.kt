package com.quarkcleaner.app.model

enum class StorageSource(val label: String) {
    PUBLIC_QUARK("夸克默认目录"),
    CUSTOM_SAF("自定义目录")
}

enum class MatchCategory(val label: String, val description: String) {
    M3U8_PACKAGE("M3U8 分段", "包含 M3U8 索引与多个视频分片文件"),
    TS_SEGMENTS("TS/M4S 碎片", "包含大量 TS 或 M4S 分段视频文件"),
    QUARK_CHUNK_CACHE("夸克分片缓存", "夸克下载目录中的大量数字/无后缀分片文件"),
    INCOMPLETE_DOWNLOAD("未完成碎片", "残留的临时/未完成下载分片文件")
}

enum class SortOrder(val label: String) {
    SIZE_DESC("按体积从大到小"),
    COUNT_DESC("按碎片数从多到少"),
    TIME_DESC("按修改时间最新"),
    NAME_ASC("按名称排序")
}

sealed class FileTarget {
    data class LocalDirectory(
        val directoryPath: String,
        val companionFilePaths: List<String> = emptyList()
    ) : FileTarget()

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
    val isSelected: Boolean = true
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
