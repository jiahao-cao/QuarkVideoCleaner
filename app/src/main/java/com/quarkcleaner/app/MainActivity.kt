package com.quarkcleaner.app

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.quarkcleaner.app.ui.CleanerApp
import com.quarkcleaner.app.ui.CleanerViewModel
import com.quarkcleaner.app.ui.theme.QuarkCleanerTheme
import com.quarkcleaner.app.util.StoragePermissionHelper

class MainActivity : ComponentActivity() {

    private val viewModel: CleanerViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            QuarkCleanerTheme {
                // Refresh storage permission whenever the user returns from system Settings
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
                    viewModel.refreshPermissionState()
                }

                // Legacy Android 8-10 runtime permission launcher
                val legacyPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions()
                ) {
                    viewModel.refreshPermissionState()
                }

                // SAF folder picker launcher for custom directories
                val directoryPickerLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocumentTree()
                ) { uri ->
                    if (uri != null) {
                        viewModel.addCustomDirectory(uri)
                    }
                }

                CleanerApp(
                    viewModel = viewModel,
                    onRequestStoragePermission = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            startActivity(StoragePermissionHelper.createAllFilesAccessIntent(this))
                        } else {
                            legacyPermissionLauncher.launch(
                                arrayOf(
                                    Manifest.permission.READ_EXTERNAL_STORAGE,
                                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                                )
                            )
                        }
                    },
                    onPickCustomDirectory = {
                        directoryPickerLauncher.launch(null)
                    }
                )
            }
        }
    }
}
