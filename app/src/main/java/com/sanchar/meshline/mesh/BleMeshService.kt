package com.sanchar.meshline.mesh

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.Handler
import android.os.ParcelUuid
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.sanchar.meshline.MainActivity
import com.sanchar.meshline.R
import com.sanchar.meshline.data.AppGraph
import com.sanchar.meshline.data.ChatRepository
import com.sanchar.meshline.data.AttachmentStore
import com.sanchar.meshline.data.DeletedMessageEntity
import com.sanchar.meshline.data.MessageEntity
import com.sanchar.meshline.data.ProfileEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * BLE mesh transport. Devices discover one another with a shared service UUID and exchange
 * app-level packets over automatically-created GATT sessions. No Bluetooth pairing prompt is used.
 * Messages are stored locally and gossiped to new peers with an ID-based de-duplication check.
 */
class BleMeshService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val discoveryPruneRunnable = object : Runnable {
        override fun run() {
            pruneDiscoveredPeers()
            if (meshStarted) mainHandler.postDelayed(this, DISCOVERY_PRUNE_INTERVAL_MS)
        }
    }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var bluetoothAdapter: BluetoothAdapter? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var scanner: BluetoothLeScanner? = null
    private var gattServer: BluetoothGattServer? = null
    private var serverCharacteristic: BluetoothGattCharacteristic? = null
    private var foregroundStarted = false
    private var meshStarted = false
    private var nextTransferId = 1
    private var serverNotifyInFlight: String? = null
    private var stateReceiverRegistered = false

    private val bluetoothStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_OFF -> {
                    stopMesh()
                    MeshRuntime.update(false, "Bluetooth is off · turn it on to resume", 0)
                    updateForegroundNotification()
                }
                BluetoothAdapter.STATE_ON -> startMesh()
            }
        }
    }

    private val clientPeers = ConcurrentHashMap<String, ClientPeer>()
    private val serverPeers = ConcurrentHashMap<String, ServerPeer>()
    private val frameAssemblies = ConcurrentHashMap<String, FrameAssembly>()
    private val reconnectAfter = ConcurrentHashMap<String, Long>()
    private val discoveredPeers = ConcurrentHashMap<String, Long>()
    private val forwardedAttachments = ConcurrentHashMap.newKeySet<String>()
    private val attachmentAssemblies = ConcurrentHashMap<String, IncomingAttachment>()
    private val serverReadyQueue = ConcurrentLinkedQueue<String>()
    private val serverScheduled = ConcurrentHashMap.newKeySet<String>()

    private data class ClientPeer(
        val address: String,
        @Volatile var gatt: BluetoothGatt? = null,
        @Volatile var characteristic: BluetoothGattCharacteristic? = null,
        @Volatile var mtu: Int = DEFAULT_MTU,
        val priorityQueue: ConcurrentLinkedQueue<ByteArray> = ConcurrentLinkedQueue(),
        val queue: ConcurrentLinkedQueue<ByteArray> = ConcurrentLinkedQueue(),
        @Volatile var writing: Boolean = false
    )

    private data class ServerPeer(
        val device: BluetoothDevice,
        @Volatile var mtu: Int = DEFAULT_MTU,
        @Volatile var subscribed: Boolean = false,
        val priorityQueue: ConcurrentLinkedQueue<ByteArray> = ConcurrentLinkedQueue(),
        val queue: ConcurrentLinkedQueue<ByteArray> = ConcurrentLinkedQueue(),
        @Volatile var notifying: Boolean = false
    )

    private data class FrameAssembly(
        val total: Int,
        val chunks: Array<ByteArray?>,
        val createdAt: Long = System.currentTimeMillis()
    )

    private data class IncomingAttachment(
        val total: Int,
        val mimeType: String,
        val hopsLeft: Int,
        val chunks: Array<ByteArray?>,
        val createdAt: Long = System.currentTimeMillis()
    )

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        val manager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        bluetoothAdapter = manager.adapter
        runCatching {
            ContextCompat.registerReceiver(
                this,
                bluetoothStateReceiver,
                IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            stateReceiverRegistered = true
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
                val packet = intent.getByteArrayExtra(EXTRA_PACKET)
                if (packet != null) broadcastPacket(packet)
                if (!meshStarted) startMesh()
            }
            ACTION_SEND_ATTACHMENT -> {
                val attachmentId = intent.getStringExtra(EXTRA_ATTACHMENT_ID)
                val bytes = intent.getByteArrayExtra(EXTRA_ATTACHMENT_BYTES)
                val mimeType = intent.getStringExtra(EXTRA_ATTACHMENT_MIME) ?: AttachmentStore.IMAGE_MIME
                if (attachmentId != null && bytes != null) {
                    broadcastAttachment(attachmentId, mimeType, bytes, DEFAULT_HOPS)
                }
                if (!meshStarted) startMesh()
            }
            ACTION_SEND_DELETE -> {
                intent.getByteArrayExtra(EXTRA_PACKET)?.let { broadcastPacket(it) }
                if (!meshStarted) startMesh()
            }
            ACTION_REPUBLISH_PROFILE -> {
                if (!meshStarted) startMesh()
                publishLocalProfile()
            }
            else -> if (!meshStarted) startMesh()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopMesh()
        if (stateReceiverRegistered) runCatching { unregisterReceiver(bluetoothStateReceiver) }
        serviceScope.cancel()
        super.onDestroy()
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

    private fun startMesh() {
        if (meshStarted) return
        if (!hasBluetoothPermissions()) {
            val permissionHint = if (Build.VERSION.SDK_INT >= 31) {
                "Nearby Devices permission is required"
            } else {
                "Location permission is required for Bluetooth discovery"
            }
            MeshRuntime.update(false, permissionHint, 0)
            stopSelf()
            return
        }

        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            MeshRuntime.update(false, "Turn on Bluetooth to join the mesh", 0)
            updateForegroundNotification()
            return
        }
        if (adapter.bluetoothLeAdvertiser == null) {
            MeshRuntime.update(false, "This phone does not support BLE advertising", 0)
            updateForegroundNotification()
            return
        }

        try {
            advertiser = adapter.bluetoothLeAdvertiser
            scanner = adapter.bluetoothLeScanner
            if (scanner == null) {
                stopMesh()
                MeshRuntime.update(false, "BLE scanning is unavailable on this phone", 0)
                updateForegroundNotification()
                return
            }
            val manager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
            gattServer = manager.openGattServer(this, gattServerCallback)
            if (gattServer == null) {
                stopMesh()
                MeshRuntime.update(false, "Could not open Bluetooth GATT server", 0)
                updateForegroundNotification()
                return
            }

            val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
            val characteristic = BluetoothGattCharacteristic(
                CHARACTERISTIC_UUID,
                BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                BluetoothGattCharacteristic.PERMISSION_WRITE
            )
            characteristic.addDescriptor(
                BluetoothGattDescriptor(
                    CCCD_UUID,
                    BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
                )
            )
            service.addCharacteristic(characteristic)
            serverCharacteristic = characteristic
            meshStarted = true
            MeshRuntime.update(true, "Starting nearby discovery", 0)
            updateForegroundNotification()
            if (gattServer?.addService(service) != true) {
                stopMesh()
                MeshRuntime.update(false, "Could not register the Bluetooth mesh service", 0)
                updateForegroundNotification()
            }
        } catch (_: SecurityException) {
            stopMesh()
            MeshRuntime.update(false, "Bluetooth permission was not granted", 0)
            updateForegroundNotification()
        } catch (error: Exception) {
            stopMesh()
            MeshRuntime.update(false, "Bluetooth could not start: ${error.message ?: "unknown error"}", 0)
            updateForegroundNotification()
        }
    }

    private fun beginDiscovery() {
        try {
            val settings = AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                .setConnectable(true)
                .setTimeout(0)
                .build()
            val transportId = localTransportIdBytes()
            if (transportId == null) {
                stopMesh()
                MeshRuntime.update(false, "Create your profile before joining the mesh", 0)
                updateForegroundNotification()
                return
            }
            val advertiseData = AdvertiseData.Builder()
                .addServiceData(ParcelUuid(SERVICE_UUID), transportId)
                .setIncludeDeviceName(false)
                .build()
            advertiser?.startAdvertising(settings, advertiseData, advertiseCallback)

            // Android OEMs vary in how strictly hardware service-data filters are applied.
            // Scan without a hardware filter and validate the Meshline service UUID in Kotlin.
            val scanSettings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .setReportDelay(0)
                .build()
            scanner?.startScan(emptyList(), scanSettings, scanCallback)
            mainHandler.removeCallbacks(discoveryPruneRunnable)
            mainHandler.postDelayed(discoveryPruneRunnable, DISCOVERY_PRUNE_INTERVAL_MS)
            MeshRuntime.update(true, "Scanning for nearby Meshline phones", 0, connectedPeerCount())
            updateForegroundNotification()
        } catch (_: SecurityException) {
            stopMesh()
            MeshRuntime.update(false, "Bluetooth permission was removed", 0)
            updateForegroundNotification()
        } catch (error: Exception) {
            stopMesh()
            MeshRuntime.update(false, "Discovery could not start: ${error.message ?: "Bluetooth error"}", 0)
            updateForegroundNotification()
        }
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            updatePeerCount()
        }

        override fun onStartFailure(errorCode: Int) {
            stopMesh()
            MeshRuntime.update(false, "BLE advertising failed (code $errorCode)", 0, 0)
            updateForegroundNotification()
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            connectToPeer(result)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            results.forEach(::connectToPeer)
        }

        override fun onScanFailed(errorCode: Int) {
            stopMesh()
            MeshRuntime.update(false, "BLE scan failed (code $errorCode)", 0, 0)
            updateForegroundNotification()
        }
    }

    private fun localTransportIdBytes(): ByteArray? {
        val userId = AppGraph.profileStore.getProfile()?.userId ?: return null
        val uuid = runCatching { UUID.fromString(userId) }.getOrNull() ?: return null
        return ByteBuffer.allocate(TRANSPORT_ID_BYTES).putLong(uuid.mostSignificantBits).array()
    }

    /** Only the phone with the lower stable transport token initiates, avoiding crossed GATT links. */
    private fun shouldInitiateConnection(remoteTransportId: ByteArray): Boolean {
        if (remoteTransportId.size < TRANSPORT_ID_BYTES) return false
        val local = localTransportIdBytes() ?: return false
        for (index in 0 until TRANSPORT_ID_BYTES) {
            val localByte = local[index].toInt() and 0xff
            val remoteByte = remoteTransportId[index].toInt() and 0xff
            if (localByte != remoteByte) return localByte < remoteByte
        }
        return false
    }

    private fun connectToPeer(result: ScanResult) {
        val device = result.device
        val remoteTransportId = result.scanRecord?.getServiceData(ParcelUuid(SERVICE_UUID)) ?: return
        val address = runCatching { device.address }.getOrNull() ?: return
        if (address.isBlank()) return
        val wasNewlyDiscovered = discoveredPeers.put(address, System.currentTimeMillis()) == null
        if (wasNewlyDiscovered) updatePeerCount()
        if (!shouldInitiateConnection(remoteTransportId)) return
        if (clientPeers.containsKey(address) || serverPeers.containsKey(address)) return
        val now = System.currentTimeMillis()
        if (reconnectAfter.size > MAX_RETRY_ENTRIES) {
            reconnectAfter.entries.removeAll { it.value <= now }
        }
        if ((reconnectAfter[address] ?: 0L) > now) return
        if (clientPeers.size >= MAX_CLIENT_CONNECTIONS) return

        val peer = ClientPeer(address = address)
        clientPeers[address] = peer
        updatePeerCount()
        try {
            val gatt = device.connectGatt(this, false, clientGattCallback, BluetoothDevice.TRANSPORT_LE)
            if (gatt == null) {
                reconnectAfter[address] = System.currentTimeMillis() + RECONNECT_BACKOFF_MS
                clientPeers.remove(address)
                updatePeerCount()
            } else {
                peer.gatt = gatt
            }
        } catch (_: SecurityException) {
            reconnectAfter[address] = System.currentTimeMillis() + RECONNECT_BACKOFF_MS
            clientPeers.remove(address)
            updatePeerCount()
        } catch (_: Exception) {
            reconnectAfter[address] = System.currentTimeMillis() + RECONNECT_BACKOFF_MS
            clientPeers.remove(address)
            updatePeerCount()
        }
    }

    private val clientGattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            val address = runCatching { gatt.device.address }.getOrNull() ?: return
            val peer = clientPeers[address]
            if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED && peer != null) {
                reconnectAfter.remove(address)
                try {
                    if (!gatt.requestMtu(247)) gatt.discoverServices()
                } catch (_: SecurityException) {
                    closeClient(address, gatt)
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                reconnectAfter[address] = System.currentTimeMillis() + RECONNECT_BACKOFF_MS
                closeClient(address, gatt)
            }
            updatePeerCount()
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            val address = runCatching { gatt.device.address }.getOrNull() ?: return
            clientPeers[address]?.mtu = if (status == BluetoothGatt.GATT_SUCCESS) mtu else DEFAULT_MTU
            runCatching { gatt.discoverServices() }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            val address = runCatching { gatt.device.address }.getOrNull() ?: return
            val peer = clientPeers[address] ?: return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                closeClient(address, gatt)
                return
            }
            val characteristic = gatt.getService(SERVICE_UUID)?.getCharacteristic(CHARACTERISTIC_UUID)
            if (characteristic == null) {
                closeClient(address, gatt)
                return
            }
            peer.characteristic = characteristic
            try {
                if (!gatt.setCharacteristicNotification(characteristic, true)) {
                    closeClient(address, gatt)
                    return
                }
                val descriptor = characteristic.getDescriptor(CCCD_UUID)
                if (descriptor == null) {
                    closeClient(address, gatt)
                    return
                }
                if (Build.VERSION.SDK_INT >= 33) {
                    val result = gatt.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    if (result != android.bluetooth.BluetoothStatusCodes.SUCCESS) closeClient(address, gatt)
                } else {
                    @Suppress("DEPRECATION")
                    descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    @Suppress("DEPRECATION")
                    if (!gatt.writeDescriptor(descriptor)) closeClient(address, gatt)
                }
            } catch (_: SecurityException) {
                closeClient(address, gatt)
            }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (descriptor.uuid != CCCD_UUID) return
            val address = runCatching { gatt.device.address }.getOrNull() ?: return
            val peer = clientPeers[address] ?: return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                closeClient(address, gatt)
                return
            }
            sendInitialPacketsToClient(peer)
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            val address = runCatching { gatt.device.address }.getOrNull() ?: return
            val peer = clientPeers[address] ?: return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                closeClient(address, gatt)
                return
            }
            peer.writing = false
            mainHandler.post { writeNextClientFrame(peer) }
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            val value = characteristic.value ?: return
            val address = runCatching { gatt.device.address }.getOrNull() ?: return
            acceptFrame("client:$address", value, address)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            val address = runCatching { gatt.device.address }.getOrNull() ?: return
            acceptFrame("client:$address", value, address)
        }
    }

    private val gattServerCallback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            if (status == BluetoothGatt.GATT_SUCCESS) beginDiscovery()
            else {
                stopMesh()
                MeshRuntime.update(false, "Could not register the mesh Bluetooth service", 0)
                updateForegroundNotification()
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            val address = runCatching { device.address }.getOrNull() ?: return
            if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                if (serverPeers.size < MAX_SERVER_CONNECTIONS) {
                    serverPeers.putIfAbsent(address, ServerPeer(device))
                } else {
                    runCatching { gattServer?.cancelConnection(device) }
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                serverPeers.remove(address)
                serverScheduled.remove(address)
                if (serverNotifyInFlight == address) serverNotifyInFlight = null
                frameAssemblies.keys.removeAll { it.startsWith("server:$address:") }
                mainHandler.post(::pumpServerNotifications)
            }
            updatePeerCount()
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            val address = runCatching { device.address }.getOrNull() ?: return
            serverPeers[address]?.mtu = mtu
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray
        ) {
            val isCccd = descriptor.uuid == CCCD_UUID
            val success = isCccd && offset == 0 &&
                (value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ||
                    value.contentEquals(BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE))
            if (responseNeeded) {
                runCatching {
                    gattServer?.sendResponse(
                        device,
                        requestId,
                        if (success) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED,
                        0,
                        value
                    )
                }
            }
            if (!success) return
            val address = runCatching { device.address }.getOrNull() ?: return
            val peer = serverPeers[address] ?: return
            peer.subscribed = value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            if (peer.subscribed) sendInitialPacketsToServer(peer) else {
                peer.priorityQueue.clear()
                peer.queue.clear()
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray
        ) {
            val success = characteristic.uuid == CHARACTERISTIC_UUID && !preparedWrite && offset == 0
            if (responseNeeded) {
                runCatching {
                    gattServer?.sendResponse(
                        device,
                        requestId,
                        if (success) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED,
                        0,
                        null
                    )
                }
            }
            if (success) {
                val address = runCatching { device.address }.getOrNull() ?: return
                acceptFrame("server:$address", value, address)
            }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            val address = runCatching { device.address }.getOrNull() ?: return
            mainHandler.post {
                if (serverNotifyInFlight == address) serverNotifyInFlight = null
                val peer = serverPeers[address]
                if (peer != null) {
                    peer.notifying = false
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        peer.priorityQueue.clear()
                        peer.queue.clear()
                        runCatching { gattServer?.cancelConnection(device) }
                    } else if (peer.priorityQueue.isNotEmpty() || peer.queue.isNotEmpty()) {
                        scheduleServerPeer(peer)
                    }
                }
                pumpServerNotifications()
            }
        }
    }

    private fun acceptFrame(keyPrefix: String, frame: ByteArray, address: String) {
        if (frame.size < FRAME_HEADER_SIZE + 1) return
        val transferId =
            ((frame[0].toInt() and 0xff) shl 24) or
            ((frame[1].toInt() and 0xff) shl 16) or
            ((frame[2].toInt() and 0xff) shl 8) or
            (frame[3].toInt() and 0xff)
        val index = frame[4].toInt() and 0xff
        val total = frame[5].toInt() and 0xff
        if (total == 0 || total > MAX_FRAMES || index >= total) return

        val key = "$keyPrefix:$transferId"
        val now = System.currentTimeMillis()
        frameAssemblies.entries.removeAll { now - it.value.createdAt > ASSEMBLY_TTL_MS }
        val assembly = frameAssemblies.compute(key) { _, old ->
            if (old == null || old.total != total) FrameAssembly(total, arrayOfNulls(total)) else old
        } ?: return
        assembly.chunks[index] = frame.copyOfRange(FRAME_HEADER_SIZE, frame.size)
        if (assembly.chunks.all { it != null }) {
            frameAssemblies.remove(key)
            val output = ByteArrayOutputStream()
            assembly.chunks.forEach { output.write(it!!) }
            val payload = output.toByteArray()
            if (payload.size <= MAX_PACKET_BYTES) {
                serviceScope.launch { handlePayload(payload, address) }
            }
        }
    }

    private suspend fun handlePayload(payload: ByteArray, sourceAddress: String) {
        val decoded = MeshProtocol.decode(payload) ?: return
        val me = AppGraph.profileStore.getProfile()

        val incomingProfiles = decoded.profiles + listOfNotNull(decoded.profile)
        val changedProfiles = ArrayList<ProfileEntity>()
        for (incoming in incomingProfiles) {
            if (incoming.userId != me?.userId && AppGraph.repository.saveProfile(incoming)) {
                changedProfiles += incoming
            }
        }
        changedProfiles.chunked(PROFILE_SYNC_BATCH_SIZE).forEach { batch ->
            broadcastPacket(MeshProtocol.encodeProfiles(batch), sourceAddress)
        }

        decoded.deletions.forEach { incoming ->
            val forwarded = incoming.copy(hopsLeft = (incoming.hopsLeft - 1).coerceAtLeast(0))
            if (AppGraph.repository.applyRemoteDeletion(forwarded) && forwarded.hopsLeft > 0) {
                broadcastPacket(MeshProtocol.encodeDelete(forwarded), sourceAddress)
            }
        }

        val newlyStored = ArrayList<MessageEntity>()
        decoded.messages.forEach { incoming ->
            if (incoming.authorId == me?.userId) return@forEach
            val forwarded = incoming.copy(hopsLeft = (incoming.hopsLeft - 1).coerceAtLeast(0))
            val inserted = AppGraph.repository.addMessage(forwarded)
            if (inserted) {
                if (forwarded.attachmentId != null && AttachmentStore.read(this, forwarded.attachmentId) != null) {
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
            relayable.forEach { broadcastPacket(MeshProtocol.encodeMessage(it), sourceAddress) }
        } else {
            relayable.chunked(ChatRepository.SYNC_BATCH_SIZE).forEach { batch ->
                broadcastPacket(MeshProtocol.encodeSync(batch), sourceAddress)
            }
        }

        decoded.attachmentChunk?.let { handleAttachmentChunk(it, sourceAddress) }
    }

    private suspend fun handleAttachmentChunk(chunk: AttachmentChunk, sourceAddress: String) {
        if (chunk.total !in 1..MAX_ATTACHMENT_CHUNKS || chunk.index !in 0 until chunk.total) return
        if (AttachmentStore.read(this, chunk.attachmentId) != null) return

        val now = System.currentTimeMillis()
        attachmentAssemblies.entries.removeAll { now - it.value.createdAt > ATTACHMENT_ASSEMBLY_TTL_MS }
        val assembly = attachmentAssemblies.compute(chunk.attachmentId) { _, old ->
            if (old == null || old.total != chunk.total || old.mimeType != chunk.mimeType) {
                IncomingAttachment(chunk.total, chunk.mimeType, chunk.hopsLeft, arrayOfNulls(chunk.total))
            } else old
        } ?: return
        val complete = synchronized(assembly) {
            assembly.chunks[chunk.index] = chunk.bytes
            assembly.chunks.all { it != null }
        }
        if (!complete || !attachmentAssemblies.remove(chunk.attachmentId, assembly)) return

        val output = ByteArrayOutputStream()
        assembly.chunks.forEach { output.write(it!!) }
        val imageBytes = output.toByteArray()
        if (!AttachmentStore.saveBytes(this, chunk.attachmentId, assembly.mimeType, imageBytes)) return
        AppGraph.repository.markAttachmentReady(chunk.attachmentId)

        if (assembly.hopsLeft > 0 && forwardedAttachments.add(chunk.attachmentId)) {
            val nextHops = (assembly.hopsLeft - 1).coerceAtLeast(0)
            imageBytes.toList().chunked(ATTACHMENT_CHUNK_BYTES).forEachIndexed { index, bytes ->
                val packet = MeshProtocol.encodeAttachmentChunk(
                    AttachmentChunk(
                        attachmentId = chunk.attachmentId,
                        index = index,
                        total = (imageBytes.size + ATTACHMENT_CHUNK_BYTES - 1) / ATTACHMENT_CHUNK_BYTES,
                        mimeType = assembly.mimeType,
                        bytes = bytes.toByteArray(),
                        hopsLeft = nextHops
                    )
                )
                broadcastPacket(packet, sourceAddress, highPriority = false)
            }
        }
    }

    private suspend fun profileSyncPackets(): List<ByteArray> {
        val known = AppGraph.repository.allProfiles().take(SYNC_PROFILE_LIMIT)
            .associateBy { it.userId }.toMutableMap()
        AppGraph.profileStore.getProfile()?.toEntity()?.let { known[it.userId] = it }
        return known.values.toList().chunked(PROFILE_SYNC_BATCH_SIZE).map(MeshProtocol::encodeProfiles)
    }

    private suspend fun initialSyncPackets(): Pair<List<ByteArray>, List<MessageEntity>> {
        val packets = ArrayList<ByteArray>()
        packets += profileSyncPackets()
        AppGraph.repository.allDeletedMessagesNewestFirst(SYNC_DELETE_LIMIT)
            .asReversed()
            .chunked(SYNC_DELETE_BATCH_SIZE)
            .forEach { packets += MeshProtocol.encodeDeletes(it) }
        val history = AppGraph.repository.latestMessages(SYNC_HISTORY_LIMIT)
        history.chunked(ChatRepository.SYNC_BATCH_SIZE).forEach { packets += MeshProtocol.encodeSync(it) }
        return packets to history
    }

    private fun sendInitialPacketsToClient(peer: ClientPeer) {
        serviceScope.launch {
            val (packets, history) = initialSyncPackets()
            packets.forEach { enqueueClientPacket(peer, it) }
            history.filter { it.attachmentReady && it.attachmentId != null }.forEach { message ->
                enqueueClientAttachment(peer, message)
            }
        }
    }

    private fun sendInitialPacketsToServer(peer: ServerPeer) {
        serviceScope.launch {
            val (packets, history) = initialSyncPackets()
            packets.forEach { enqueueServerPacket(peer, it) }
            history.filter { it.attachmentReady && it.attachmentId != null }.forEach { message ->
                enqueueServerAttachment(peer, message)
            }
        }
    }

    private fun enqueueClientAttachment(peer: ClientPeer, message: MessageEntity) {
        val attachmentId = message.attachmentId ?: return
        val bytes = AttachmentStore.read(this, attachmentId) ?: return
        attachmentPackets(attachmentId, message.attachmentType ?: AttachmentStore.IMAGE_MIME, bytes, message.hopsLeft)
            .forEach { enqueueClientPacket(peer, it, highPriority = false) }
    }

    private fun enqueueServerAttachment(peer: ServerPeer, message: MessageEntity) {
        val attachmentId = message.attachmentId ?: return
        val bytes = AttachmentStore.read(this, attachmentId) ?: return
        attachmentPackets(attachmentId, message.attachmentType ?: AttachmentStore.IMAGE_MIME, bytes, message.hopsLeft)
            .forEach { enqueueServerPacket(peer, it, highPriority = false) }
    }

    private fun attachmentPackets(attachmentId: String, mimeType: String, bytes: ByteArray, hopsLeft: Int): List<ByteArray> {
        val pieces = bytes.toList().chunked(ATTACHMENT_CHUNK_BYTES)
        return pieces.mapIndexed { index, piece ->
            MeshProtocol.encodeAttachmentChunk(
                AttachmentChunk(
                    attachmentId = attachmentId,
                    index = index,
                    total = pieces.size,
                    mimeType = mimeType,
                    bytes = piece.toByteArray(),
                    hopsLeft = hopsLeft
                )
            )
        }
    }

    private fun broadcastAttachment(attachmentId: String, mimeType: String, bytes: ByteArray, hopsLeft: Int) {
        if (bytes.isEmpty() || bytes.size > AttachmentStore.MAX_IMAGE_BYTES) return
        attachmentPackets(attachmentId, mimeType, bytes, hopsLeft).forEach { packet ->
            broadcastPacket(packet, highPriority = false)
        }
    }

    private fun publishLocalProfile() {
        val profile = AppGraph.profileStore.getProfile()?.toEntity() ?: return
        broadcastPacket(MeshProtocol.encodeProfile(profile))
    }

    private fun broadcastPacket(
        packet: ByteArray,
        excludeAddress: String? = null,
        highPriority: Boolean = true
    ) {
        if (packet.isEmpty() || packet.size > MAX_PACKET_BYTES) return
        mainHandler.post {
            clientPeers.values.filter { it.address != excludeAddress }
                .forEach { enqueueClientPacket(it, packet, highPriority = highPriority) }
            serverPeers.values.filter { it.device.address != excludeAddress && it.subscribed }
                .forEach { enqueueServerPacket(it, packet, highPriority = highPriority) }
        }
    }

    private fun enqueueClientPacket(peer: ClientPeer, packet: ByteArray, highPriority: Boolean = false) {
        val frames = makeFrames(packet, peer.mtu) ?: return
        if (highPriority) peer.priorityQueue.addAll(frames) else peer.queue.addAll(frames)
        mainHandler.post { writeNextClientFrame(peer) }
    }

    private fun writeNextClientFrame(peer: ClientPeer) {
        if (peer.writing) return
        val gatt = peer.gatt ?: return
        val characteristic = peer.characteristic ?: return
        val next = peer.priorityQueue.poll() ?: peer.queue.poll() ?: return
        peer.writing = true
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                val result = gatt.writeCharacteristic(
                    characteristic,
                    next,
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                )
                if (result != android.bluetooth.BluetoothStatusCodes.SUCCESS) {
                    peer.writing = false
                    closeClient(peer.address, gatt)
                }
            } else {
                @Suppress("DEPRECATION")
                characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                @Suppress("DEPRECATION")
                characteristic.value = next
                @Suppress("DEPRECATION")
                if (!gatt.writeCharacteristic(characteristic)) {
                    peer.writing = false
                    closeClient(peer.address, gatt)
                }
            }
        } catch (_: SecurityException) {
            peer.writing = false
            closeClient(peer.address, gatt)
        }
    }

    private fun enqueueServerPacket(peer: ServerPeer, packet: ByteArray, highPriority: Boolean = false) {
        if (!peer.subscribed) return
        val frames = makeFrames(packet, peer.mtu) ?: return
        if (highPriority) peer.priorityQueue.addAll(frames) else peer.queue.addAll(frames)
        scheduleServerPeer(peer)
    }

    /** Fair, one-frame-at-a-time scheduling prevents a large history sync from starving live chat. */
    private fun scheduleServerPeer(peer: ServerPeer) {
        val address = peer.device.address
        if (serverScheduled.add(address)) serverReadyQueue.offer(address)
        mainHandler.post(::pumpServerNotifications)
    }

    private fun pumpServerNotifications() {
        if (serverNotifyInFlight != null) return
        while (true) {
            val address = serverReadyQueue.poll() ?: return
            serverScheduled.remove(address)
            val peer = serverPeers[address] ?: continue
            if (!peer.subscribed || peer.notifying ||
                (peer.priorityQueue.isEmpty() && peer.queue.isEmpty())
            ) continue
            notifyNextServerFrame(peer)
            return
        }
    }

    private fun notifyNextServerFrame(peer: ServerPeer) {
        if (serverNotifyInFlight != null || peer.notifying || !peer.subscribed) return
        val characteristic = serverCharacteristic ?: return
        val next = peer.priorityQueue.poll() ?: peer.queue.poll() ?: return
        peer.notifying = true
        serverNotifyInFlight = peer.device.address
        try {
            val accepted = if (Build.VERSION.SDK_INT >= 33) {
                gattServer?.notifyCharacteristicChanged(
                    peer.device,
                    characteristic,
                    false,
                    next
                ) == android.bluetooth.BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                characteristic.value = next
                @Suppress("DEPRECATION")
                gattServer?.notifyCharacteristicChanged(peer.device, characteristic, false) == true
            }
            if (!accepted) {
                peer.notifying = false
                serverNotifyInFlight = null
                peer.priorityQueue.clear()
                peer.queue.clear()
                runCatching { gattServer?.cancelConnection(peer.device) }
                serverScheduled.remove(peer.device.address)
                pumpServerNotifications()
            }
        } catch (_: SecurityException) {
            peer.notifying = false
            serverNotifyInFlight = null
            peer.priorityQueue.clear()
            peer.queue.clear()
            runCatching { gattServer?.cancelConnection(peer.device) }
            serverScheduled.remove(peer.device.address)
            pumpServerNotifications()
        }
    }

    private fun makeFrames(packet: ByteArray, mtu: Int): List<ByteArray>? {
        if (packet.isEmpty() || packet.size > MAX_PACKET_BYTES) return null
        val payloadPerFrame = (mtu - 3 - FRAME_HEADER_SIZE).coerceAtLeast(1)
        val total = (packet.size + payloadPerFrame - 1) / payloadPerFrame
        if (total !in 1..MAX_FRAMES) return null
        val transferId = synchronized(this) {
            val value = nextTransferId
            nextTransferId += 1
            value
        }
        return buildList(total) {
            var offset = 0
            for (index in 0 until total) {
                val length = minOf(payloadPerFrame, packet.size - offset)
                val frame = ByteArray(FRAME_HEADER_SIZE + length)
                frame[0] = (transferId ushr 24).toByte()
                frame[1] = (transferId ushr 16).toByte()
                frame[2] = (transferId ushr 8).toByte()
                frame[3] = transferId.toByte()
                frame[4] = index.toByte()
                frame[5] = total.toByte()
                packet.copyInto(frame, FRAME_HEADER_SIZE, offset, offset + length)
                add(frame)
                offset += length
            }
        }
    }

    private fun closeClient(address: String, gatt: BluetoothGatt) {
        reconnectAfter[address] = System.currentTimeMillis() + RECONNECT_BACKOFF_MS
        clientPeers.remove(address)
        runCatching { gatt.disconnect() }
        runCatching { gatt.close() }
        frameAssemblies.keys.removeAll { it.startsWith("client:$address:") }
        updatePeerCount()
    }

    private fun stopMesh() {
        if (!meshStarted && advertiser == null && scanner == null && gattServer == null) return
        meshStarted = false
        runCatching { scanner?.stopScan(scanCallback) }
        runCatching { advertiser?.stopAdvertising(advertiseCallback) }
        clientPeers.values.forEach { peer ->
            runCatching { peer.gatt?.disconnect() }
            runCatching { peer.gatt?.close() }
        }
        clientPeers.clear()
        serverPeers.values.forEach { peer -> runCatching { gattServer?.cancelConnection(peer.device) } }
        serverPeers.clear()
        serverReadyQueue.clear()
        serverScheduled.clear()
        runCatching { gattServer?.clearServices() }
        runCatching { gattServer?.close() }
        gattServer = null
        scanner = null
        advertiser = null
        serverCharacteristic = null
        frameAssemblies.clear()
        attachmentAssemblies.clear()
        discoveredPeers.clear()
        mainHandler.removeCallbacks(discoveryPruneRunnable)
        serverNotifyInFlight = null
        MeshRuntime.update(false, "Mesh paused", 0, 0)
        updateForegroundNotification()
    }

    private fun connectedPeerCount(): Int = (clientPeers.keys + serverPeers.keys).toSet().size

    private fun discoveredPeerCount(): Int = discoveredPeers.size

    private fun pruneDiscoveredPeers() {
        val cutoff = System.currentTimeMillis() - DISCOVERY_PEER_TTL_MS
        discoveredPeers.entries.removeAll { it.value < cutoff }
        updatePeerCount()
    }

    private fun updatePeerCount() {
        val connected = connectedPeerCount()
        MeshRuntime.update(
            meshStarted,
            if (meshStarted) {
                if (discoveredPeerCount() > 0) "Nearby Meshline phones detected" else "Scanning for nearby Meshline phones"
            } else "Mesh paused",
            discoveredPeerCount(),
            connected
        )
        updateForegroundNotification()
    }

    private fun hasBluetoothPermissions(): Boolean {
        if (Build.VERSION.SDK_INT >= 31) {
            return listOf(
                android.Manifest.permission.BLUETOOTH_SCAN,
                android.Manifest.permission.BLUETOOTH_ADVERTISE,
                android.Manifest.permission.BLUETOOTH_CONNECT
            ).all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
        }
        return ContextCompat.checkSelfPermission(
            this,
            android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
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
        val notification = buildMeshNotification()
        getSystemService(NotificationManager::class.java).notify(FOREGROUND_NOTIFICATION_ID, notification)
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
        val manager = getSystemService(NotificationManager::class.java)
        val notificationText = message.body.ifBlank { "Sent a photo" }
        val notification = NotificationCompat.Builder(this, CHAT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_meshline)
            .setContentTitle(message.displayName)
            .setContentText(notificationText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(notificationText))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(mainPendingIntent())
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        runCatching { manager.notify(message.id.hashCode(), notification) }
    }

    companion object {
        private const val ACTION_STOP = "com.sanchar.meshline.STOP"
        private const val ACTION_SEND_PACKET = "com.sanchar.meshline.SEND_PACKET"
        private const val ACTION_SEND_ATTACHMENT = "com.sanchar.meshline.SEND_ATTACHMENT"
        private const val ACTION_SEND_DELETE = "com.sanchar.meshline.SEND_DELETE"
        private const val EXTRA_ATTACHMENT_ID = "attachment_id"
        private const val EXTRA_ATTACHMENT_BYTES = "attachment_bytes"
        private const val EXTRA_ATTACHMENT_MIME = "attachment_mime"
        private const val ACTION_REPUBLISH_PROFILE = "com.sanchar.meshline.REPUBLISH_PROFILE"
        private const val EXTRA_PACKET = "packet"

        private const val FOREGROUND_NOTIFICATION_ID = 4101
        private const val MESH_CHANNEL_ID = "meshline_mesh"
        private const val CHAT_CHANNEL_ID = "meshline_chat"
        private const val DEFAULT_MTU = 23
        private const val FRAME_HEADER_SIZE = 6
        private const val MAX_FRAMES = 250
        private const val MAX_PACKET_BYTES = 3500
        private const val ASSEMBLY_TTL_MS = 30_000L
        private const val NOTIFICATION_FRESHNESS_MS = 2 * 60 * 1000L
        private const val MAX_CLIENT_CONNECTIONS = 3
        private const val MAX_SERVER_CONNECTIONS = 3
        private const val RECONNECT_BACKOFF_MS = 5_000L
        private const val PROFILE_SYNC_BATCH_SIZE = 10
        private const val TRANSPORT_ID_BYTES = 8
        private const val MAX_RETRY_ENTRIES = 512
        private const val SYNC_HISTORY_LIMIT = 40
        private const val SYNC_PROFILE_LIMIT = 40
        private const val SYNC_DELETE_LIMIT = 100
        private const val SYNC_DELETE_BATCH_SIZE = 20
        private const val ATTACHMENT_CHUNK_BYTES = 1700
        private const val MAX_ATTACHMENT_CHUNKS = 32
        private const val DEFAULT_HOPS = 64
        private const val DISCOVERY_PEER_TTL_MS = 15_000L
        private const val DISCOVERY_PRUNE_INTERVAL_MS = 5_000L
        private const val ATTACHMENT_ASSEMBLY_TTL_MS = 120_000L

        private val SERVICE_UUID: UUID = UUID.fromString("5d8b6c10-6a73-4c1a-92e5-2a6a4d455348")
        private val CHARACTERISTIC_UUID: UUID = UUID.fromString("5d8b6c11-6a73-4c1a-92e5-2a6a4d455348")
        private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        fun start(context: Context) {
            val intent = Intent(context, BleMeshService::class.java)
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { MeshRuntime.update(false, "Allow Nearby Devices to start Meshline", 0) }
        }

        fun stop(context: Context) {
            context.startService(Intent(context, BleMeshService::class.java).setAction(ACTION_STOP))
        }

        fun sendMessage(context: Context, message: MessageEntity) {
            val intent = Intent(context, BleMeshService::class.java)
                .setAction(ACTION_SEND_PACKET)
                .putExtra(EXTRA_PACKET, MeshProtocol.encodeMessage(message))
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { MeshRuntime.update(false, "Allow Nearby Devices to send messages", 0) }
        }

        fun sendDeletion(context: Context, deletion: DeletedMessageEntity) {
            val intent = Intent(context, BleMeshService::class.java)
                .setAction(ACTION_SEND_DELETE)
                .putExtra(EXTRA_PACKET, MeshProtocol.encodeDelete(deletion))
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { MeshRuntime.update(false, "Deletion saved locally; allow Nearby Devices to sync it", 0, 0) }
        }

        fun sendAttachment(context: Context, attachmentId: String, mimeType: String, bytes: ByteArray) {
            if (bytes.isEmpty() || bytes.size > AttachmentStore.MAX_IMAGE_BYTES) return
            val intent = Intent(context, BleMeshService::class.java)
                .setAction(ACTION_SEND_ATTACHMENT)
                .putExtra(EXTRA_ATTACHMENT_ID, attachmentId)
                .putExtra(EXTRA_ATTACHMENT_MIME, mimeType)
                .putExtra(EXTRA_ATTACHMENT_BYTES, bytes)
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { MeshRuntime.update(false, "Image saved locally; allow Nearby Devices to sync it", 0, 0) }
        }

        fun publishProfile(context: Context) {
            val intent = Intent(context, BleMeshService::class.java).setAction(ACTION_REPUBLISH_PROFILE)
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { MeshRuntime.update(false, "Allow Nearby Devices to sync your profile", 0, 0) }
        }
    }
}
