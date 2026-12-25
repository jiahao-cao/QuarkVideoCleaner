package com.quarkcleaner.app.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.quarkcleaner.app.data.CustomDirectoryStore
import com.quarkcleaner.app.model.CleanProgress
import com.quarkcleaner.app.model.CleanResult
import com.quarkcleaner.app.model.CustomDirectory
import com.quarkcleaner.app.model.EmptyFolderItem
import com.quarkcleaner.app.model.MatchCategory
import com.quarkcleaner.app.model.ScanMode
import com.quarkcleaner.app.model.ScanProgress
import com.quarkcleaner.app.model.SortOrder
import com.quarkcleaner.app.model.VideoSegmentGroup
import com.quarkcleaner.app.scanner.QuarkVideoScanner
import com.quarkcleaner.app.scanner.VideoCleanerEngine
import com.quarkcleaner.app.util.FormatUtils
import com.quarkcleaner.app.util.StoragePermissionHelper
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class CategoryFilter(val label: String) {
    ALL("全部"),
    VIDEO_SEGMENTS("分段视频"),
    UNINSTALLED("卸载残留"),
    APP_CACHE("缓存/日志"),
    JUNK_FILES("垃圾文件"),
    APK("安装包")
}

data class CleanerUiState(
    val hasPublicStoragePermission: Boolean = false,
    val scanMode: ScanMode = ScanMode.FULL_STORAGE,
    val isScanning: Boolean = false,
    val isCleaning: Boolean = false,
    val hasScannedOnce: Boolean = false,
    val scanProgress: ScanProgress = ScanProgress(),
    val cleanProgress: CleanProgress = CleanProgress(),
    val groups: List<VideoSegmentGroup> = emptyList(),
    val emptyFolders: List<EmptyFolderItem> = emptyList(),
    val customDirectories: List<CustomDirectory> = emptyList(),
    val scannedRoots: List<String> = emptyList(),
    val sortOrder: SortOrder = SortOrder.SIZE_DESC,
    val categoryFilter: CategoryFilter = CategoryFilter.ALL,
    val deleteCompanionM3u8: Boolean = true,
    val minChunkThreshold: Int = 8,
    val inspectingGroup: VideoSegmentGroup? = null,
    val lastCleanResult: CleanResult? = null,
    val snackbarMessage: String? = null
) {
    val filteredGroups: List<VideoSegmentGroup>
        get() {
            val filtered = when (categoryFilter) {
                CategoryFilter.ALL -> groups
                CategoryFilter.VIDEO_SEGMENTS -> groups.filter {
                    it.category == MatchCategory.M3U8_PACKAGE ||
                        it.category == MatchCategory.TS_SEGMENTS ||
                        it.category == MatchCategory.QUARK_CHUNK_CACHE ||
                        it.category == MatchCategory.INCOMPLETE_DOWNLOAD
                }
                CategoryFilter.UNINSTALLED -> groups.filter { it.category == MatchCategory.UNINSTALLED_APP_RESIDUAL }
                CategoryFilter.APP_CACHE -> groups.filter { it.category == MatchCategory.APP_CACHE_RESIDUAL }
                CategoryFilter.JUNK_FILES -> groups.filter { it.category == MatchCategory.JUNK_FILES }
                CategoryFilter.APK -> groups.filter { it.category == MatchCategory.APK_LEFTOVERS }
            }
            return when (sortOrder) {
                SortOrder.SIZE_DESC -> filtered.sortedByDescending { it.totalBytes }
                SortOrder.COUNT_DESC -> filtered.sortedByDescending { it.fileCount }
                SortOrder.TIME_DESC -> filtered.sortedByDescending { it.lastModified }
                SortOrder.NAME_ASC -> filtered.sortedBy { it.displayName.lowercase() }
            }
        }

    val totalReclaimableBytes: Long get() = groups.sumOf { it.totalBytes }
    val totalFragmentFiles: Int get() = groups.sumOf { it.fileCount }

    val selectedGroups: List<VideoSegmentGroup> get() = filteredGroups.filter { it.isSelected }
    val selectedBytes: Long get() = selectedGroups.sumOf { it.totalBytes }
    val selectedFileCount: Int get() = selectedGroups.sumOf { it.fileCount }
}

class CleanerViewModel(application: Application) : AndroidViewModel(application) {

    private val store = CustomDirectoryStore(application)
    private val scanner = QuarkVideoScanner(application)
    private val cleaner = VideoCleanerEngine(application)

    private val _uiState = MutableStateFlow(
        CleanerUiState(
            hasPublicStoragePermission = StoragePermissionHelper.hasPublicStoragePermission(application),
            customDirectories = store.loadCustomDirectories(),
            deleteCompanionM3u8 = store.isDeleteCompanionM3u8Enabled(),
            minChunkThreshold = store.getMinChunkThreshold()
        )
    )
    val uiState: StateFlow<CleanerUiState> = _uiState.asStateFlow()

    private var scanJob: Job? = null

    fun refreshPermissionState() {
        val granted = StoragePermissionHelper.hasPublicStoragePermission(getApplication())
        _uiState.update { it.copy(hasPublicStoragePermission = granted) }
    }

    fun setScanMode(mode: ScanMode) {
        if (_uiState.value.isScanning || _uiState.value.isCleaning) return
        _uiState.update { it.copy(scanMode = mode) }
    }

