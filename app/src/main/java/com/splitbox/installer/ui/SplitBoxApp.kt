package com.splitbox.installer.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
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
import com.splitbox.installer.R
import com.splitbox.installer.model.BundleFormat
import com.splitbox.installer.model.DiscoveredFile
import com.splitbox.installer.model.HistoryEntry
import com.splitbox.installer.ui.components.FormatBadge
import com.splitbox.installer.ui.components.InstallSheet
import com.splitbox.installer.ui.components.formatFileSize

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SplitBoxApp(viewModel: MainViewModel) {
    val context = LocalContext.current
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }

    val installState by viewModel.installState.collectAsState()
    val canInstall by viewModel.canInstallPackages.collectAsState()
    val hasStorage by viewModel.hasStorageAccess.collectAsState()
    val files by viewModel.discoveredFiles.collectAsState()
    val isScanning by viewModel.isScanning.collectAsState()
    val selectedFilter by viewModel.selectedFilter.collectAsState()
    val history by viewModel.history.collectAsState()

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.openPackageUri(uri)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "SplitBox",
                            fontWeight = FontWeight.Bold
                        )
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(20.dp)
                        ) {
                            val abi = viewModel.deviceProfile.supportedAbis.firstOrNull() ?: "arm64"
                            Text(
                                text = "$abi · Android ${viewModel.deviceProfile.androidRelease}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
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
                    files = files,
                    selectedFilter = selectedFilter,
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
                        }
                    },
                    onRefreshScan = { viewModel.scanStorage() },
                    onSelectFilter = { viewModel.setFilter(it) },
                    onOpenFile = { viewModel.openPackageUri(Uri.parse(it.uriString)) }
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

    InstallSheet(
        state = installState,
        onToggleSplit = { viewModel.toggleSplit(it) },
        onSelectAuto = { viewModel.selectAutoSplits() },
        onSelectAll = { viewModel.selectAllSplits() },
        onInstall = { viewModel.startInstall() },
        onDismiss = { viewModel.dismissSheet() }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InstallerTab(
    canInstall: Boolean,
    hasStorage: Boolean,
    isScanning: Boolean,
    files: List<DiscoveredFile>,
    selectedFilter: BundleFormat?,
    onPickFile: () -> Unit,
    onGrantInstall: () -> Unit,
    onGrantStorage: () -> Unit,
    onRefreshScan: () -> Unit,
    onSelectFilter: (BundleFormat?) -> Unit,
    onOpenFile: (DiscoveredFile) -> Unit
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }

    val filteredFiles = remember(files, selectedFilter, searchQuery) {
        val byFormat = if (selectedFilter == null) files else files.filter { it.format == selectedFilter }
        val q = searchQuery.trim()
        if (q.isEmpty()) byFormat else byFormat.filter { it.name.contains(q, ignoreCase = true) }
    }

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
            if (!canInstall) {
                item {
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

            item {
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

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val countSuffix = if (hasStorage && files.isNotEmpty()) " (${filteredFiles.size})" else ""
                    Text(
                        text = "Fichiers détectés$countSuffix",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    if (hasStorage) {
                        IconButton(onClick = onRefreshScan) {
                            Icon(painterResource(R.drawable.ic_refresh), contentDescription = "Actualiser")
                        }
                    }
                }
            }

            if (!hasStorage) {
                item {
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
                                    text = "Optionnel : permet de lister vos APK/XAPK/APKM directement ici.",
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
                if (files.size > 3) {
                    item {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text("Rechercher un fichier…") },
                            leadingIcon = {
                                Icon(painterResource(R.drawable.ic_search), contentDescription = null)
                            },
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(onClick = { searchQuery = "" }) {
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

                item {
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
                        items(filterOptions) { (fmt, label) ->
                            FilterChip(
                                selected = selectedFilter == fmt,
                                onClick = { onSelectFilter(fmt) },
                                label = { Text(label) }
                            )
                        }
                    }
                }

                if (isScanning && files.isEmpty()) {
                    item {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }

                if (filteredFiles.isEmpty() && !isScanning) {
                    item {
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
                    items(filteredFiles, key = { it.path }) { file ->
                        DiscoveredFileRow(file = file, onClick = { onOpenFile(file) })
                    }
                }
            }
        }
    }
}

@Composable
private fun DiscoveredFileRow(file: DiscoveredFile, onClick: () -> Unit) {
    val relTime = remember(file.lastModified) {
        DateUtils.getRelativeTimeSpanString(
            file.lastModified,
            System.currentTimeMillis(),
            DateUtils.MINUTE_IN_MILLIS
        ).toString()
    }
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            FormatBadge(file.format)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = file.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${file.parentFolder} · ${formatFileSize(file.sizeBytes)} · $relTime",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun HistoryTab(
    history: List<HistoryEntry>,
    onClear: () -> Unit,
    onReinstall: (String) -> Unit,
    onOpenPackage: (String) -> Unit
) {
    if (history.isEmpty()) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "Aucune installation récente.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Installations récentes",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                TextButton(onClick = onClear) {
                    Icon(painterResource(R.drawable.ic_delete), contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Effacer")
                }
            }
        }

        items(history, key = { it.id }) { entry ->
            ElevatedCard(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        painter = painterResource(if (entry.success) R.drawable.ic_check_circle else R.drawable.ic_error),
                        contentDescription = null,
                        tint = if (entry.success) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = entry.appName,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val meta = buildString {
                            append(entry.format)
                            entry.versionName?.let { append(" · v$it") }
                            if (!entry.success && !entry.errorSummary.isNullOrBlank()) {
                                append(" · ${entry.errorSummary}")
                            }
                        }
                        Text(
                            text = meta,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (entry.success && entry.packageName != null) {
                        TextButton(onClick = { onOpenPackage(entry.packageName) }) {
                            Text("Ouvrir")
                        }
                    } else if (entry.uriString.isNotBlank()) {
                        TextButton(onClick = { onReinstall(entry.uriString) }) {
                            Text("Réessayer")
                        }
                    }
                }
            }
        }
    }
}
