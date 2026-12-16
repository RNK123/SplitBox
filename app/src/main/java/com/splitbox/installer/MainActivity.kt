package com.splitbox.installer

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import com.splitbox.installer.core.DiagnosticLog
import com.splitbox.installer.core.InstallEvent
import com.splitbox.installer.core.InstallSessionBus
import com.splitbox.installer.ui.MainViewModel
import com.splitbox.installer.ui.SplitBoxApp
import com.splitbox.installer.ui.theme.SplitBoxTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    private val legacyStoragePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshPermissionsAndScan()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DiagnosticLog.install(applicationContext)
        enableEdgeToEdge()

        lifecycleScope.launch {
            InstallSessionBus.events.collect { event ->
                if (event is InstallEvent.PendingUserAction) {
                    runCatching { startActivity(event.confirmIntent) }
                }
            }
        }

        handleIncomingIntent(intent)

        setContent {
            SplitBoxTheme {
                SplitBoxApp(
                    viewModel = viewModel,
                    onRequestLegacyStoragePermission = ::requestLegacyStoragePermissions
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshPermissionsAndScan()
    }

    private fun requestLegacyStoragePermissions() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            legacyStoragePermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                )
            )
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val uri: Uri? = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
            }
            else -> null
        }
        if (uri != null) {
            viewModel.openPackageUri(uri)
        }
    }
}
