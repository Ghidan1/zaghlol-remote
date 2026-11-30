package com.ahmed.zaghlolremote.tv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Foreground service that keeps the remote HTTP server alive and the
 * Android TV Remote Service connection up.
 * Started by MainActivity and again on BOOT_COMPLETED so the remote
 * works without opening the app after every TV restart.
 */
class RemoteService : Service() {

    companion object {
        private const val NOTIFICATION_ID = 1
        private const val CHANNEL_ID = "zaghlol-remote"

        private val _bridgeState = MutableStateFlow<BridgeState>(BridgeState.Connecting)
        val bridgeState: StateFlow<BridgeState> = _bridgeState.asStateFlow()

        private val _pairingError = MutableStateFlow<String?>(null)
        val pairingError: StateFlow<String?> = _pairingError.asStateFlow()

        private val _serverRunning = MutableStateFlow(false)
        val serverRunning: StateFlow<Boolean> = _serverRunning.asStateFlow()

        private val _serverUrl = MutableStateFlow("")
        val serverUrl: StateFlow<String> = _serverUrl.asStateFlow()

        private val retryRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

        @Volatile
        var instance: RemoteService? = null
            private set

        fun requestRetry() {
            retryRequests.tryEmit(Unit)
        }

        fun start(context: Context) {
            val intent = Intent(context, RemoteService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private lateinit var bridge: AtvBridge
    private var server: RemoteServer? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        bridge = AtvBridge(applicationContext)
        createNotificationChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            @Suppress("DEPRECATION")
            startForeground(NOTIFICATION_ID, notification)
        }
        startServer()
        scope.launch {
            bridge.state.collect { _bridgeState.value = it }
        }
        scope.launch {
            bridge.pairingError.collect { _pairingError.value = it }
        }
        bridge.ensureConnected()
        scope.launch {
            while (true) {
                // Keep the connection alive; retry if it dropped.
                if (_bridgeState.value !is BridgeState.Ready &&
                    _bridgeState.value !is BridgeState.PairingAwaitingPin
                ) {
                    bridge.ensureConnected()
                }
                if (server == null) startServer()
                // Wait 15s, or until the UI asks for an immediate retry.
                withTimeoutOrNull(15_000) { retryRequests.first() }
            }
        }
    }

    private fun startServer() {
        try {
            val srv = RemoteServer(applicationContext, bridge, RemoteServer.PORT)
            srv.start()
            server = srv
            _serverRunning.value = true
            _serverUrl.value = srv.url()
        } catch (e: Exception) {
            _serverRunning.value = false
        }
    }

    fun submitPin(pin: String, onResult: (Boolean, String) -> Unit) {
        bridge.submitPin(pin, onResult)
    }

    fun resetPairing() {
        bridge.resetPairing()
    }

    fun retryPairing() {
        bridge.retryPairing()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "ريموت زغلول",
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = "خادم الريموت يعمل على الشبكة المحلية" }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("ريموت زغلول يعمل")
            .setContentText("افتح رابط الريموت من أي موبايل على نفس الواي فاي")
            .setOngoing(true)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onDestroy() {
        instance = null
        try {
            server?.stop()
        } catch (_: Exception) {
        }
        server = null
        bridge.close()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