    fun startScan() {
        val state = _uiState.value
        if (state.isCleaning) return

        val hasPublic = StoragePermissionHelper.hasPublicStoragePermission(getApplication())
        _uiState.update { it.copy(hasPublicStoragePermission = hasPublic) }

        if (!hasPublic && state.customDirectories.isEmpty()) {
            _uiState.update {
                it.copy(snackbarMessage = "请先授予“所有文件访问权限”，或添加一个自定义扫描目录")
            }
            return
        }

        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isScanning = true,
                    scanProgress = ScanProgress(currentLocation = "正在启动 16 路并发扫描..."),
                    lastCleanResult = null
                )
            }

            runCatching {
                scanner.scan(
                    scanMode = _uiState.value.scanMode,
                    includePublicStorage = hasPublic,
                    customDirectories = _uiState.value.customDirectories,
                    minChunkThreshold = _uiState.value.minChunkThreshold,
                    onProgress = { progress ->
                        _uiState.update { it.copy(scanProgress = progress) }
                    }
                )
            }.onSuccess { summary ->
                _uiState.update {
                    it.copy(
                        isScanning = false,
                        hasScannedOnce = true,
                        groups = summary.groups,
                        emptyFolders = summary.emptyFolders,
                        scannedRoots = summary.scannedRoots,
                        categoryFilter = CategoryFilter.ALL,
                        snackbarMessage = if (summary.groups.isEmpty() && summary.emptyFolders.isEmpty()) {
                            "扫描完成，手机非常干净！"
                        } else {
                            "发现 ${summary.groups.size} 组可清理项，共 ${FormatUtils.formatBytes(summary.groups.sumOf { g -> g.totalBytes })}"
                        }
                    )
                }
            }.onFailure { error ->
                _uiState.update {
                    it.copy(
                        isScanning = false,
                        snackbarMessage = "扫描中断：${error.localizedMessage ?: "未知错误"}"
                    )
                }
            }
        }
    }

    fun cancelScan() {
        scanJob?.cancel()
        _uiState.update {
            it.copy(
                isScanning = false,
                snackbarMessage = "已取消扫描"
            )
        }
    }

    fun toggleGroupSelection(groupId: String) {
        _uiState.update { state ->
            state.copy(
                groups = state.groups.map { group ->
                    if (group.id == groupId) group.copy(isSelected = !group.isSelected) else group
                }
            )
        }
    }

    fun setAllFilteredSelected(selected: Boolean) {
        _uiState.update { state ->
            val visibleIds = state.filteredGroups.map { it.id }.toSet()
            state.copy(
                groups = state.groups.map { group ->
                    if (group.id in visibleIds) group.copy(isSelected = selected) else group
                }
            )
        }
    }

    fun setSortOrder(order: SortOrder) {
        _uiState.update { it.copy(sortOrder = order) }
    }

    fun setCategoryFilter(filter: CategoryFilter) {
        _uiState.update { it.copy(categoryFilter = filter) }
    }

    fun openGroupDetails(group: VideoSegmentGroup) {
        _uiState.update { it.copy(inspectingGroup = group) }
    }

    fun closeGroupDetails() {
        _uiState.update { it.copy(inspectingGroup = null) }
    }

    fun cleanSelectedGroups() {
        val targets = _uiState.value.selectedGroups
        if (targets.isEmpty()) return
        cleanTargets(targets)
    }

    fun cleanSingleGroup(group: VideoSegmentGroup) {
        _uiState.update { it.copy(inspectingGroup = null) }
        cleanTargets(listOf(group))
    }

    private fun cleanTargets(targets: List<VideoSegmentGroup>) {
        if (_uiState.value.isCleaning) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isCleaning = true,
                    cleanProgress = CleanProgress(
                        totalFiles = targets.sumOf { g -> g.fileCount },
                        currentGroupName = "正在启动 16 路并发清理..."
                    )
                )
            }

            val result = cleaner.cleanGroups(
                groups = targets,
                deleteCompanionM3u8 = _uiState.value.deleteCompanionM3u8,
                onProgress = { progress ->
                    _uiState.update { it.copy(cleanProgress = progress) }
                }
            )

            val targetIds = targets.map { it.id }.toSet()
            _uiState.update { state ->
                state.copy(
                    isCleaning = false,
                    groups = state.groups.filterNot { it.id in targetIds },
                    lastCleanResult = result,
                    snackbarMessage = "已清理 ${result.deletedFiles} 个文件，释放 ${FormatUtils.formatBytes(result.freedBytes)}"
                )
            }
        }
    }

    fun cleanEmptyFolders() {
        val items = _uiState.value.emptyFolders
        if (items.isEmpty() || _uiState.value.isCleaning) return
        viewModelScope.launch {
            val removed = cleaner.cleanEmptyFolders(items)
            _uiState.update {
                it.copy(
                    emptyFolders = emptyList(),
                    snackbarMessage = "已清理 $removed 个空目录"
                )
            }
        }
    }

    fun addCustomDirectory(uri: Uri) {
        val added = store.addCustomDirectory(uri)
        _uiState.update {
            it.copy(
                customDirectories = store.loadCustomDirectories(),
                snackbarMessage = "已添加目录：${added.displayName}"
            )
        }
    }

    fun removeCustomDirectory(uriString: String) {
        store.removeCustomDirectory(uriString)
        _uiState.update {
            it.copy(
                customDirectories = store.loadCustomDirectories(),
                snackbarMessage = "已移除自定义目录"
            )
        }
    }

    fun setDeleteCompanionM3u8(enabled: Boolean) {
        store.setDeleteCompanionM3u8Enabled(enabled)
        _uiState.update { it.copy(deleteCompanionM3u8 = enabled) }
    }

    fun setMinChunkThreshold(value: Int) {
        store.setMinChunkThreshold(value)
        _uiState.update { it.copy(minChunkThreshold = value) }
    }

    fun dismissCleanResult() {
        _uiState.update { it.copy(lastCleanResult = null) }
    }

    fun clearSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }
}
