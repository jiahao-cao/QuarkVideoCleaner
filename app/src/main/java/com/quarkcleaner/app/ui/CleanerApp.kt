package com.quarkcleaner.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderDelete
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.quarkcleaner.app.model.CustomDirectory
import com.quarkcleaner.app.model.MatchCategory
import com.quarkcleaner.app.model.ScanMode
import com.quarkcleaner.app.model.SortOrder
import com.quarkcleaner.app.model.VideoSegmentGroup
import com.quarkcleaner.app.scanner.QuarkVideoScanner
import com.quarkcleaner.app.util.FormatUtils

private enum class CleanerTab(val label: String) {
    CLEAN("清理"),
    DIRECTORIES("目录"),
    SETTINGS("设置")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CleanerApp(
    viewModel: CleanerViewModel,
    onRequestStoragePermission: () -> Unit,
    onPickCustomDirectory: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var selectedTab by remember { mutableIntStateOf(0) }
    var showCleanConfirmDialog by remember { mutableStateOf(false) }

    LaunchedEffect(state.snackbarMessage) {
        val message = state.snackbarMessage
        if (message != null) {
            snackbarHostState.showSnackbar(message)
            viewModel.clearSnackbar()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "夸克碎片清理",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "分段视频聚合识别 · 安全释放空间",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    if (selectedTab == 0 && !state.isScanning && !state.isCleaning) {
                        IconButton(onClick = { viewModel.startScan() }) {
                            Icon(Icons.Default.Refresh, contentDescription = "重新扫描")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            Column {
                // Sticky batch clean bar on Clean tab when items are selected
                AnimatedVisibility(
                    visible = selectedTab == 0 && state.selectedGroups.isNotEmpty() && !state.isScanning && !state.isCleaning
                ) {
                    Surface(
                        tonalElevation = 6.dp,
                        shadowElevation = 8.dp,
                        color = MaterialTheme.colorScheme.surface
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "已选 ${state.selectedGroups.size} 组 · ${FormatUtils.formatBytes(state.selectedBytes)}",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "共 ${state.selectedFileCount} 个碎片文件",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Button(
                                onClick = { showCleanConfirmDialog = true },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error
                                )
                            ) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("一键清理")
                            }
                        }
                    }
                }

                NavigationBar {
                    CleanerTab.entries.forEachIndexed { index, tab ->
                        val icon = when (tab) {
                            CleanerTab.CLEAN -> Icons.Default.CleaningServices
                            CleanerTab.DIRECTORIES -> Icons.Default.FolderOpen
                            CleanerTab.SETTINGS -> Icons.Default.Settings
                        }
                        NavigationBarItem(
                            selected = selectedTab == index,
                            onClick = { selectedTab = index },
                            icon = { Icon(icon, contentDescription = tab.label) },
                            label = { Text(tab.label) }
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (CleanerTab.entries[selectedTab]) {
                CleanerTab.CLEAN -> CleanTabContent(
                    state = state,
                    onRequestStoragePermission = onRequestStoragePermission,
                    onPickCustomDirectory = onPickCustomDirectory,
                    onChangeScanMode = { viewModel.setScanMode(it) },
                    onStartScan = { viewModel.startScan() },
                    onCancelScan = { viewModel.cancelScan() },
                    onToggleSelect = { viewModel.toggleGroupSelection(it) },
                    onSelectAll = { viewModel.setAllFilteredSelected(it) },
                    onChangeSort = { viewModel.setSortOrder(it) },
                    onChangeCategoryFilter = { viewModel.setCategoryFilter(it) },
                    onOpenDetails = { viewModel.openGroupDetails(it) },
                    onCleanEmptyFolders = { viewModel.cleanEmptyFolders() }
                )

                CleanerTab.DIRECTORIES -> DirectoriesTabContent(
                    state = state,
                    onRequestStoragePermission = onRequestStoragePermission,
                    onPickCustomDirectory = onPickCustomDirectory,
                    onRemoveCustomDirectory = { viewModel.removeCustomDirectory(it) }
                )

                CleanerTab.SETTINGS -> SettingsTabContent(
                    state = state,
                    onToggleDeleteM3u8 = { viewModel.setDeleteCompanionM3u8(it) },
                    onChangeMinChunkThreshold = { viewModel.setMinChunkThreshold(it) }
                )
            }
        }
    }

    // Group detail bottom sheet
    val inspecting = state.inspectingGroup
    if (inspecting != null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { viewModel.closeGroupDetails() },
            sheetState = sheetState
        ) {
            VideoGroupDetailSheet(
                group = inspecting,
                onDeleteSingle = { viewModel.cleanSingleGroup(inspecting) },
                onClose = { viewModel.closeGroupDetails() }
            )
        }
    }

    // Batch deletion confirmation dialog
    if (showCleanConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showCleanConfirmDialog = false },
            icon = {
                Icon(
                    Icons.Default.WarningAmber,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = { Text("确认清理所选分段视频？") },
            text = {
                Text(
                    "即将永久删除 ${state.selectedGroups.size} 组分段视频（共 ${state.selectedFileCount} 个碎片文件），" +
                        "预计释放 ${FormatUtils.formatBytes(state.selectedBytes)} 空间。删除后无法恢复。"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showCleanConfirmDialog = false
                        viewModel.cleanSelectedGroups()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("确认删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCleanConfirmDialog = false }) {
                    Text("取消")
                }
            }
        )
    }

    // Live deletion progress dialog
    if (state.isCleaning) {
        val progress = state.cleanProgress
        val fraction = if (progress.totalFiles > 0) {
            (progress.deletedFiles.toFloat() / progress.totalFiles.toFloat()).coerceIn(0f, 1f)
        } else 0f

        AlertDialog(
            onDismissRequest = {},
            title = { Text("正在清理碎片文件...") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = progress.currentGroupName,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = "已删除 ${progress.deletedFiles} / ${progress.totalFiles} 个文件 · 已释放 ${FormatUtils.formatBytes(progress.freedBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {}
        )
    }

    // Clean finished result dialog
    val cleanResult = state.lastCleanResult
    if (cleanResult != null) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissCleanResult() },
            icon = {
                Icon(
                    Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            title = { Text("清理完成") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("成功清理：${cleanResult.deletedGroups} 组分段视频")
                    Text("删除碎片：${cleanResult.deletedFiles} 个小文件")
                    Text(
                        text = "释放空间：${FormatUtils.formatBytes(cleanResult.freedBytes)}",
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (cleanResult.failedGroups > 0) {
                        Text(
                            text = "另有 ${cleanResult.failedGroups} 组因系统权限限制未能完全删除。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = { viewModel.dismissCleanResult() }) {
                    Text("知道了")
                }
            }
        )
    }
}

@Composable
private fun CleanTabContent(
    state: CleanerUiState,
    onRequestStoragePermission: () -> Unit,
    onPickCustomDirectory: () -> Unit,
    onChangeScanMode: (ScanMode) -> Unit,
    onStartScan: () -> Unit,
    onCancelScan: () -> Unit,
    onToggleSelect: (String) -> Unit,
    onSelectAll: (Boolean) -> Unit,
    onChangeSort: (SortOrder) -> Unit,
    onChangeCategoryFilter: (CategoryFilter) -> Unit,
    onOpenDetails: (VideoSegmentGroup) -> Unit,
    onCleanEmptyFolders: () -> Unit
) {
    var sortMenuExpanded by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Permission Banner if All Files Access is not granted
        if (!state.hasPublicStoragePermission) {
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer
                    ),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.Security,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "建议开启“所有文件访问权限”",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                        Text(
                            text = "开启后可自动扫描 /Quark/Download、QuarkDownloads 等常见夸克目录；也可以直接手动选择文件夹进行扫描。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onRequestStoragePermission) {
                                Text("去授权")
                            }
                            OutlinedButton(onClick = onPickCustomDirectory) {
                                Text("手动选文件夹")
                            }
                        }
                    }
                }
            }
        }

        // Hero Summary / Scan Card
        item {
            ElevatedCard(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.elevatedCardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (state.isScanning) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "正在扫描分段视频...",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            TextButton(onClick = onCancelScan) {
                                Text("停止")
                            }
                        }
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            text = "已扫描 ${state.scanProgress.scannedDirectories} 个目录 · 发现 ${state.scanProgress.foundGroups} 组 (${FormatUtils.formatBytes(state.scanProgress.foundBytes)})",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Text(
                            text = state.scanProgress.currentLocation,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f)
                        )
                    } else {
                        Text(
                            text = if (state.hasScannedOnce) "可释放空间" else state.scanMode.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                        )
                        Text(
                            text = FormatUtils.formatBytes(state.totalReclaimableBytes),
                            style = MaterialTheme.typography.displaySmall,
                            fontWeight = FontWeight.ExtraBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Text(
                            text = if (state.hasScannedOnce) {
                                "发现 ${state.groups.size} 组可清理项 · 共 ${state.totalFragmentFiles} 个文件"
                            } else {
                                state.scanMode.subtitle
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ScanMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = state.scanMode == mode,
                                    onClick = { onChangeScanMode(mode) },
                                    label = { Text(mode.label) }
                                )
                            }
                        }
                        Button(
                            onClick = onStartScan,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Default.Search, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (state.hasScannedOnce) "重新${state.scanMode.label}" else "开始${state.scanMode.label}"
                            )
                        }
                    }
                }
            }
        }

        // Empty Folders Quick-Clean Card
        if (state.emptyFolders.isNotEmpty() && !state.isScanning) {
            item {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Default.FolderDelete,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = "发现 ${state.emptyFolders.size} 个残留空文件夹",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                Text(
                                    text = "来自夸克及自定义扫描目录",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                                )
                            }
                        }
                        FilledTonalButton(onClick = onCleanEmptyFolders) {
                            Text("一键清理")
                        }
                    }
                }
            }
        }

        // Filter, Sort, Select-All Row
        if (state.groups.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(CategoryFilter.entries) { filter ->
                            val label = if (filter == CategoryFilter.ALL) {
                                "${filter.label} (${state.groups.size})"
                            } else {
                                filter.label
                            }
                            FilterChip(
                                selected = state.categoryFilter == filter,
                                onClick = { onChangeCategoryFilter(filter) },
                                label = { Text(label) }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val allSelected = state.filteredGroups.isNotEmpty() &&
                            state.filteredGroups.all { it.isSelected }
                        TextButton(onClick = { onSelectAll(!allSelected) }) {
                            Text(if (allSelected) "取消全选" else "全选当前列表")
                        }

                        Box {
                            TextButton(onClick = { sortMenuExpanded = true }) {
                                Icon(
                                    Icons.Default.Sort,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(state.sortOrder.label)
                            }
                            DropdownMenu(
                                expanded = sortMenuExpanded,
                                onDismissRequest = { sortMenuExpanded = false }
                            ) {
                                SortOrder.entries.forEach { order ->
                                    DropdownMenuItem(
                                        text = { Text(order.label) },
                                        onClick = {
                                            sortMenuExpanded = false
                                            onChangeSort(order)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Segmented Video Group List
            items(state.filteredGroups, key = { it.id }) { group ->
                VideoSegmentGroupCard(
                    group = group,
                    onToggleSelect = { onToggleSelect(group.id) },
                    onClickCard = { onOpenDetails(group) }
                )
            }
        } else if (state.hasScannedOnce && !state.isScanning) {
            item {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Default.CheckCircle,
                            contentDescription = null,
                            modifier = Modifier.size(44.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "非常干净，没有发现分段视频碎片",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "如果你的夸克视频保存在其他路径（或 Android/data 私有目录），可以点击下方手动选择目录扫描。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(4.dp))
                        OutlinedButton(onClick = onPickCustomDirectory) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("添加自定义目录")
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun VideoSegmentGroupCard(
    group: VideoSegmentGroup,
    onToggleSelect: () -> Unit,
    onClickCard: () -> Unit
) {
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClickCard),
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(
                checked = group.isSelected,
                onCheckedChange = { onToggleSelect() }
            )
            Spacer(Modifier.width(6.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = group.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = FormatUtils.formatBytes(group.totalBytes),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.ExtraBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CategoryBadge(group.category)
                    Text(
                        text = "${group.fileCount} 个碎片文件",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                Text(
                    text = group.displayPath,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Text(
                    text = "更新于 ${FormatUtils.formatDateTime(group.lastModified)} · 点击查看碎片详情",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                )
            }
        }
    }
}

@Composable
private fun CategoryBadge(category: MatchCategory) {
    val bgColor = when (category) {
        MatchCategory.M3U8_PACKAGE -> MaterialTheme.colorScheme.primaryContainer
        MatchCategory.TS_SEGMENTS -> MaterialTheme.colorScheme.secondaryContainer
        MatchCategory.QUARK_CHUNK_CACHE -> MaterialTheme.colorScheme.tertiaryContainer
        MatchCategory.INCOMPLETE_DOWNLOAD -> MaterialTheme.colorScheme.errorContainer
        MatchCategory.APP_CACHE_RESIDUAL -> MaterialTheme.colorScheme.secondaryContainer
        MatchCategory.UNINSTALLED_APP_RESIDUAL -> MaterialTheme.colorScheme.errorContainer
        MatchCategory.JUNK_FILES -> MaterialTheme.colorScheme.surfaceVariant
        MatchCategory.APK_LEFTOVERS -> MaterialTheme.colorScheme.tertiaryContainer
    }
    val textColor = when (category) {
        MatchCategory.M3U8_PACKAGE -> MaterialTheme.colorScheme.onPrimaryContainer
        MatchCategory.TS_SEGMENTS -> MaterialTheme.colorScheme.onSecondaryContainer
        MatchCategory.QUARK_CHUNK_CACHE -> MaterialTheme.colorScheme.onTertiaryContainer
        MatchCategory.INCOMPLETE_DOWNLOAD -> MaterialTheme.colorScheme.onErrorContainer
        MatchCategory.APP_CACHE_RESIDUAL -> MaterialTheme.colorScheme.onSecondaryContainer
        MatchCategory.UNINSTALLED_APP_RESIDUAL -> MaterialTheme.colorScheme.onErrorContainer
        MatchCategory.JUNK_FILES -> MaterialTheme.colorScheme.onSurfaceVariant
        MatchCategory.APK_LEFTOVERS -> MaterialTheme.colorScheme.onTertiaryContainer
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bgColor)
            .padding(horizontal = 8.dp, vertical = 2.dp)
    ) {
        Text(
            text = category.label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = textColor
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VideoGroupDetailSheet(
    group: VideoSegmentGroup,
    onDeleteSingle: () -> Unit,
    onClose: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Default.VideoFile,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp)
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = group.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${group.category.label} · ${group.source.label}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        HorizontalDivider()

        DetailRow("占用空间", FormatUtils.formatBytes(group.totalBytes))
        DetailRow("碎片数量", "${group.fileCount} 个文件")
        DetailRow("原始目录名", group.rawFolderName)
        DetailRow("所在路径", group.displayPath)
        DetailRow("修改时间", FormatUtils.formatDateTime(group.lastModified))

        Text(
            text = "文件类型分布",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            group.extensionSummary.forEach { (ext, count) ->
                AssistChip(
                    onClick = {},
                    label = { Text("$ext × $count") }
                )
            }
        }

        if (group.sampleFileNames.isNotEmpty()) {
            Text(
                text = "部分碎片文件名示例",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    group.sampleFileNames.forEach { name ->
                        Text(
                            text = "• $name",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedButton(
                onClick = onClose,
                modifier = Modifier.weight(1f)
            ) {
                Text("关闭")
            }
            Button(
                onClick = onDeleteSingle,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
            ) {
                Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("删除此组")
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun DirectoriesTabContent(
    state: CleanerUiState,
    onRequestStoragePermission: () -> Unit,
    onPickCustomDirectory: () -> Unit,
    onRemoveCustomDirectory: (String) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "手动授权目录 (SAF)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                FilledTonalButton(onClick = onPickCustomDirectory) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("添加目录")
                }
            }
        }

        if (state.customDirectories.isEmpty()) {
            item {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "暂未添加自定义目录",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "如果夸克把分段视频下载到了非默认路径（例如自定义下载目录或外部文件夹），可点击右上角“添加目录”授权扫描。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            items(state.customDirectories, key = { it.uriString }) { dir: CustomDirectory ->
                ElevatedCard(shape = RoundedCornerShape(14.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Folder,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = dir.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "添加于 ${FormatUtils.formatDateTime(dir.addedAt)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { onRemoveCustomDirectory(dir.uriString) }) {
                            Icon(
                                Icons.Default.DeleteOutline,
                                contentDescription = "移除目录",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "内置夸克常见扫描路径",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                if (!state.hasPublicStoragePermission) {
                    TextButton(onClick = onRequestStoragePermission) {
                        Text("去开启权限")
                    }
                }
            }
        }

        item {
            Card(shape = RoundedCornerShape(14.dp)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    QuarkVideoScanner.DEFAULT_QUARK_RELATIVE_PATHS.forEach { path ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.FolderOpen,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "/$path",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsTabContent(
    state: CleanerUiState,
    onToggleDeleteM3u8: (Boolean) -> Unit,
    onChangeMinChunkThreshold: (Int) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(shape = RoundedCornerShape(16.dp)) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "同步删除同名 .m3u8 索引文件",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "清理分段视频文件夹时，自动删除上级目录中对应的 .m3u8 播放列表文件",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(
                            checked = state.deleteCompanionM3u8,
                            onCheckedChange = onToggleDeleteM3u8
                        )
                    }
                }
            }
        }

        item {
            Card(shape = RoundedCornerShape(16.dp)) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "无后缀分片识别阈值：${state.minChunkThreshold} 个文件起",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "当夸克下载目录中的某个文件夹包含超过该数量的数字/哈希无后缀小文件时，聚合识别为一个分段视频。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Slider(
                        value = state.minChunkThreshold.toFloat(),
                        onValueChange = { onChangeMinChunkThreshold(it.toInt()) },
                        valueRange = 3f..30f,
                        steps = 26
                    )
                }
            }
        }

        item {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                )
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "防误删安全保护机制",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = "• 只聚合识别分段视频特征目录（M3U8、TS/M4S、连续数字/哈希分片、未完成下载缓存）。\n" +
                            "• 自动保护相册图片、音乐、文档、压缩包、安装包以及正常的单个 MP4 视频文件，不会被当作垃圾误删。\n" +
                            "• 清理前支持点击卡片查看每个分组的碎片后缀统计与文件名示例。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
