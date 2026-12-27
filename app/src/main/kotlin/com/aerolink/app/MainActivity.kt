package com.aerolink.app

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.aerolink.service.AeroLinkController
import com.aerolink.ui.AeroLinkApp

class MainActivity : ComponentActivity() {
    private lateinit var controller: AeroLinkController

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        // Proceed with startup regardless of partial grant; UI/Diagnostics honestly reports BLE/notification status.
        controller.requestStartService()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.BLACK),
            navigationBarStyle = SystemBarStyle.dark(Color.BLACK),
        )
        super.onCreate(savedInstanceState)
        controller = AeroLinkController.get(this)

        setContent {
            AeroLinkApp(
                controller = controller,
                onRequestPermissionsAndStart = ::requestPermissionsAndStart,
            )
        }
    }

    override fun onResume() {
        super.onResume()
        controller.refreshDiagnostics()
    }

    private fun requestPermissionsAndStart() {
        val needed = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_ADVERTISE)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.filter { perm ->
            ContextCompat.checkSelfPermission(this, perm) != PackageManager.PERMISSION_GRANTED
        }

        if (needed.isEmpty()) {
            controller.requestStartService()
        } else {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }
}
