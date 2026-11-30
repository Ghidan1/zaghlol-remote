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
 * Foreground service that keeps the remote HTTP server alive.
 * Started by MainActivity and again on BOOT_COMPLETED so the remote
 * works without opening the app after every TV restart.
 */
class RemoteService : Service() {

    companion object {
        private const val NOTIFICATION_ID = 1
        private const val CHANNEL_ID = "zaghlol-remote"

        private val _adbStatus = MutableStateFlow(AdbStatus.ERROR)
        val adbStatus: StateFlow<AdbStatus> = _adbStatus.asStateFlow()

        private val _serverRunning = MutableStateFlow(false)
        val serverRunning: StateFlow<Boolean> = _serverRunning.asStateFlow()

        private val _serverUrl = MutableStateFlow("")
        val serverUrl: StateFlow<String> = _serverUrl.asStateFlow()

        private val retryRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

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
    private lateinit var adb: AdbClient
    private var server: RemoteServer? = null

    override fun onCreate() {
        super.onCreate()
        adb = AdbClient(AdbKeyStore(applicationContext))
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
            while (true) {
                try {
                    _adbStatus.value = adb.testConnection(3000)
                } catch (_: Exception) {
                    _adbStatus.value = AdbStatus.ERROR
                }
                if (server == null) startServer()
                // Wait 15s, or until the UI asks for an immediate retry.
                withTimeoutOrNull(15_000) { retryRequests.first() }
            }
        }
    }

    private fun startServer() {
        try {
            val srv = RemoteServer(applicationContext, adb, RemoteServer.PORT)
            srv.start()
            server = srv
            _serverRunning.value = true
            _serverUrl.value = srv.url()
        } catch (e: Exception) {
            _serverRunning.value = false
        }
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
        try {
            server?.stop()
        } catch (_: Exception) {
        }
        server = null
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
