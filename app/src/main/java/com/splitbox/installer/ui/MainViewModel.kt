package com.splitbox.installer.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.splitbox.installer.core.AppUpdater
import com.splitbox.installer.core.BundleInspector
import com.splitbox.installer.core.BundleInstallerEngine
import com.splitbox.installer.core.DeviceProfileProvider
import com.splitbox.installer.core.HistoryStore
import com.splitbox.installer.core.InstallEvent
import com.splitbox.installer.core.InstallSessionBus
import com.splitbox.installer.core.SplitSelector
import com.splitbox.installer.core.StorageScanner
import com.splitbox.installer.core.ZipEntryMeta
import com.splitbox.installer.model.BundleFormat
import com.splitbox.installer.model.DeviceProfile
import com.splitbox.installer.model.DiscoveredFile
import com.splitbox.installer.model.HistoryEntry
import com.splitbox.installer.model.InspectedPackage
import com.splitbox.installer.model.InstallState
import com.splitbox.installer.model.UpdateCheckResult
import com.splitbox.installer.model.UpdateDownloadProgress
import com.splitbox.installer.model.UpdateUiState
import com.splitbox.installer.ui.components.formatFileSize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val context = application.applicationContext
    private val inspector = BundleInspector(context)
    private val installer = BundleInstallerEngine(context)
    private val historyStore = HistoryStore(context)
    private val appUpdater = AppUpdater(context)

    val deviceProfile: DeviceProfile = DeviceProfileProvider.get(context)

    private val _installState = MutableStateFlow<InstallState>(InstallState.Idle)
    val installState: StateFlow<InstallState> = _installState.asStateFlow()

    private val _canInstallPackages = MutableStateFlow(context.packageManager.canRequestPackageInstalls())
    val canInstallPackages: StateFlow<Boolean> = _canInstallPackages.asStateFlow()

    private val _hasStorageAccess = MutableStateFlow(StorageScanner.hasStoragePermission(context))
    val hasStorageAccess: StateFlow<Boolean> = _hasStorageAccess.asStateFlow()

    private val _discoveredFiles = MutableStateFlow<List<DiscoveredFile>>(emptyList())
    val discoveredFiles: StateFlow<List<DiscoveredFile>> = _discoveredFiles.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _selectedFilter = MutableStateFlow<BundleFormat?>(null)
    val selectedFilter: StateFlow<BundleFormat?> = _selectedFilter.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    val filteredFiles: StateFlow<List<DiscoveredFile>> = combine(
        _discoveredFiles,
        _selectedFilter,
        _searchQuery
    ) { files, filter, query ->
        val byFormat = if (filter == null) files else files.filter { it.format == filter }
        val q = query.trim()
        if (q.isEmpty()) byFormat else byFormat.filter { it.name.contains(q, ignoreCase = true) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val formatCounts: StateFlow<Map<BundleFormat, Int>> = _discoveredFiles
        .map { files ->
            if (files.isEmpty()) {
                emptyMap()
            } else {
                val counts = HashMap<BundleFormat, Int>(6)
                for (file in files) {
                    counts[file.format] = (counts[file.format] ?: 0) + 1
                }
                counts
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    private val _history = MutableStateFlow<List<HistoryEntry>>(emptyList())
    val history: StateFlow<List<HistoryEntry>> = _history.asStateFlow()

    private val _updateState = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val updateState: StateFlow<UpdateUiState> = _updateState.asStateFlow()

    private val _showUpdateSheet = MutableStateFlow(false)
    val showUpdateSheet: StateFlow<Boolean> = _showUpdateSheet.asStateFlow()

    private val _selectedPaths = MutableStateFlow<Set<String>>(emptySet())
    val selectedPaths: StateFlow<Set<String>> = _selectedPaths.asStateFlow()

    private val _isSelectionMode = MutableStateFlow(false)
    val isSelectionMode: StateFlow<Boolean> = _isSelectionMode.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _sourceFileDeleted = MutableStateFlow(false)
    val sourceFileDeleted: StateFlow<Boolean> = _sourceFileDeleted.asStateFlow()

    private var activeSessionId: Int? = null
    private var activeObbWarning: String? = null

    private var scanJob: Job? = null
    private var inspectJob: Job? = null
    private var installJob: Job? = null
    private var updateCheckJob: Job? = null
    private var updateDownloadJob: Job? = null

    init {
        viewModelScope.launch(Dispatchers.IO) {
            _history.value = historyStore.load()
        }
        if (_hasStorageAccess.value) {
            scanStorage()
        }
        viewModelScope.launch {
            InstallSessionBus.events.collect { event ->
                handleSessionEvent(event)
            }
        }
        if (appUpdater.shouldAutoCheck()) {
            checkForUpdates(manual = false)
        }
    }

    fun consumeSnackbar() {
        _snackbarMessage.value = null
    }

    private fun showSnackbar(message: String) {
        _snackbarMessage.value = message
    }

    fun refreshPermissionsAndScan() {
        _canInstallPackages.value = context.packageManager.canRequestPackageInstalls()
        val prevStorage = _hasStorageAccess.value
        val storageOk = StorageScanner.hasStoragePermission(context)
        _hasStorageAccess.value = storageOk
        if (storageOk && (!prevStorage || _discoveredFiles.value.isEmpty())) {
            scanStorage()
        }
    }

    fun scanStorage() {
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            _isScanning.value = true
            try {
                val scanned = StorageScanner.scan(context)
                _discoveredFiles.value = scanned
                if (_selectedPaths.value.isNotEmpty()) {
                    val existing = scanned.mapTo(HashSet(scanned.size)) { it.path }
                    val remaining = _selectedPaths.value.filterTo(HashSet()) { it in existing }
                    _selectedPaths.value = remaining
                    if (remaining.isEmpty()) {
                        _isSelectionMode.value = false
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                _isScanning.value = false
            }
        }
    }

    fun setFilter(format: BundleFormat?) {
        _selectedFilter.value = format
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    // --- In-App Updates ---

    fun openUpdateSheet() {
        _showUpdateSheet.value = true
        if (_updateState.value is UpdateUiState.Idle) {
            checkForUpdates(manual = true)
        }
    }

    fun closeUpdateSheet() {
        _showUpdateSheet.value = false
    }

    fun checkForUpdates(manual: Boolean = true) {
        val current = _updateState.value
        if (current is UpdateUiState.Downloading) return
        if (!manual && current is UpdateUiState.ReadyToInstall) return

        updateCheckJob?.cancel()
        if (manual) {
            _updateState.value = UpdateUiState.Checking
        }

        updateCheckJob = viewModelScope.launch {
            try {
                when (val result = appUpdater.checkForUpdate(force = manual)) {
                    is UpdateCheckResult.UpdateAvailable -> {
                        if (!manual && appUpdater.isVersionDismissed(result.info.versionName)) {
                            _updateState.value = UpdateUiState.Idle
                        } else {
                            _updateState.value = UpdateUiState.Available(result.info)
                        }
                    }
                    is UpdateCheckResult.UpToDate -> {
                        _updateState.value = if (manual) {
                            UpdateUiState.UpToDate(result.currentVersion)
                        } else {
                            UpdateUiState.Idle
                        }
                    }
                    is UpdateCheckResult.Error -> {
                        _updateState.value = if (manual) {
                            UpdateUiState.Error(result.message)
                        } else {
                            UpdateUiState.Idle
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _updateState.value = if (manual) {
                    UpdateUiState.Error(e.message ?: "Impossible de vérifier les mises à jour.")
                } else {
                    UpdateUiState.Idle
                }
            }
        }
    }

    fun startUpdateDownload() {
        val info = when (val s = _updateState.value) {
            is UpdateUiState.Available -> s.info
            is UpdateUiState.Error -> s.info ?: return
            else -> return
        }

        updateDownloadJob?.cancel()
        _updateState.value = UpdateUiState.Downloading(
            info = info,
            progress = UpdateDownloadProgress(
                downloadedBytes = 0L,
                totalBytes = info.apkSizeBytes,
                progress = 0f,
                speedBytesPerSec = 0L
            )
        )

        updateDownloadJob = viewModelScope.launch {
            try {
                val file = appUpdater.downloadUpdate(info) { progress ->
                    _updateState.value = UpdateUiState.Downloading(info, progress)
                }
                _updateState.value = UpdateUiState.ReadyToInstall(
                    info = info,
                    apkFile = file,
                    sha256Verified = info.sha256Url != null
                )
            } catch (ce: CancellationException) {
                if (_updateState.value is UpdateUiState.Downloading) {
                    _updateState.value = UpdateUiState.Available(info)
                }
                throw ce
            } catch (e: Exception) {
                _updateState.value = UpdateUiState.Error(
                    message = e.message ?: "Échec du téléchargement de la mise à jour.",
                    info = info
                )
            }
        }
    }

    fun cancelUpdateDownload() {
        val info = (_updateState.value as? UpdateUiState.Downloading)?.info
        updateDownloadJob?.cancel()
        updateDownloadJob = null
        if (info != null) {
            _updateState.value = UpdateUiState.Available(info)
        }
    }

    fun installDownloadedUpdate() {
        val ready = _updateState.value as? UpdateUiState.ReadyToInstall ?: return
        _showUpdateSheet.value = false
        openPackageUri(Uri.fromFile(ready.apkFile))
    }

    fun dismissUpdate(versionName: String) {
        appUpdater.dismissVersion(versionName)
        _updateState.value = UpdateUiState.Idle
        _showUpdateSheet.value = false
    }

    // --- File Deletion & Multi-Select ---

    fun toggleSelectionMode() {
        if (_isSelectionMode.value) {
            clearSelection()
        } else {
            _isSelectionMode.value = true
        }
    }

    fun toggleFileSelection(path: String) {
        val current = _selectedPaths.value
        val updated = if (path in current) current - path else current + path
        _selectedPaths.value = updated
        _isSelectionMode.value = updated.isNotEmpty()
    }

    fun selectAllVisible() {
        val visible = filteredFiles.value
        if (visible.isEmpty()) return
        val visiblePaths = visible.mapTo(HashSet(visible.size)) { it.path }
        val current = _selectedPaths.value
        if (visiblePaths.all { it in current }) {
            val remaining = current - visiblePaths
            _selectedPaths.value = remaining
            if (remaining.isEmpty()) _isSelectionMode.value = false
        } else {
            _selectedPaths.value = current + visiblePaths
            _isSelectionMode.value = true
        }
    }

    fun clearSelection() {
        _selectedPaths.value = emptySet()
        _isSelectionMode.value = false
    }

    fun deleteDiscoveredFile(file: DiscoveredFile) {
        viewModelScope.launch {
            val result = StorageScanner.deleteFile(context, file)
            if (result.deleted) {
                _discoveredFiles.value = _discoveredFiles.value.filterNot { it.path == file.path }
                val remaining = _selectedPaths.value - file.path
                _selectedPaths.value = remaining
                if (remaining.isEmpty()) {
                    _isSelectionMode.value = false
                }
                val msg = if (result.freedBytes > 0L) {
                    "Supprimé · ${formatFileSize(result.freedBytes)} libérés"
                } else {
                    "Fichier supprimé"
                }
                showSnackbar(msg)
            } else {
                showSnackbar(result.error ?: "Impossible de supprimer ${file.name}.")
            }
        }
    }

    fun renameDiscoveredFile(file: DiscoveredFile, newBaseName: String) {
        viewModelScope.launch {
            val result = StorageScanner.renameFile(context, file, newBaseName)
            if (result.renamed) {
                _discoveredFiles.value = _discoveredFiles.value.map { item ->
                    if (item.path == file.path) {
                        item.copy(
                            path = result.newPath,
                            uriString = result.newUriString.ifBlank { item.uriString },
                            name = result.newName,
                            format = result.newFormat ?: item.format
                        )
                    } else {
                        item
                    }
                }
                if (file.path in _selectedPaths.value) {
                    _selectedPaths.value = (_selectedPaths.value - file.path) + result.newPath
                }
                showSnackbar("Renommé en « ${result.newName} »")
            } else {
                showSnackbar(result.error ?: "Impossible de renommer ${file.name}.")
            }
        }
    }

    fun deleteSelectedFiles() {
        val selected = _selectedPaths.value
        if (selected.isEmpty()) return
        val targets = _discoveredFiles.value.filter { it.path in selected }
        if (targets.isEmpty()) {
            clearSelection()
            return
        }

        viewModelScope.launch {
            val result = StorageScanner.deleteFiles(context, targets)
            if (result.deletedPaths.isNotEmpty()) {
                _discoveredFiles.value = _discoveredFiles.value.filterNot { it.path in result.deletedPaths }
            }
            clearSelection()

            val msg = when {
                result.deletedCount > 0 && result.failedCount == 0 -> {
                    val countLabel = if (result.deletedCount == 1) {
                        "1 fichier supprimé"
                    } else {
                        "${result.deletedCount} fichiers supprimés"
                    }
                    if (result.freedBytes > 0L) {
                        "$countLabel · ${formatFileSize(result.freedBytes)} libérés"
                    } else {
                        countLabel
                    }
                }
                result.deletedCount > 0 && result.failedCount > 0 -> {
                    "${result.deletedCount} supprimé(s) · ${formatFileSize(result.freedBytes)} libérés (${result.failedCount} échec(s))"
                }
                else -> {
                    result.firstError ?: "Impossible de supprimer les fichiers sélectionnés."
                }
            }
            showSnackbar(msg)
        }
    }

    fun deleteInstalledPackageFile(pkg: InspectedPackage) {
        viewModelScope.launch {
            val result = StorageScanner.deleteUri(
                context = context,
                uriString = pkg.uriString,
                displayName = pkg.fileName,
                expectedSizeBytes = pkg.fileSizeBytes
            )
            if (result.deleted) {
                _sourceFileDeleted.value = true
                _discoveredFiles.value = _discoveredFiles.value.filterNot { file ->
                    file.uriString == pkg.uriString ||
                        (result.path.isNotBlank() && file.path == result.path)
                }
                if (result.path.isNotBlank()) {
                    _selectedPaths.value = _selectedPaths.value - result.path
                }
                val msg = if (result.freedBytes > 0L) {
                    "Fichier source supprimé · ${formatFileSize(result.freedBytes)} libérés"
                } else {
                    "Fichier source supprimé"
                }
                showSnackbar(msg)
            } else {
                showSnackbar(result.error ?: "Impossible de supprimer le fichier source.")
            }
        }
    }

    // --- Package Inspection & Installation ---

    fun openPackageUri(uri: Uri) {
        inspectJob?.cancel()
        _sourceFileDeleted.value = false
        val displayName = uri.lastPathSegment?.substringAfterLast('/') ?: "package"
        _installState.value = InstallState.Inspecting(displayName)
        inspectJob = viewModelScope.launch {
            try {
                val inspected = inspector.inspect(uri, deviceProfile)
                _installState.value = InstallState.Ready(inspected)
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                _installState.value = InstallState.Error(
                    pkg = null,
                    title = "Lecture impossible",
                    message = err.message ?: "Impossible d'analyser ce fichier.",
                    technicalDetail = err.stackTraceToString().take(800)
                )
            }
        }
    }

    fun toggleSplit(entryPath: String) {
        val ready = _installState.value as? InstallState.Ready ?: return
        val updated = ready.pkg.splits.map { split ->
            if (split.entryPath == entryPath && !split.required) {
                split.copy(selected = !split.selected)
            } else {
                split
            }
        }
        _installState.value = InstallState.Ready(ready.pkg.copy(splits = updated))
    }

    fun selectAutoSplits() {
        val ready = _installState.value as? InstallState.Ready ?: return
        val metas = ready.pkg.splits.map {
            ZipEntryMeta(it.entryPath, it.sizeBytes, it.sizeBytes, 0, 0, false)
        }
        val auto = SplitSelector.selectSplits(metas, deviceProfile)
        _installState.value = InstallState.Ready(
            ready.pkg.copy(splits = auto.splits, abiWarning = auto.abiWarning)
        )
    }

    fun selectAllSplits() {
        val ready = _installState.value as? InstallState.Ready ?: return
        val updated = ready.pkg.splits.map { it.copy(selected = true) }
        _installState.value = InstallState.Ready(ready.pkg.copy(splits = updated))
    }

    fun startInstall() {
        if (installJob?.isActive == true) return
        val currentPkg = when (val s = _installState.value) {
            is InstallState.Ready -> s.pkg
            is InstallState.Error -> s.pkg ?: return
            else -> return
        }

        _installState.value = InstallState.Installing(
            pkg = currentPkg,
            stage = "Préparation de l'installation…",
            progress = 0f,
            currentItem = currentPkg.appName,
            writtenBytes = 0L,
            totalBytes = currentPkg.selectedSizeBytes
        )

        installJob = viewModelScope.launch {
            try {
                val (sessionId, obbWarning) = installer.install(currentPkg) { prog ->
                    _installState.value = InstallState.Installing(
                        pkg = currentPkg,
                        stage = prog.stage,
                        progress = prog.progress,
                        currentItem = prog.currentItem,
                        writtenBytes = prog.writtenBytes,
                        totalBytes = prog.totalBytes,
                        speedBytesPerSec = prog.speedBytesPerSec
                    )
                }
                activeSessionId = sessionId
                activeObbWarning = obbWarning
                _installState.value = InstallState.AwaitingConfirmation(currentPkg)
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                recordHistory(currentPkg, success = false, errorSummary = err.message)
                _installState.value = InstallState.Error(
                    pkg = currentPkg,
                    title = "Échec de l'installation",
                    message = err.message ?: "Une erreur est survenue pendant l'installation.",
                    technicalDetail = err.stackTraceToString().take(800)
                )
            }
        }
    }

    fun dismissSheet() {
        inspectJob?.cancel()
        activeSessionId = null
        activeObbWarning = null
        _sourceFileDeleted.value = false
        _installState.value = InstallState.Idle
    }

    fun clearHistory() {
        viewModelScope.launch {
            historyStore.clear()
            _history.value = emptyList()
        }
    }

    private fun handleSessionEvent(event: InstallEvent) {
        val expectedId = activeSessionId
        if (expectedId != null && event.sessionId != expectedId) return

        val currentPkg = when (val s = _installState.value) {
            is InstallState.Installing -> s.pkg
            is InstallState.AwaitingConfirmation -> s.pkg
            else -> null
        } ?: return

        when (event) {
            is InstallEvent.PendingUserAction -> {
                _installState.value = InstallState.AwaitingConfirmation(currentPkg)
            }
            is InstallEvent.Success -> {
                val installedPkg = event.packageName ?: currentPkg.packageName
                val warning = activeObbWarning
                activeSessionId = null
                activeObbWarning = null
                recordHistory(currentPkg, success = true, errorSummary = null)
                _installState.value = InstallState.Success(
                    pkg = currentPkg,
                    installedPackageName = installedPkg,
                    warningNote = warning
                )
            }
            is InstallEvent.Failure -> {
                val msg = BundleInstallerEngine.mapFailureMessage(event.status, event.statusMessage)
                activeSessionId = null
                activeObbWarning = null
                recordHistory(currentPkg, success = false, errorSummary = msg)
                _installState.value = InstallState.Error(
                    pkg = currentPkg,
                    title = "Installation refusée",
                    message = msg,
                    technicalDetail = event.statusMessage
                )
            }
        }
    }

    private fun recordHistory(pkg: InspectedPackage, success: Boolean, errorSummary: String?) {
        viewModelScope.launch {
            val entry = HistoryEntry(
                id = UUID.randomUUID().toString(),
                appName = pkg.appName,
                packageName = pkg.packageName,
                versionName = pkg.versionName,
                fileName = pkg.fileName,
                uriString = pkg.uriString,
                format = pkg.format.label,
                timestampMs = System.currentTimeMillis(),
                success = success,
                errorSummary = errorSummary
            )
            _history.value = historyStore.add(entry)
        }
    }
}
