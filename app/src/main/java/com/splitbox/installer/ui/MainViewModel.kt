package com.splitbox.installer.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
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
import com.splitbox.installer.model.InstallState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val context = application.applicationContext
    private val inspector = BundleInspector(context)
    private val installer = BundleInstallerEngine(context)
    private val historyStore = HistoryStore(context)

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

    private val _history = MutableStateFlow<List<HistoryEntry>>(emptyList())
    val history: StateFlow<List<HistoryEntry>> = _history.asStateFlow()

    private var activeSessionId: Int? = null
    private var activeObbWarning: String? = null

    init {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            _history.value = historyStore.load()
            if (_hasStorageAccess.value && _discoveredFiles.value.isEmpty()) {
                _isScanning.value = true
                _discoveredFiles.value = StorageScanner.scan(context)
                _isScanning.value = false
            }
        }
        viewModelScope.launch {
            InstallSessionBus.events.collect { event ->
                handleSessionEvent(event)
            }
        }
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
        viewModelScope.launch {
            _isScanning.value = true
            _discoveredFiles.value = StorageScanner.scan(context)
            _isScanning.value = false
        }
    }

    fun setFilter(format: BundleFormat?) {
        _selectedFilter.value = format
    }

    fun openPackageUri(uri: Uri) {
        val displayName = uri.lastPathSegment?.substringAfterLast('/') ?: "package"
        _installState.value = InstallState.Inspecting(displayName)
        viewModelScope.launch {
            runCatching {
                inspector.inspect(uri, deviceProfile)
            }.onSuccess { inspected ->
                _installState.value = InstallState.Ready(inspected)
            }.onFailure { err ->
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

        viewModelScope.launch {
            runCatching {
                installer.install(currentPkg) { prog ->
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
            }.onSuccess { (sessionId, obbWarning) ->
                activeSessionId = sessionId
                activeObbWarning = obbWarning
                _installState.value = InstallState.AwaitingConfirmation(currentPkg)
            }.onFailure { err ->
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
        activeSessionId = null
        activeObbWarning = null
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

    private fun recordHistory(pkg: com.splitbox.installer.model.InspectedPackage, success: Boolean, errorSummary: String?) {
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
