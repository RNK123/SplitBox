package com.splitbox.installer.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build

class InstallResultReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val packageName = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME)
        val statusMessage = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)

        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirmIntent != null) {
                    InstallSessionBus.emit(InstallEvent.PendingUserAction(sessionId, confirmIntent))
                } else {
                    InstallSessionBus.emit(
                        InstallEvent.Failure(sessionId, status, "Intent de confirmation système manquant.")
                    )
                }
            }

            PackageInstaller.STATUS_SUCCESS -> {
                InstallSessionBus.emit(InstallEvent.Success(sessionId, packageName))
            }

            else -> {
                InstallSessionBus.emit(InstallEvent.Failure(sessionId, status, statusMessage))
            }
        }
    }
}
