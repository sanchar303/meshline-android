package com.sanchar.meshline.mesh

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.sanchar.meshline.BuildConfig
import com.sanchar.meshline.MainActivity
import com.sanchar.meshline.R
import com.sanchar.meshline.data.AppGraph
import com.sanchar.meshline.data.AttachmentStore
import com.sanchar.meshline.data.DeletedMessageEntity
import com.sanchar.meshline.data.MessageEntity
import com.sanchar.meshline.data.ProfileEntity
import com.sanchar.meshline.data.UserProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Offline peer-to-peer mesh transport backed by Google Nearby Connections.
 * Nearby Connections manages radio discovery, link negotiation and payload delivery;
 * Meshline keeps its own public-room protocol, local database and store-and-forward rules.
 * The transport uses Bluetooth/BLE and may use peer-to-peer Wi-Fi for faster data transfer.
 * Google Play services is required; both Bluetooth and Wi-Fi should be enabled on each phone.
 */
class BleMeshService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var connectionsClient: ConnectionsClient

    @Volatile private var meshStarted = false
    @Volatile private var advertisingStarted = false
    @Volatile private var discoveryStarted = false
    @Volatile private var advertisingStarting = false
    @Volatile private var discoveryStarting = false
    @Volatile private var statusHint = "Mesh paused"
    private var foregroundStarted = false
    private var receiverRegistered = false
    private var startRetryJob: Job? = null

    private val connectedEndpoints = ConcurrentHashMap.newKeySet<String>()
    private val pendingEndpoints = ConcurrentHashMap.newKeySet<String>()
    private val discoveredEndpoints = ConcurrentHashMap<String, Long>()
    private val processingAttachments = ConcurrentHashMap.newKeySet<String>()
    private val processingAttachmentPayloads = ConcurrentHashMap.newKeySet<Long>()
    private val incomingFilePayloads = ConcurrentHashMap<Long, Payload>()
    private val incomingFileEndpoints = ConcurrentHashMap<Long, String>()
    private val outgoingFilePayloads = ConcurrentHashMap<Long, Payload>()
    private val outgoingFileEndpoints = ConcurrentHashMap<Long, String>()
    private val incomingAttachmentMetadata = ConcurrentHashMap<Long, PendingAttachmentMetadata>()
    private val incomingFileTimeoutJobs = ConcurrentHashMap<Long, Job>()
    private val completedIncomingFiles = ConcurrentHashMap.newKeySet<Long>()
    // Nearby can report transfer completion before the FILE payload callback is
    // delivered on some API/service combinations. Keep a short bounded cache so
    // the metadata, file and completion callbacks may arrive in any order.
    private val recentSuccessfulPayloads = ConcurrentHashMap<Long, Long>()
    private val fallbackConnectionJobs = ConcurrentHashMap<String, Job>()
    private val connectionTimeoutJobs = ConcurrentHashMap<String, Job>()
    private val syncRetryJobs = ConcurrentHashMap<String, Job>()
    private val syncRetryCounts = ConcurrentHashMap<String, Int>()

    private val bluetoothStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                        BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_OFF -> {
                            stopMesh("Bluetooth is off · turn it on to resume")
                        }
                        BluetoothAdapter.STATE_ON -> startMesh()
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        connectionsClient = Nearby.getConnectionsClient(this)
        runCatching {
            ContextCompat.registerReceiver(
                this,
                bluetoothStateReceiver,
                IntentFilter().apply {
                    addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                },
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            receiverRegistered = true
        }.onFailure {
            Log.w(TAG, "Could not register Bluetooth state receiver", it)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureForeground()
        when (intent?.action) {
            ACTION_STOP -> {
                stopMesh()
                stopSelf()
            }
            ACTION_SEND_PACKET -> {
                startMeshIfNeeded()
                intent.getByteArrayExtra(EXTRA_PACKET)?.let(::broadcastPacket)
            }
            ACTION_SEND_ATTACHMENT -> {
                startMeshIfNeeded()
                val id = intent.getStringExtra(EXTRA_ATTACHMENT_ID)
                val mime = intent.getStringExtra(EXTRA_ATTACHMENT_MIME) ?: AttachmentStore.IMAGE_MIME
                if (id != null) broadcastStoredAttachment(id, mime, DEFAULT_HOPS)
            }
            ACTION_SEND_DELETE -> {
                startMeshIfNeeded()
                intent.getByteArrayExtra(EXTRA_PACKET)?.let(::broadcastPacket)
            }
            ACTION_REPUBLISH_PROFILE -> {
                startMeshIfNeeded()
                publishLocalProfile()
            }
            else -> startMeshIfNeeded()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopMesh()
        if (receiverRegistered) runCatching { unregisterReceiver(bluetoothStateReceiver) }
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startMeshIfNeeded() {
        if (!meshStarted) {
            startMesh()
            return
        }

        // A previous Nearby task can fail temporarily (radio busy, Play services
        // reconnecting, or Android changing radio state). Do not leave the service
        // stuck in a permanent "started" state with no advertiser/discoverer.
        val profile = AppGraph.profileStore.getProfile() ?: return
        if (!advertisingStarted && !advertisingStarting) startAdvertising(profile)
        if (!discoveryStarted && !discoveryStarting) startDiscovery()
        if (!advertisingStarted || !discoveryStarted) scheduleStartRetry()
        updatePeerCount()
    }

    private fun startMesh() {
        if (meshStarted) {
            startMeshIfNeeded()
            return
        }
        val playServicesStatus = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(this)
        if (playServicesStatus != ConnectionResult.SUCCESS) {
            statusHint = when (playServicesStatus) {
                ConnectionResult.SERVICE_MISSING,
                ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED ->
                    "Install or update Google Play services to use offline Meshline discovery"
                else -> "Google Play services unavailable (code $playServicesStatus)"
            }
            MeshRuntime.update(false, statusHint, 0, 0)
            updateForegroundNotification()
            return
        }

        if (!hasTransportPermissions(this)) {
            val hint = when {
                Build.VERSION.SDK_INT >= 33 -> "Allow Nearby Devices and nearby Wi-Fi to discover Meshline phones"
                Build.VERSION.SDK_INT >= 31 -> "Allow Nearby Devices and location access for offline discovery"
                else -> "Allow location access for nearby Bluetooth discovery"
            }
            MeshRuntime.update(false, hint, 0, 0)
            updateForegroundNotification()
            return
        }

        val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (adapter?.isEnabled != true) {
            MeshRuntime.update(false, "Turn on Bluetooth to join the offline mesh", 0, 0)
            updateForegroundNotification()
            return
        }

        val profile = AppGraph.profileStore.getProfile()
        if (profile == null) {
            MeshRuntime.update(false, "Create your profile before joining the mesh", 0, 0)
            updateForegroundNotification()
            return
        }

        meshStarted = true
        advertisingStarted = false
        discoveryStarted = false
        advertisingStarting = false
        discoveryStarting = false
        statusHint = "Starting offline discovery · keep Bluetooth and Wi-Fi enabled (internet is not required)"
        MeshRuntime.update(true, statusHint, 0, 0)
        updateForegroundNotification()

        try {
            startAdvertising(profile)
            startDiscovery()
        } catch (error: Exception) {
            Log.e(TAG, "Could not start Nearby Connections", error)
            stopMesh("Nearby Connections could not start: ${describeError(error)}")
        }
    }

    private fun startAdvertising(profile: UserProfile) {
        if (!meshStarted || advertisingStarted || advertisingStarting) return
        advertisingStarting = true
        val options = AdvertisingOptions.Builder()
            .setStrategy(Strategy.P2P_CLUSTER)
            .build()
        try {
            connectionsClient.startAdvertising(
                endpointName(profile),
                SERVICE_ID,
                connectionLifecycleCallback,
                options
            ).addOnSuccessListener {
                advertisingStarting = false
                advertisingStarted = true
                statusHint = "Advertising and discovering nearby Meshline phones"
                updatePeerCount()
            }.addOnFailureListener { error ->
                advertisingStarting = false
                if ((error as? ApiException)?.statusCode == ConnectionsStatusCodes.STATUS_ALREADY_ADVERTISING) {
                    advertisingStarted = true
                } else {
                    advertisingStarted = false
                    statusHint = "Nearby advertising failed: ${describeError(error)}"
                    Log.e(TAG, statusHint, error)
                    scheduleStartRetry()
                }
                updatePeerCount()
            }
        } catch (error: Exception) {
            advertisingStarting = false
            advertisingStarted = false
            statusHint = "Nearby advertising failed: ${describeError(error)}"
            Log.e(TAG, statusHint, error)
            updatePeerCount()
            scheduleStartRetry()
        }
    }

    private fun startDiscovery() {
        if (!meshStarted || discoveryStarted || discoveryStarting) return
        discoveryStarting = true
        val options = DiscoveryOptions.Builder()
            .setStrategy(Strategy.P2P_CLUSTER)
            .build()
        try {
            connectionsClient.startDiscovery(
                SERVICE_ID,
                endpointDiscoveryCallback,
                options
            ).addOnSuccessListener {
                discoveryStarting = false
                discoveryStarted = true
                statusHint = "Advertising and discovering nearby Meshline phones"
                updatePeerCount()
            }.addOnFailureListener { error ->
                discoveryStarting = false
                if ((error as? ApiException)?.statusCode == ConnectionsStatusCodes.STATUS_ALREADY_DISCOVERING) {
                    discoveryStarted = true
                } else {
                    discoveryStarted = false
                    statusHint = "Nearby discovery failed: ${describeError(error)}"
                    Log.e(TAG, statusHint, error)
                    scheduleStartRetry()
                }
                updatePeerCount()
            }
        } catch (error: Exception) {
            discoveryStarting = false
            discoveryStarted = false
            statusHint = "Nearby discovery failed: ${describeError(error)}"
            Log.e(TAG, statusHint, error)
            updatePeerCount()
            scheduleStartRetry()
        }
    }

    private fun scheduleStartRetry() {
        if (startRetryJob?.isActive == true) return
        startRetryJob = serviceScope.launch {
            delay(START_RETRY_DELAY_MS)
            startRetryJob = null
            if (!meshStarted) return@launch
            val profile = AppGraph.profileStore.getProfile() ?: return@launch
            if (!advertisingStarted && !advertisingStarting) startAdvertising(profile)
            if (!discoveryStarted && !discoveryStarting) startDiscovery()
            if ((!advertisingStarted && !advertisingStarting) || (!discoveryStarted && !discoveryStarting)) {
                scheduleStartRetry()
            }
        }
    }

    private fun stopMesh(reason: String = "Mesh paused") {
        val wasStarted = meshStarted
        meshStarted = false
        advertisingStarted = false
        discoveryStarted = false
        advertisingStarting = false
        discoveryStarting = false
        startRetryJob?.cancel()
        startRetryJob = null
        fallbackConnectionJobs.values.forEach { it.cancel() }
        fallbackConnectionJobs.clear()
        connectionTimeoutJobs.values.forEach { it.cancel() }
        connectionTimeoutJobs.clear()
        syncRetryJobs.values.forEach { it.cancel() }
        syncRetryJobs.clear()
        syncRetryCounts.clear()
        if (wasStarted) {
            runCatching { connectionsClient.stopAdvertising() }
            runCatching { connectionsClient.stopDiscovery() }
            runCatching { connectionsClient.stopAllEndpoints() }
        }
        connectedEndpoints.clear()
        pendingEndpoints.clear()
        discoveredEndpoints.clear()
        processingAttachments.clear()
        processingAttachmentPayloads.clear()
        incomingFileTimeoutJobs.values.forEach { it.cancel() }
        incomingFileTimeoutJobs.clear()
        incomingFilePayloads.keys.toList().forEach(::discardIncomingFilePayload)
        incomingFilePayloads.clear()
        incomingFileEndpoints.clear()
        outgoingFilePayloads.values.forEach { runCatching { it.close() } }
        outgoingFilePayloads.clear()
        outgoingFileEndpoints.clear()
        incomingAttachmentMetadata.clear()
        completedIncomingFiles.clear()
        recentSuccessfulPayloads.clear()
        statusHint = reason
        MeshRuntime.update(false, reason, 0, 0)
        updateForegroundNotification()
    }

    private fun endpointName(profile: UserProfile): String = "$ENDPOINT_PREFIX${profile.userId}"

    private fun userIdFromEndpointName(name: String): String? {
        if (!name.startsWith(ENDPOINT_PREFIX)) return null
        val userId = name.removePrefix(ENDPOINT_PREFIX)
        return runCatching { UUID.fromString(userId).toString() }.getOrNull()
    }

    /** A stable initiator election prevents both discovered endpoints requesting the same link. */
    private fun shouldInitiateConnection(remoteEndpointName: String): Boolean {
        val remoteId = userIdFromEndpointName(remoteEndpointName) ?: return false
        val localId = AppGraph.profileStore.getProfile()?.userId ?: return false
        return localId.lowercase() < remoteId.lowercase()
    }

    private val endpointDiscoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            if (!meshStarted) return
            discoveredEndpoints[endpointId] = System.currentTimeMillis()
            updatePeerCount()
            if (connectedEndpoints.contains(endpointId) || pendingEndpoints.contains(endpointId)) return
            if (connectedEndpoints.size + pendingEndpoints.size >= MAX_CONNECTIONS) {
                Log.i(TAG, "Meshline peer limit reached; leaving $endpointId discovered")
                return
            }

            val profile = AppGraph.profileStore.getProfile() ?: return
            val localName = endpointName(profile)
            if (shouldInitiateConnection(info.endpointName)) {
                requestPeerConnection(endpointId, localName)
            } else if (userIdFromEndpointName(info.endpointName) != null) {
                // The preferred initiator may not hear our advertisement due to
                // handset-specific scan throttling. Give it a short head start,
                // then let this side initiate so a one-way discovery result still
                // becomes a working connection.
                scheduleFallbackConnection(endpointId, localName)
            }
        }

        override fun onEndpointLost(endpointId: String) {
            discoveredEndpoints.remove(endpointId)
            fallbackConnectionJobs.remove(endpointId)?.cancel()
            updatePeerCount()
        }
    }

    private fun requestPeerConnection(endpointId: String, localName: String) {
        if (!meshStarted || connectedEndpoints.contains(endpointId) || !pendingEndpoints.add(endpointId)) return
        fallbackConnectionJobs.remove(endpointId)?.cancel()
        connectionTimeoutJobs.remove(endpointId)?.cancel()
        Log.i(TAG, "Requesting Meshline connection to $endpointId")
        try {
            connectionsClient.requestConnection(localName, endpointId, connectionLifecycleCallback)
                .addOnSuccessListener {
                    // A successful Task means the request was submitted, not that the
                    // remote accepted it. Bound the pending state so one lost callback
                    // cannot prevent all future retry attempts.
                    connectionTimeoutJobs[endpointId] = serviceScope.launch {
                        delay(CONNECTION_HANDSHAKE_TIMEOUT_MS)
                        connectionTimeoutJobs.remove(endpointId)
                        if (meshStarted && pendingEndpoints.contains(endpointId) &&
                            !connectedEndpoints.contains(endpointId)
                        ) {
                            Log.w(TAG, "Connection handshake timed out for $endpointId")
                            pendingEndpoints.remove(endpointId)
                            runCatching { connectionsClient.disconnectFromEndpoint(endpointId) }
                            updatePeerCount()
                            if (discoveredEndpoints.containsKey(endpointId)) {
                                scheduleFallbackConnection(endpointId, localName)
                            }
                        }
                    }
                }
                .addOnFailureListener { error ->
                    connectionTimeoutJobs.remove(endpointId)?.cancel()
                    pendingEndpoints.remove(endpointId)
                    Log.w(TAG, "Connection request failed for $endpointId: ${describeError(error)}", error)
                    updatePeerCount()
                    if (discoveredEndpoints.containsKey(endpointId)) scheduleFallbackConnection(endpointId, localName)
                }
        } catch (error: Exception) {
            connectionTimeoutJobs.remove(endpointId)?.cancel()
            pendingEndpoints.remove(endpointId)
            Log.w(TAG, "Connection request threw for $endpointId", error)
            updatePeerCount()
            if (discoveredEndpoints.containsKey(endpointId)) scheduleFallbackConnection(endpointId, localName)
        }
    }

    private fun scheduleFallbackConnection(endpointId: String, localName: String) {
        if (!meshStarted || connectedEndpoints.contains(endpointId) || pendingEndpoints.contains(endpointId)) return
        fallbackConnectionJobs.remove(endpointId)?.cancel()
        fallbackConnectionJobs[endpointId] = serviceScope.launch {
            delay(FALLBACK_CONNECTION_DELAY_MS)
            fallbackConnectionJobs.remove(endpointId)
            if (meshStarted && discoveredEndpoints.containsKey(endpointId) &&
                !connectedEndpoints.contains(endpointId) && !pendingEndpoints.contains(endpointId)
            ) {
                Log.i(TAG, "Using fallback connection initiation for $endpointId")
                requestPeerConnection(endpointId, localName)
            }
        }
    }

    private val connectionLifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, connectionInfo: com.google.android.gms.nearby.connection.ConnectionInfo) {
            fallbackConnectionJobs.remove(endpointId)?.cancel()
            connectionTimeoutJobs.remove(endpointId)?.cancel()
            pendingEndpoints.add(endpointId)
            Log.i(TAG, "Accepting Meshline connection from ${connectionInfo.endpointName}")
            connectionsClient.acceptConnection(endpointId, payloadCallback)
                .addOnFailureListener { error ->
                    pendingEndpoints.remove(endpointId)
                    Log.e(TAG, "Could not accept connection from $endpointId", error)
                    updatePeerCount()
                    val profile = AppGraph.profileStore.getProfile()
                    if (profile != null && discoveredEndpoints.containsKey(endpointId)) {
                        scheduleFallbackConnection(endpointId, endpointName(profile))
                    }
                }
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            connectionTimeoutJobs.remove(endpointId)?.cancel()
            pendingEndpoints.remove(endpointId)
            if (result.status.statusCode == ConnectionsStatusCodes.STATUS_OK) {
                connectedEndpoints.add(endpointId)
                syncRetryJobs.remove(endpointId)?.cancel()
                syncRetryCounts.remove(endpointId)
                discoveredEndpoints[endpointId] = System.currentTimeMillis()
                Log.i(TAG, "Meshline data link ready: $endpointId")
                statusHint = "Offline data link established"
                updatePeerCount()
                sendInitialSync(endpointId)
            } else {
                statusHint = "Nearby connection failed (${result.status.statusCode}) · retrying"
                Log.w(TAG, "Connection to $endpointId failed with status ${result.status.statusCode}")
                updatePeerCount()
                if (discoveredEndpoints.containsKey(endpointId)) {
                    val profile = AppGraph.profileStore.getProfile()
                    if (profile != null) scheduleFallbackConnection(endpointId, endpointName(profile))
                }
            }
        }

        override fun onDisconnected(endpointId: String) {
            connectionTimeoutJobs.remove(endpointId)?.cancel()
            connectedEndpoints.remove(endpointId)
            pendingEndpoints.remove(endpointId)
            incomingFileEndpoints.entries.filter { it.value == endpointId }.map { it.key }.forEach { payloadId ->
                incomingFileTimeoutJobs.remove(payloadId)?.cancel()
                discardIncomingFilePayload(payloadId)
                incomingAttachmentMetadata.remove(payloadId)
                completedIncomingFiles.remove(payloadId)
            }
            incomingAttachmentMetadata.entries
                .filter { it.value.sourceEndpointId == endpointId }
                .map { it.key }
                .forEach { payloadId ->
                    incomingAttachmentMetadata.remove(payloadId)
                    incomingFileTimeoutJobs.remove(payloadId)?.cancel()
                    completedIncomingFiles.remove(payloadId)
                }
            outgoingFileEndpoints.entries.filter { it.value == endpointId }.map { it.key }.forEach { payloadId ->
                outgoingFileEndpoints.remove(payloadId)
                outgoingFilePayloads.remove(payloadId)?.let { runCatching { it.close() } }
            }
            syncRetryJobs.remove(endpointId)?.cancel()
            syncRetryCounts.remove(endpointId)
            if (discoveredEndpoints.containsKey(endpointId)) {
                val profile = AppGraph.profileStore.getProfile()
                if (profile != null) scheduleFallbackConnection(endpointId, endpointName(profile))
            }
            Log.i(TAG, "Meshline endpoint disconnected: $endpointId")
            updatePeerCount()
        }
    }

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            when (payload.type) {
                Payload.Type.BYTES -> {
                    val bytes = payload.asBytes()?.copyOf() ?: return
                    if (bytes.isEmpty() || bytes.size > MAX_BYTES_PAYLOAD) {
                        Log.w(TAG, "Ignoring invalid byte payload size ${bytes.size}")
                        return
                    }
                    serviceScope.launch {
                        try {
                            if (isAttachmentMetadata(bytes)) {
                                handleAttachmentMetadata(bytes, endpointId)
                            } else {
                                handlePayload(bytes, endpointId)
                            }
                        } catch (error: Exception) {
                            Log.e(TAG, "Could not process incoming payload from $endpointId", error)
                            statusHint = "Incoming data failed: ${describeError(error)}"
                            updatePeerCount()
                        }
                    }
                }
                Payload.Type.FILE -> {
                    Log.i(TAG, "Receiving image file payload ${payload.id} from $endpointId")
                    incomingFilePayloads[payload.id] = payload
                    incomingFileEndpoints[payload.id] = endpointId
                    if (consumeRecentSuccess(payload.id)) completedIncomingFiles.add(payload.id)
                    incomingFileTimeoutJobs.remove(payload.id)?.cancel()
                    incomingFileTimeoutJobs[payload.id] = serviceScope.launch {
                        delay(INCOMING_FILE_TIMEOUT_MS)
                        incomingFileTimeoutJobs.remove(payload.id)
                        if (incomingFilePayloads.containsKey(payload.id) &&
                            (!completedIncomingFiles.contains(payload.id) || !incomingAttachmentMetadata.containsKey(payload.id))
                        ) {
                            Log.w(TAG, "Discarding incomplete photo payload ${payload.id} from $endpointId")
                            discardIncomingFilePayload(payload.id)
                            incomingAttachmentMetadata.remove(payload.id)
                            completedIncomingFiles.remove(payload.id)
                            schedulePeerSync(endpointId)
                        }
                    }
                    tryCompleteIncomingFile(payload.id)
                }
                else -> {
                    Log.w(TAG, "Ignoring unsupported Nearby payload type ${payload.type}")
                    runCatching { payload.close() }
                }
            }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            when (update.status) {
                PayloadTransferUpdate.Status.FAILURE, PayloadTransferUpdate.Status.CANCELED -> {
                    statusHint = "A message or photo transfer failed. Retrying sync…"
                    Log.w(TAG, "Payload transfer failed for $endpointId (payload ${update.payloadId}, status ${update.status})")
                    updatePeerCount()
                    incomingFileTimeoutJobs.remove(update.payloadId)?.cancel()
                    discardIncomingFilePayload(update.payloadId)
                    outgoingFilePayloads.remove(update.payloadId)?.let { runCatching { it.close() } }
                    outgoingFileEndpoints.remove(update.payloadId)
                    incomingAttachmentMetadata.remove(update.payloadId)
                    completedIncomingFiles.remove(update.payloadId)
                    schedulePeerSync(endpointId)
                }
                PayloadTransferUpdate.Status.SUCCESS -> {
                    Log.d(TAG, "Payload ${update.payloadId} delivered to/from $endpointId")
                    val outgoingFile = outgoingFilePayloads.remove(update.payloadId)
                    if (outgoingFile != null) {
                        runCatching { outgoingFile.close() }
                        outgoingFileEndpoints.remove(update.payloadId)
                    } else if (incomingFilePayloads.containsKey(update.payloadId) ||
                        incomingAttachmentMetadata.containsKey(update.payloadId)
                    ) {
                        completedIncomingFiles.add(update.payloadId)
                        tryCompleteIncomingFile(update.payloadId)
                    } else {
                        // Do not assume callback ordering. This may be an incoming FILE
                        // whose onPayloadReceived callback has not reached us yet, or a
                        // BYTES payload. The short TTL and size cap keep this cache small.
                        rememberRecentSuccess(update.payloadId)
                    }
                }
            }
        }
    }

    private fun sendInitialSync(endpointId: String) {
        serviceScope.launch {
            if (!connectedEndpoints.contains(endpointId)) return@launch
            try {
                val (packets, history) = initialSyncPackets()
                // Pace small frames so the Nearby queue is not flooded during a
                // newly-established link. Message history is always sent first.
                for (packet in packets) {
                    if (!connectedEndpoints.contains(endpointId)) return@launch
                    sendBytes(endpointId, packet)
                    delay(PACKET_PACING_MS)
                }
                for (message in history) {
                    val id = message.attachmentId ?: continue
                    if (!message.attachmentReady) continue
                    if (!connectedEndpoints.contains(endpointId)) return@launch
                    sendStoredAttachment(
                        endpointId,
                        id,
                        message.attachmentType ?: AttachmentStore.IMAGE_MIME,
                        message.hopsLeft
                    )
                    delay(ATTACHMENT_PACING_MS)
                }
            } catch (error: Exception) {
                Log.e(TAG, "Initial history sync failed for $endpointId", error)
                statusHint = "History sync failed: ${describeError(error)}"
                updatePeerCount()
                schedulePeerSync(endpointId)
            }
        }
    }

    private fun schedulePeerSync(endpointId: String) {
        if (!connectedEndpoints.contains(endpointId) || syncRetryJobs[endpointId]?.isActive == true) return
        val attempts = syncRetryCounts[endpointId] ?: 0
        if (attempts >= MAX_SYNC_RETRIES) {
            Log.w(TAG, "Giving up automatic sync retry for $endpointId after $attempts attempts")
            return
        }
        syncRetryCounts[endpointId] = attempts + 1
        syncRetryJobs[endpointId] = serviceScope.launch {
            delay(SYNC_RETRY_DELAY_MS * (attempts + 1))
            syncRetryJobs.remove(endpointId)
            if (connectedEndpoints.contains(endpointId)) {
                Log.i(TAG, "Retrying retained Meshline history to $endpointId (attempt ${attempts + 1})")
                sendInitialSync(endpointId)
            }
        }
    }

    private suspend fun initialSyncPackets(): Pair<List<ByteArray>, List<MessageEntity>> {
        val packets = ArrayList<ByteArray>()
        val storedHistory = AppGraph.repository.latestMessages(SYNC_HISTORY_LIMIT)
        val history = storedHistory.map { message ->
            val attachmentId = message.attachmentId
            if (attachmentId != null && !message.attachmentReady && AttachmentStore.exists(this, attachmentId)) {
                AppGraph.repository.markAttachmentReady(attachmentId)
                message.copy(attachmentReady = true)
            } else message
        }

        // Put messages first. Profile/deletion metadata is useful, but should never
        // make a newly connected user's chat appear empty while a long catch-up runs.
        history.chunked(SYNC_MESSAGES_PER_PACKET).forEach { packets += MeshProtocol.encodeSync(it) }
        packets += profileSyncPackets()
        AppGraph.repository.allDeletedMessagesNewestFirst(SYNC_DELETE_LIMIT)
            .asReversed()
            .chunked(SYNC_DELETE_BATCH_SIZE)
            .forEach { packets += MeshProtocol.encodeDeletes(it) }
        return packets to history
    }

    private suspend fun profileSyncPackets(): List<ByteArray> {
        val known = AppGraph.repository.allProfiles().take(SYNC_PROFILE_LIMIT)
            .associateBy { it.userId }.toMutableMap()
        AppGraph.profileStore.getProfile()?.toEntity()?.let { known[it.userId] = it }
        return known.values.toList().chunked(PROFILE_SYNC_BATCH_SIZE).map(MeshProtocol::encodeProfiles)
    }

    private fun broadcastPacket(packet: ByteArray, excludeEndpointId: String? = null) {
        if (packet.isEmpty() || packet.size > MAX_BYTES_PAYLOAD) {
            Log.w(TAG, "Not sending invalid packet size ${packet.size}")
            return
        }
        connectedEndpoints.toList()
            .filter { it != excludeEndpointId }
            .forEach { sendBytes(it, packet) }
    }

    private fun sendBytes(endpointId: String, bytes: ByteArray) {
        if (!connectedEndpoints.contains(endpointId)) return
        if (bytes.isEmpty() || bytes.size > MAX_BYTES_PAYLOAD) {
            Log.w(TAG, "Payload exceeds Nearby byte limit: ${bytes.size}")
            return
        }
        try {
            connectionsClient.sendPayload(endpointId, Payload.fromBytes(bytes.copyOf()))
                .addOnSuccessListener {
                    Log.d(TAG, "Queued ${bytes.size}-byte packet for $endpointId")
                }
                .addOnFailureListener { error ->
                    Log.e(TAG, "Could not queue payload for $endpointId: ${describeError(error)}", error)
                    statusHint = "Nearby send failed; saved history will retry (${describeError(error)})"
                    updatePeerCount()
                    schedulePeerSync(endpointId)
                }
        } catch (error: Exception) {
            Log.e(TAG, "sendPayload threw for $endpointId", error)
            statusHint = "Nearby send failed; saved history will retry (${describeError(error)})"
            updatePeerCount()
            schedulePeerSync(endpointId)
        }
    }

    private fun broadcastStoredAttachment(attachmentId: String, mimeType: String, hopsLeft: Int) {
        if (mimeType != AttachmentStore.IMAGE_MIME) return
        serviceScope.launch {
            val file = AttachmentStore.fileForSending(this@BleMeshService, attachmentId) ?: run {
                Log.w(TAG, "Local attachment is missing: $attachmentId")
                return@launch
            }
            connectedEndpoints.toList().forEach { endpointId ->
                if (connectedEndpoints.contains(endpointId)) {
                    sendStoredAttachment(endpointId, attachmentId, mimeType, hopsLeft)
                    delay(ATTACHMENT_PACING_MS)
                }
            }
        }
    }

    private fun sendStoredAttachment(
        endpointId: String,
        attachmentId: String,
        mimeType: String,
        hopsLeft: Int
    ) {
        if (!connectedEndpoints.contains(endpointId) || mimeType != AttachmentStore.IMAGE_MIME) return
        val missingFilePermission = requiredFilePermissions().any { permission ->
            ContextCompat.checkSelfPermission(this, permission) != PackageManager.PERMISSION_GRANTED
        }
        if (missingFilePermission) {
            statusHint = "Photo permission is missing on this Android version · text chat remains available"
            updatePeerCount()
            return
        }
        val file = AttachmentStore.fileForSending(this, attachmentId) ?: run {
            Log.w(TAG, "Local attachment is missing: $attachmentId")
            return
        }
        var filePayloadForCleanup: Payload? = null
        try {
            Log.i(TAG, "Queueing photo $attachmentId (${file.length()} bytes) for $endpointId")
            // Nearby FILE payloads are designed for photos. The tiny BYTES metadata
            // packet carries the file-payload ID, so the receiver can match them even
            // though Nearby does not guarantee ordering across BYTES and FILE types.
            val filePayload = Payload.fromFile(file)
            filePayloadForCleanup = filePayload
            filePayload.setFileName("meshline-$attachmentId.jpg")
            filePayload.setSensitive(true)
            outgoingFilePayloads[filePayload.id] = filePayload
            outgoingFileEndpoints[filePayload.id] = endpointId
            val metadata = encodeAttachmentMetadata(
                payloadId = filePayload.id,
                attachmentId = attachmentId,
                mimeType = mimeType,
                hopsLeft = hopsLeft
            )
            if (metadata == null) {
                outgoingFilePayloads.remove(filePayload.id)
                outgoingFileEndpoints.remove(filePayload.id)
                filePayload.close()
                return
            }
            connectionsClient.sendPayload(endpointId, Payload.fromBytes(metadata))
                .addOnFailureListener { error ->
                    Log.e(TAG, "Could not queue photo metadata for $endpointId: ${describeError(error)}", error)
                    schedulePeerSync(endpointId)
                }
            connectionsClient.sendPayload(endpointId, filePayload)
                .addOnFailureListener { error ->
                    outgoingFilePayloads.remove(filePayload.id)?.let { runCatching { it.close() } }
                    outgoingFileEndpoints.remove(filePayload.id)
                    Log.e(TAG, "Could not queue photo file for $endpointId: ${describeError(error)}", error)
                    schedulePeerSync(endpointId)
                }
        } catch (error: Exception) {
            filePayloadForCleanup?.let { payload ->
                outgoingFilePayloads.remove(payload.id)
                outgoingFileEndpoints.remove(payload.id)
                runCatching { payload.close() }
            }
            Log.e(TAG, "Could not send photo $attachmentId to $endpointId", error)
            schedulePeerSync(endpointId)
        }
    }

    private data class PendingAttachmentMetadata(
        val attachmentId: String,
        val mimeType: String,
        val hopsLeft: Int,
        val sourceEndpointId: String
    )

    private fun encodeAttachmentMetadata(
        payloadId: Long,
        attachmentId: String,
        mimeType: String,
        hopsLeft: Int
    ): ByteArray? = runCatching {
        require(attachmentId.matches(Regex("^[a-fA-F0-9-]{36}$")))
        require(mimeType == AttachmentStore.IMAGE_MIME)
        ByteArrayOutputStream(96).also { output ->
            DataOutputStream(output).use { data ->
                data.write(ATTACHMENT_MAGIC)
                data.writeLong(payloadId)
                data.writeUTF(attachmentId)
                data.writeByte(hopsLeft.coerceIn(0, DEFAULT_HOPS))
                data.writeUTF(mimeType)
            }
        }.toByteArray()
    }.getOrNull()

    private fun isAttachmentMetadata(bytes: ByteArray): Boolean =
        bytes.size >= ATTACHMENT_MAGIC.size && ATTACHMENT_MAGIC.indices.all { bytes[it] == ATTACHMENT_MAGIC[it] }

    private suspend fun handleAttachmentMetadata(bytes: ByteArray, sourceEndpointId: String) {
        val parsed = runCatching {
            DataInputStream(ByteArrayInputStream(bytes)).use { input ->
                val magic = ByteArray(ATTACHMENT_MAGIC.size)
                input.readFully(magic)
                require(magic.contentEquals(ATTACHMENT_MAGIC))
                val payloadId = input.readLong()
                val attachmentId = input.readUTF()
                require(attachmentId.matches(Regex("^[a-fA-F0-9-]{36}$")))
                val hops = input.readUnsignedByte().coerceIn(0, DEFAULT_HOPS)
                val mimeType = input.readUTF()
                require(mimeType == AttachmentStore.IMAGE_MIME)
                require(input.available() == 0)
                payloadId to PendingAttachmentMetadata(attachmentId, mimeType, hops, sourceEndpointId)
            }
        }.getOrNull()
        if (parsed == null) {
            Log.w(TAG, "Rejected malformed attachment metadata from $sourceEndpointId")
            return
        }
        incomingAttachmentMetadata[parsed.first] = parsed.second
        if (consumeRecentSuccess(parsed.first)) completedIncomingFiles.add(parsed.first)
        tryCompleteIncomingFile(parsed.first)
    }

    private fun rememberRecentSuccess(payloadId: Long) {
        val now = System.currentTimeMillis()
        recentSuccessfulPayloads[payloadId] = now
        if (recentSuccessfulPayloads.size > RECENT_SUCCESS_LIMIT) {
            val cutoff = now - RECENT_SUCCESS_TTL_MS
            recentSuccessfulPayloads.entries.removeAll { it.value < cutoff }
            if (recentSuccessfulPayloads.size > RECENT_SUCCESS_LIMIT) {
                recentSuccessfulPayloads.keys.take(recentSuccessfulPayloads.size - RECENT_SUCCESS_LIMIT)
                    .forEach(recentSuccessfulPayloads::remove)
            }
        }
    }

    private fun consumeRecentSuccess(payloadId: Long): Boolean {
        val completedAt = recentSuccessfulPayloads.remove(payloadId) ?: return false
        return System.currentTimeMillis() - completedAt <= RECENT_SUCCESS_TTL_MS
    }

    private fun tryCompleteIncomingFile(payloadId: Long) {
        if (!completedIncomingFiles.contains(payloadId)) return
        val payload = incomingFilePayloads[payloadId] ?: return
        val metadata = incomingAttachmentMetadata[payloadId] ?: return
        if (!processingAttachmentPayloads.add(payloadId)) return
        incomingFileTimeoutJobs.remove(payloadId)?.cancel()
        if (!processingAttachments.add(metadata.attachmentId)) {
            processingAttachmentPayloads.remove(payloadId)
            discardIncomingFilePayload(payloadId)
            incomingAttachmentMetadata.remove(payloadId)
            completedIncomingFiles.remove(payloadId)
            return
        }

        serviceScope.launch {
            var incomingUri: android.net.Uri? = null
            try {
                if (AttachmentStore.exists(this@BleMeshService, metadata.attachmentId)) {
                    AppGraph.repository.markAttachmentReady(metadata.attachmentId)
                    Log.d(TAG, "Photo ${metadata.attachmentId} already exists; marked message ready")
                    return@launch
                }
                val receivedUri = payload.asFile()?.asUri()
                    ?: error("Nearby did not provide the received photo URI")
                incomingUri = receivedUri
                val input = contentResolver.openInputStream(receivedUri)
                    ?: error("Could not open the received photo")
                val bytes = input.use { stream ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= AttachmentStore.MAX_IMAGE_BYTES) { "Received photo exceeds the allowed size" }
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                }
                require(bytes.isNotEmpty()) { "Received photo was empty" }

                if (!AttachmentStore.exists(this@BleMeshService, metadata.attachmentId)) {
                    check(AttachmentStore.saveBytes(this@BleMeshService, metadata.attachmentId, metadata.mimeType, bytes)) {
                        "Could not save received photo"
                    }
                    AppGraph.repository.markAttachmentReady(metadata.attachmentId)
                    Log.i(TAG, "Saved received photo ${metadata.attachmentId} (${bytes.size} bytes)")
                    if (metadata.hopsLeft > 0) {
                        connectedEndpoints.toList()
                            .filter { it != metadata.sourceEndpointId }
                            .forEach { peer ->
                                sendStoredAttachment(peer, metadata.attachmentId, metadata.mimeType, metadata.hopsLeft - 1)
                            }
                    }
                } else {
                    AppGraph.repository.markAttachmentReady(metadata.attachmentId)
                    Log.d(TAG, "Photo ${metadata.attachmentId} already exists; marked message ready")
                }
            } catch (error: Exception) {
                Log.e(TAG, "Could not process received photo ${metadata.attachmentId}", error)
                statusHint = "Photo transfer failed: ${error.localizedMessage ?: error.javaClass.simpleName}"
                updatePeerCount()
                schedulePeerSync(metadata.sourceEndpointId)
            } finally {
                processingAttachments.remove(metadata.attachmentId)
                processingAttachmentPayloads.remove(payloadId)
                incomingFileTimeoutJobs.remove(payloadId)?.cancel()
                incomingFilePayloads.remove(payloadId)?.let { runCatching { it.close() } }
                incomingFileEndpoints.remove(payloadId)
                incomingAttachmentMetadata.remove(payloadId)
                completedIncomingFiles.remove(payloadId)
                incomingUri?.let { uri -> runCatching { contentResolver.delete(uri, null, null) } }
            }
        }
    }

    private suspend fun handlePayload(payload: ByteArray, sourceEndpointId: String) {
        val decoded = MeshProtocol.decode(payload) ?: run {
            Log.w(TAG, "Could not decode Meshline packet (${payload.size} bytes) from $sourceEndpointId")
            return
        }
        val me = AppGraph.profileStore.getProfile()

        val incomingProfiles = decoded.profiles + listOfNotNull(decoded.profile)
        val changedProfiles = ArrayList<ProfileEntity>()
        for (incoming in incomingProfiles) {
            if (incoming.userId != me?.userId && AppGraph.repository.saveProfile(incoming)) {
                changedProfiles += incoming
            }
        }
        changedProfiles.chunked(PROFILE_SYNC_BATCH_SIZE).forEach { batch ->
            broadcastPacket(MeshProtocol.encodeProfiles(batch), sourceEndpointId)
        }

        decoded.deletions.forEach { incoming ->
            val forwarded = incoming.copy(hopsLeft = (incoming.hopsLeft - 1).coerceAtLeast(0))
            if (AppGraph.repository.applyRemoteDeletion(forwarded) && forwarded.hopsLeft > 0) {
                broadcastPacket(MeshProtocol.encodeDelete(forwarded), sourceEndpointId)
            }
        }

        val newlyStored = ArrayList<MessageEntity>()
        decoded.messages.forEach { incoming ->
            if (incoming.authorId == me?.userId) return@forEach
            val forwarded = incoming.copy(hopsLeft = (incoming.hopsLeft - 1).coerceAtLeast(0))
            if (AppGraph.repository.addMessage(forwarded)) {
                Log.i(TAG, "Stored incoming message ${forwarded.id} from @${forwarded.username}")
                if (forwarded.attachmentId != null && AttachmentStore.exists(this, forwarded.attachmentId)) {
                    AppGraph.repository.markAttachmentReady(forwarded.attachmentId)
                }
                newlyStored += forwarded
                if (System.currentTimeMillis() - forwarded.createdAt < NOTIFICATION_FRESHNESS_MS) {
                    postChatNotification(forwarded)
                }
            }
        }
        val relayable = newlyStored.filter { it.hopsLeft > 0 }
        if (decoded.type == "message") {
            relayable.forEach { broadcastPacket(MeshProtocol.encodeMessage(it), sourceEndpointId) }
        } else {
            relayable.chunked(SYNC_MESSAGES_PER_PACKET).forEach { batch ->
                broadcastPacket(MeshProtocol.encodeSync(batch), sourceEndpointId)
            }
        }
    }

    private fun discardIncomingFilePayload(payloadId: Long) {
        incomingFileEndpoints.remove(payloadId)
        val payload = incomingFilePayloads.remove(payloadId) ?: return
        runCatching {
            payload.asFile()?.asUri()?.let { contentResolver.delete(it, null, null) }
        }
        runCatching { payload.close() }
    }

    private fun publishLocalProfile() {
        val profile = AppGraph.profileStore.getProfile()?.toEntity() ?: return
        broadcastPacket(MeshProtocol.encodeProfile(profile))
    }

    private fun connectedPeerCount(): Int = connectedEndpoints.size

    private fun discoveredPeerCount(): Int {
        val cutoff = System.currentTimeMillis() - DISCOVERY_PEER_TTL_MS
        discoveredEndpoints.entries.removeAll { it.value < cutoff }
        return discoveredEndpoints.size
    }

    private fun updatePeerCount() {
        val connected = connectedPeerCount()
        val nearby = discoveredPeerCount()
        val status = when {
            !meshStarted -> statusHint
            statusHint.contains("failed", ignoreCase = true) || statusHint.contains("could not", ignoreCase = true) -> statusHint
            connected > 0 -> "Connected to $connected Meshline phone(s) · offline sync ready"
            nearby > 0 -> "Meshline phone detected · negotiating a data link"
            advertisingStarted && discoveryStarted -> "Discovering nearby Meshline phones"
            else -> statusHint
        }
        val active = meshStarted && (advertisingStarted || discoveryStarted || connected > 0)
        MeshRuntime.update(active, status, nearby, connected)
        updateForegroundNotification()
    }

    private fun hasTransportPermissions(context: Context): Boolean =
        requiredPermissions().all { permission ->
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(MESH_CHANNEL_ID, getString(R.string.mesh_channel_name), NotificationManager.IMPORTANCE_LOW)
        )
        manager.createNotificationChannel(
            NotificationChannel(CHAT_CHANNEL_ID, getString(R.string.chat_channel_name), NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    private fun ensureForeground() {
        if (foregroundStarted) return
        val notification = buildMeshNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                FOREGROUND_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } else {
            startForeground(FOREGROUND_NOTIFICATION_ID, notification)
        }
        foregroundStarted = true
    }

    private fun buildMeshNotification(): Notification = NotificationCompat.Builder(this, MESH_CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_meshline)
        .setContentTitle("Meshline is active")
        .setContentText(MeshRuntime.state.value.status)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setContentIntent(mainPendingIntent())
        .build()

    private fun updateForegroundNotification() {
        if (!foregroundStarted) return
        runCatching {
            getSystemService(NotificationManager::class.java)
                .notify(FOREGROUND_NOTIFICATION_ID, buildMeshNotification())
        }
    }

    private fun mainPendingIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this,
            10,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun postChatNotification(message: MessageEntity) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val manager = getSystemService(NotificationManager::class.java)
        val content = message.body.ifBlank { "Sent a photo" }
        val notification = NotificationCompat.Builder(this, CHAT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_meshline)
            .setContentTitle(message.displayName)
            .setContentText(content)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(mainPendingIntent())
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        runCatching { manager.notify(message.id.hashCode(), notification) }
    }

    private fun describeError(error: Exception): String {
        val code = (error as? ApiException)?.statusCode
        val detail = error.localizedMessage?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
        return if (code != null) "$detail (code $code)" else detail
    }

    companion object {
        private const val TAG = "MeshlineNearby"
        private const val ACTION_STOP = "com.sanchar.meshline.STOP"
        private const val ACTION_SEND_PACKET = "com.sanchar.meshline.SEND_PACKET"
        private const val ACTION_SEND_ATTACHMENT = "com.sanchar.meshline.SEND_ATTACHMENT"
        private const val ACTION_SEND_DELETE = "com.sanchar.meshline.SEND_DELETE"
        private const val ACTION_REPUBLISH_PROFILE = "com.sanchar.meshline.REPUBLISH_PROFILE"
        private const val EXTRA_PACKET = "packet"
        private const val EXTRA_ATTACHMENT_ID = "attachment_id"
        private const val EXTRA_ATTACHMENT_MIME = "attachment_mime"

        private const val FOREGROUND_NOTIFICATION_ID = 4101
        private const val MESH_CHANNEL_ID = "meshline_mesh"
        private const val CHAT_CHANNEL_ID = "meshline_chat"
        private const val ENDPOINT_PREFIX = "MESHLINE|"
        private val SERVICE_ID = "${BuildConfig.APPLICATION_ID}.mesh.v2"
        private const val MAX_CONNECTIONS = 8
        private const val MAX_BYTES_PAYLOAD = 1_047_552
        private const val NOTIFICATION_FRESHNESS_MS = 2 * 60 * 1000L
        private const val PROFILE_SYNC_BATCH_SIZE = 10
        private const val SYNC_HISTORY_LIMIT = 40
        private const val SYNC_MESSAGES_PER_PACKET = 2
        private const val SYNC_PROFILE_LIMIT = 40
        private const val SYNC_DELETE_LIMIT = 100
        private const val SYNC_DELETE_BATCH_SIZE = 20
        private const val DEFAULT_HOPS = 64
        private const val DISCOVERY_PEER_TTL_MS = 15_000L
        private const val START_RETRY_DELAY_MS = 4_000L
        private const val FALLBACK_CONNECTION_DELAY_MS = 5_500L
        private const val CONNECTION_HANDSHAKE_TIMEOUT_MS = 18_000L
        private const val INCOMING_FILE_TIMEOUT_MS = 180_000L
        private const val RECENT_SUCCESS_TTL_MS = 60_000L
        private const val RECENT_SUCCESS_LIMIT = 128
        private const val PACKET_PACING_MS = 18L
        private const val ATTACHMENT_PACING_MS = 120L
        private const val SYNC_RETRY_DELAY_MS = 1_500L
        private const val MAX_SYNC_RETRIES = 3
        private val ATTACHMENT_MAGIC = byteArrayOf(0x4d, 0x4c, 0x46, 0x31) // MLF1

        fun requiredPermissions(): List<String> = buildList {
            if (Build.VERSION.SDK_INT >= 31) {
                add(android.Manifest.permission.BLUETOOTH_SCAN)
                add(android.Manifest.permission.BLUETOOTH_ADVERTISE)
                add(android.Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                add(android.Manifest.permission.BLUETOOTH)
                add(android.Manifest.permission.BLUETOOTH_ADMIN)
            }
            if (Build.VERSION.SDK_INT <= 32) {
                add(android.Manifest.permission.ACCESS_COARSE_LOCATION)
            }
            if (Build.VERSION.SDK_INT in 29..32) {
                add(android.Manifest.permission.ACCESS_FINE_LOCATION)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                add(android.Manifest.permission.NEARBY_WIFI_DEVICES)
            }
        }.distinct()

        fun requiredFilePermissions(): List<String> = buildList {
            if (Build.VERSION.SDK_INT <= 32) add(android.Manifest.permission.READ_EXTERNAL_STORAGE)
        }

        private fun hasTransportPermissions(context: Context): Boolean =
            requiredPermissions().all { permission ->
                ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
            }

        fun start(context: Context) {
            val intent = Intent(context, BleMeshService::class.java)
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { MeshRuntime.update(false, "Allow Nearby Devices to start Meshline", 0, 0) }
        }

        fun stop(context: Context) {
            runCatching {
                context.startService(Intent(context, BleMeshService::class.java).setAction(ACTION_STOP))
            }
        }

        fun sendMessage(context: Context, message: MessageEntity) {
            if (!hasTransportPermissions(context)) {
                MeshRuntime.update(false, "Allow nearby permissions to sync saved messages", 0, 0)
                return
            }
            val intent = Intent(context, BleMeshService::class.java)
                .setAction(ACTION_SEND_PACKET)
                .putExtra(EXTRA_PACKET, MeshProtocol.encodeMessage(message))
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { MeshRuntime.update(false, "Allow nearby permissions to send messages", 0, 0) }
        }

        fun sendDeletion(context: Context, deletion: DeletedMessageEntity) {
            if (!hasTransportPermissions(context)) {
                MeshRuntime.update(false, "Allow nearby permissions to sync the deletion", 0, 0)
                return
            }
            val intent = Intent(context, BleMeshService::class.java)
                .setAction(ACTION_SEND_DELETE)
                .putExtra(EXTRA_PACKET, MeshProtocol.encodeDelete(deletion))
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { MeshRuntime.update(false, "Deletion saved locally; allow nearby permissions to sync it", 0, 0) }
        }

        fun sendAttachment(context: Context, attachmentId: String, mimeType: String) {
            if (mimeType != AttachmentStore.IMAGE_MIME) return
            val missingFilePermissions = requiredFilePermissions().filter { permission ->
                ContextCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED
            }
            if (missingFilePermissions.isNotEmpty()) {
                val current = MeshRuntime.state.value
                MeshRuntime.update(
                    current.active,
                    "Photo permission is missing on this Android version · text chat can still sync",
                    current.nearbyPeers,
                    current.connectedPeers
                )
                return
            }
            if (!hasTransportPermissions(context)) {
                MeshRuntime.update(false, "Allow nearby permissions to sync the photo", 0, 0)
                return
            }
            // Pass only a file ID through Binder. The service reads the attachment
            // from app-private storage, avoiding large Intent extras and transaction
            // buffer failures on Android.
            val intent = Intent(context, BleMeshService::class.java)
                .setAction(ACTION_SEND_ATTACHMENT)
                .putExtra(EXTRA_ATTACHMENT_ID, attachmentId)
                .putExtra(EXTRA_ATTACHMENT_MIME, mimeType)
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { MeshRuntime.update(false, "Photo saved locally; allow nearby permissions to sync it", 0, 0) }
        }

        fun publishProfile(context: Context) {
            if (!hasTransportPermissions(context)) return
            val intent = Intent(context, BleMeshService::class.java).setAction(ACTION_REPUBLISH_PROFILE)
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { MeshRuntime.update(false, "Allow nearby permissions to sync your profile", 0, 0) }
        }
    }
}
