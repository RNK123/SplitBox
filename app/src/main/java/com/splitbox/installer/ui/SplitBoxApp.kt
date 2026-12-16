package com.splitbox.installer.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.splitbox.installer.BuildConfig
import com.splitbox.installer.R
import com.splitbox.installer.model.BundleFormat
import com.splitbox.installer.model.DiscoveredFile
import com.splitbox.installer.model.UpdateUiState
import com.splitbox.installer.ui.components.DeleteBatchFilesDialog
import com.splitbox.installer.ui.components.DeleteSingleFileDialog
import com.splitbox.installer.ui.components.DiscoveredFileRow
import com.splitbox.installer.ui.components.FormatBadge
import com.splitbox.installer.ui.components.HistoryTab
import com.splitbox.installer.ui.components.InstallSheet
import com.splitbox.installer.ui.components.RenameFileDialog
import com.splitbox.installer.ui.components.SelectionActionBar
import com.splitbox.installer.ui.components.UpdateAvailableBanner
import com.splitbox.installer.ui.components.UpdateSheet

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SplitBoxApp(
    viewModel: MainViewModel,
    onRequestLegacyStoragePermission: () -> Unit = {}
) {
    val context = LocalContext.current
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val snackbarHostState = remember { SnackbarHostState() }

    val installState by viewModel.installState.collectAsState()
    val canInstall by viewModel.canInstallPackages.collectAsState()
    val hasStorage by viewModel.hasStorageAccess.collectAsState()
    val allFiles by viewModel.discoveredFiles.collectAsState()
    val filteredFiles by viewModel.filteredFiles.collectAsState()
    val formatCounts by viewModel.formatCounts.collectAsState()
    val isScanning by viewModel.isScanning.collectAsState()
    val selectedFilter by viewModel.selectedFilter.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val history by viewModel.history.collectAsState()
    val updateState by viewModel.updateState.collectAsState()
    val showUpdateSheet by viewModel.showUpdateSheet.collectAsState()
    val selectedPaths by viewModel.selectedPaths.collectAsState()
    val isSelectionMode by viewModel.isSelectionMode.collectAsState()
    val snackbarMessage by viewModel.snackbarMessage.collectAsState()
    val sourceFileDeleted by viewModel.sourceFileDeleted.collectAsState()

    var pendingSingleDelete by remember { mutableStateOf<DiscoveredFile?>(null) }
    var pendingRename by remember { mutableStateOf<DiscoveredFile?>(null) }
    var showBatchDeleteDialog by remember { mutableStateOf(false) }

    LaunchedEffect(snackbarMessage) {
        val msg = snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.consumeSnackbar()
    }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.openPackageUri(uri)
        }
    }

    val hasUpdateBadge = updateState is UpdateUiState.Available || updateState is UpdateUiState.ReadyToInstall
    val selectedTotalBytes = remember(allFiles, selectedPaths) {
        if (selectedPaths.isEmpty()) 0L
        else allFiles.sumOf { if (it.path in selectedPaths) it.sizeBytes else 0L }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "SplitBox",
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                        val abi = viewModel.deviceProfile.supportedAbis.firstOrNull() ?: "arm64"
                        Text(
                            text = "v${BuildConfig.VERSION_NAME} · $abi · Android ${viewModel.deviceProfile.androidRelease}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.openUpdateSheet() }) {
                        BadgedBox(
                            badge = {
                                if (hasUpdateBadge) {
                                    Badge()
                                }
                            }
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_system_update),
                                contentDescription = "Mises à jour"
                            )
                        }
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(painterResource(R.drawable.ic_install_mobile), contentDescription = null) },
                    label = { Text("Installer") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(painterResource(R.drawable.ic_history), contentDescription = null) },
                    label = { Text("Historique") }
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (selectedTab == 0) {
                InstallerTab(
                    canInstall = canInstall,
                    hasStorage = hasStorage,
                    isScanning = isScanning,
                    totalFilesCount = allFiles.size,
                    filteredFiles = filteredFiles,
                    formatCounts = formatCounts,
                    selectedFilter = selectedFilter,
                    searchQuery = searchQuery,
                    updateState = updateState,
                    isSelectionMode = isSelectionMode,
                    selectedPaths = selectedPaths,
                    selectedTotalBytes = selectedTotalBytes,
                    onPickFile = { filePicker.launch(arrayOf("*/*")) },
                    onGrantInstall = {
                        val intent = Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${context.packageName}")
                        )
                        context.startActivity(intent)
                    },
                    onGrantStorage = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            val intent = Intent(
                                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            )
                            context.startActivity(intent)
                        } else {
                            onRequestLegacyStoragePermission()
                        }
                    },
                    onRefreshScan = { viewModel.scanStorage() },
                    onSelectFilter = { viewModel.setFilter(it) },
                    onSearchQueryChange = { viewModel.setSearchQuery(it) },
                    onOpenFile = { viewModel.openPackageUri(Uri.parse(it.uriString)) },
                    onOpenUpdateSheet = { viewModel.openUpdateSheet() },
                    onDismissUpdate = { viewModel.dismissUpdate(it) },
                    onRequestRenameSingle = { pendingRename = it },
                    onRequestRenameSelected = {
                        val targetPath = selectedPaths.singleOrNull()
                        if (targetPath != null) {
                            pendingRename = allFiles.firstOrNull { it.path == targetPath }
                        }
                    },
                    onRequestDeleteSingle = { pendingSingleDelete = it },
                    onToggleSelectionMode = { viewModel.toggleSelectionMode() },
                    onToggleFileSelection = { viewModel.toggleFileSelection(it) },
                    onSelectAllVisible = { viewModel.selectAllVisible() },
                    onClearSelection = { viewModel.clearSelection() },
                    onRequestBatchDelete = { showBatchDeleteDialog = true }
                )
            } else {
                HistoryTab(
                    history = history,
                    onClear = { viewModel.clearHistory() },
                    onReinstall = { uriStr -> viewModel.openPackageUri(Uri.parse(uriStr)) },
                    onOpenPackage = { pkgName ->
                        context.packageManager.getLaunchIntentForPackage(pkgName)?.let {
                            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            context.startActivity(it)
                        }
                    }
                )
            }
        }
    }

    pendingRename?.let { fileToRename ->
        RenameFileDialog(
            file = fileToRename,
            onConfirm = { newBaseName ->
                pendingRename = null
                viewModel.renameDiscoveredFile(fileToRename, newBaseName)
            },
            onDismiss = { pendingRename = null }
        )
    }

    pendingSingleDelete?.let { fileToDelete ->
        DeleteSingleFileDialog(
            file = fileToDelete,
            onConfirm = {
                pendingSingleDelete = null
                viewModel.deleteDiscoveredFile(fileToDelete)
            },
            onDismiss = { pendingSingleDelete = null }
        )
    }

    if (showBatchDeleteDialog && selectedPaths.isNotEmpty()) {
        DeleteBatchFilesDialog(
            count = selectedPaths.size,
            totalBytes = selectedTotalBytes,
            onConfirm = {
                showBatchDeleteDialog = false
                viewModel.deleteSelectedFiles()
            },
            onDismiss = { showBatchDeleteDialog = false }
        )
    }

    UpdateSheet(
        visible = showUpdateSheet,
        state = updateState,
        onCheckAgain = { viewModel.checkForUpdates(manual = true) },
        onStartDownload = { viewModel.startUpdateDownload() },
        onCancelDownload = { viewModel.cancelUpdateDownload() },
        onInstallNow = { viewModel.installDownloadedUpdate() },
        onDismissVersion = { viewModel.dismissUpdate(it) },
        onClose = { viewModel.closeUpdateSheet() }
    )

    InstallSheet(
        state = installState,
        sourceFileDeleted = sourceFileDeleted,
        onToggleSplit = { viewModel.toggleSplit(it) },
        onSelectAuto = { viewModel.selectAutoSplits() },
        onSelectAll = { viewModel.selectAllSplits() },
        onInstall = { viewModel.startInstall() },
        onDeleteSourceFile = { viewModel.deleteInstalledPackageFile(it) },
        onDismiss = { viewModel.dismissSheet() }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InstallerTab(
    canInstall: Boolean,
    hasStorage: Boolean,
    isScanning: Boolean,
    totalFilesCount: Int,
    filteredFiles: List<DiscoveredFile>,
    formatCounts: Map<BundleFormat, Int>,
    selectedFilter: BundleFormat?,
    searchQuery: String,
    updateState: UpdateUiState,
    isSelectionMode: Boolean,
    selectedPaths: Set<String>,
    selectedTotalBytes: Long,
    onPickFile: () -> Unit,
    onGrantInstall: () -> Unit,
    onGrantStorage: () -> Unit,
    onRefreshScan: () -> Unit,
    onSelectFilter: (BundleFormat?) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onOpenFile: (DiscoveredFile) -> Unit,
    onOpenUpdateSheet: () -> Unit,
    onDismissUpdate: (String) -> Unit,
    onRequestRenameSingle: (DiscoveredFile) -> Unit,
    onRequestRenameSelected: () -> Unit,
    onRequestDeleteSingle: (DiscoveredFile) -> Unit,
    onToggleSelectionMode: () -> Unit,
    onToggleFileSelection: (String) -> Unit,
    onSelectAllVisible: () -> Unit,
    onClearSelection: () -> Unit,
    onRequestBatchDelete: () -> Unit
) {
    PullToRefreshBox(
        isRefreshing = isScanning && hasStorage,
        onRefresh = { if (hasStorage) onRefreshScan() },
        modifier = Modifier.fillMaxSize()
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (updateState is UpdateUiState.Available) {
                item(key = "update_banner", contentType = "update_banner") {
                    UpdateAvailableBanner(
                        info = updateState.info,
                        onUpdateClick = onOpenUpdateSheet,
                        onDismissClick = { onDismissUpdate(updateState.info.versionName) }
                    )
                }
            }

            if (!canInstall) {
                item(key = "perm_install", contentType = "permission_card") {
                    ElevatedCard(
                        colors = CardDefaults.elevatedCardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                painterResource(R.drawable.ic_security),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Autorisation requise",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                                Text(
                                    text = "Autorisez SplitBox à installer des applications.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                            FilledTonalButton(onClick = onGrantInstall) {
                                Text("Autoriser")
                            }
                        }
                    }
                }
            }

            item(key = "picker_card", contentType = "picker_card") {
                ElevatedCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = "Installer un package",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Sélectionnez un fichier APK, XAPK, APKM, APKS ou ZIP. SplitBox choisit automatiquement les modules adaptés à votre appareil.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FormatBadge(BundleFormat.APK)
                            FormatBadge(BundleFormat.XAPK)
                            FormatBadge(BundleFormat.APKM)
                            FormatBadge(BundleFormat.APKS)
                            FormatBadge(BundleFormat.ZIP)
                        }
                        Button(
                            onClick = onPickFile,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(painterResource(R.drawable.ic_folder_open), contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Choisir un fichier", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            item(key = "files_header", contentType = "files_header") {
                if (isSelectionMode) {
                    SelectionActionBar(
                        selectedCount = selectedPaths.size,
                        selectedTotalBytes = selectedTotalBytes,
                        onSelectAll = onSelectAllVisible,
                        onCancel = onClearSelection,
                        onDeleteSelected = onRequestBatchDelete,
                        onRenameSelected = onRequestRenameSelected
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        val countSuffix = if (hasStorage && totalFilesCount > 0) " (${filteredFiles.size})" else ""
                        Text(
                            text = "Fichiers détectés$countSuffix",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        if (hasStorage) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (totalFilesCount > 0) {
                                    IconButton(onClick = onToggleSelectionMode) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_select_all),
                                            contentDescription = "Sélectionner"
                                        )
                                    }
                                }
                                IconButton(onClick = onRefreshScan) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_refresh),
                                        contentDescription = "Actualiser"
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (!hasStorage) {
                item(key = "perm_storage", contentType = "permission_card") {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Scan automatique des téléchargements",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "Optionnel : permet de lister et nettoyer vos APK/XAPK/APKM directement ici.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            FilledTonalButton(onClick = onGrantStorage) {
                                Text("Activer")
                            }
                        }
                    }
                }
            } else {
                if (totalFilesCount > 3) {
                    item(key = "search_bar", contentType = "search_bar") {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = onSearchQueryChange,
                            placeholder = { Text("Rechercher un fichier…") },
                            leadingIcon = {
                                Icon(painterResource(R.drawable.ic_search), contentDescription = null)
                            },
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(onClick = { onSearchQueryChange("") }) {
                                        Icon(painterResource(R.drawable.ic_close), contentDescription = "Effacer")
                                    }
                                }
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                item(key = "filter_chips", contentType = "filter_chips") {
                    val filterOptions = remember {
                        listOf(
                            null to "Tous",
                            BundleFormat.XAPK to "XAPK",
                            BundleFormat.APKM to "APKM",
                            BundleFormat.APKS to "APKS",
                            BundleFormat.APK to "APK"
                        )
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(
                            items = filterOptions,
                            key = { (fmt, _) -> fmt?.name ?: "ALL" }
                        ) { (fmt, label) ->
                            val count = if (fmt == null) totalFilesCount else (formatCounts[fmt] ?: 0)
                            val chipLabel = if (count > 0) "$label ($count)" else label
                            FilterChip(
                                selected = selectedFilter == fmt,
                                onClick = { onSelectFilter(fmt) },
                                label = { Text(chipLabel) }
                            )
                        }
                    }
                }

                if (isScanning && totalFilesCount == 0) {
                    item(key = "scan_progress", contentType = "progress") {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }

                if (filteredFiles.isEmpty() && !isScanning) {
                    item(key = "empty_files", contentType = "empty_state") {
                        Text(
                            text = if (searchQuery.isNotBlank()) {
                                "Aucun résultat pour « $searchQuery »."
                            } else {
                                "Aucun package trouvé dans Downloads ou Documents."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 12.dp)
                        )
                    }
                } else {
                    items(
                        items = filteredFiles,
                        key = { it.path },
                        contentType = { "discovered_file" }
                    ) { file ->
                        val isSelected = isSelectionMode && file.path in selectedPaths
                        DiscoveredFileRow(
                            file = file,
                            isSelectionMode = isSelectionMode,
                            isSelected = isSelected,
                            onClick = {
                                if (isSelectionMode) {
                                    onToggleFileSelection(file.path)
                                } else {
                                    onOpenFile(file)
                                }
                            },
                            onLongClick = { onToggleFileSelection(file.path) },
                            onRenameClick = { onRequestRenameSingle(file) },
                            onDeleteClick = { onRequestDeleteSingle(file) }
                        )
                    }
                }
            }
        }
    }
}
