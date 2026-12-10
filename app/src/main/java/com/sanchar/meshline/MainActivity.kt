package com.sanchar.meshline

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sanchar.meshline.data.AppGraph
import com.sanchar.meshline.mesh.BleMeshService
import com.sanchar.meshline.mesh.MeshRuntime
import com.sanchar.meshline.ui.ChatScreen
import com.sanchar.meshline.ui.MeshlineTheme
import com.sanchar.meshline.ui.ProfileSetupScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppGraph.initialize(this)
        setContent {
            MeshlineTheme {
                MeshlineRoot()
            }
        }
    }
}

@Composable
private fun MeshlineRoot() {
    val context = androidx.compose.ui.platform.LocalContext.current
    var profile by remember { mutableStateOf(AppGraph.profileStore.getProfile()) }
    var permissionMessage by rememberSaveable { mutableStateOf("") }
    var legacyBackgroundAccessMissing by rememberSaveable { mutableStateOf(false) }
    val meshState by MeshRuntime.state.collectAsStateWithLifecycle()

    val requiredBluetoothPermissions = remember {
        if (Build.VERSION.SDK_INT >= 31) {
            listOf(
                android.Manifest.permission.BLUETOOTH_SCAN,
                android.Manifest.permission.BLUETOOTH_ADVERTISE,
                android.Manifest.permission.BLUETOOTH_CONNECT
            )
        } else {
            listOf(android.Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }
    val requestedPermissions = remember {
        requiredBluetoothPermissions + if (Build.VERSION.SDK_INT >= 33) {
            listOf(android.Manifest.permission.POST_NOTIFICATIONS)
        } else emptyList()
    }

    val bluetoothEnableLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val manager = context.getSystemService(android.content.Context.BLUETOOTH_SERVICE) as BluetoothManager
        if (result.resultCode == android.app.Activity.RESULT_OK || manager.adapter?.isEnabled == true) {
            BleMeshService.start(context)
            if (!legacyBackgroundAccessMissing) permissionMessage = ""
        } else {
            permissionMessage = "Bluetooth needs to be enabled before Meshline can connect."
        }
    }

    fun startMeshOrRequestBluetooth() {
        val manager = context.getSystemService(android.content.Context.BLUETOOTH_SERVICE) as BluetoothManager
        if (manager.adapter?.isEnabled == true) {
            BleMeshService.start(context)
            if (!legacyBackgroundAccessMissing) permissionMessage = ""
        } else {
            bluetoothEnableLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        }
    }

    val backgroundLocationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted && Build.VERSION.SDK_INT in 29..30) {
            legacyBackgroundAccessMissing = true
            permissionMessage = "Android 10–11 need 'Allow all the time' location access for background Bluetooth discovery. Meshline does not read GPS location."
        } else {
            legacyBackgroundAccessMissing = false
            permissionMessage = ""
        }
        startMeshOrRequestBluetooth()
    }

    fun requestLegacyBackgroundPermissionThenStart() {
        if (Build.VERSION.SDK_INT in 29..30 && ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.ACCESS_BACKGROUND_LOCATION
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            backgroundLocationLauncher.launch(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        } else {
            legacyBackgroundAccessMissing = false
            startMeshOrRequestBluetooth()
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val bluetoothGranted = requiredBluetoothPermissions.all { permission ->
            results[permission] == true || ContextCompat.checkSelfPermission(
                context,
                permission
            ) == PackageManager.PERMISSION_GRANTED
        }
        if (bluetoothGranted) {
            requestLegacyBackgroundPermissionThenStart()
        } else {
            permissionMessage = if (Build.VERSION.SDK_INT >= 31) {
                "Allow Nearby Devices so Meshline can discover and relay messages."
            } else {
                "Allow location access so Android can provide nearby Bluetooth scan results. Meshline does not read GPS location."
            }
        }
    }

    fun requestMeshAccess() {
        val missing = requestedPermissions.filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
            return
        }
        requestLegacyBackgroundPermissionThenStart()
    }

    LaunchedEffect(profile?.userId) {
        // Capture the delegated state once so Kotlin can safely smart-cast it.
        val currentProfile = profile ?: return@LaunchedEffect
        val allBluetoothPermissionsGranted = requiredBluetoothPermissions.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
        val manager = context.getSystemService(android.content.Context.BLUETOOTH_SERVICE) as BluetoothManager
        val legacyBackgroundGranted = Build.VERSION.SDK_INT !in 29..30 ||
            ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.ACCESS_BACKGROUND_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        if (currentProfile.userId.isNotBlank() && allBluetoothPermissionsGranted &&
            legacyBackgroundGranted && manager.adapter?.isEnabled == true
        ) {
            BleMeshService.start(context)
        }
    }

    val activeProfile = profile
    if (activeProfile == null) {
        ProfileSetupScreen(
            permissionMessage = permissionMessage,
            onCreateProfile = { username, displayName ->
                val created = AppGraph.profileStore.createProfile(username, displayName)
                if (created == null) {
                    permissionMessage = "Choose a valid username (3–20 letters, numbers or underscores) and display name."
                } else {
                    profile = created
                    permissionMessage = ""
                    requestMeshAccess()
                }
            }
        )
    } else {
        ChatScreen(
            profile = activeProfile,
            meshState = meshState,
            permissionMessage = permissionMessage,
            onRequestMesh = ::requestMeshAccess,
            onProfileUpdated = { updated -> profile = updated }
        )
    }
}
