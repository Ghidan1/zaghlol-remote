package com.ahmed.zaghlolremote.tv

import android.content.Context
import com.ahmed.zaghlolremote.tv.proto.RemoteDirection
import com.ahmed.zaghlolremote.tv.proto.RemoteKeyCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Orchestrates the Android TV Remote Service v2 connection to the TV itself
 * over localhost (127.0.0.1): remote session on 6466, pairing on 6467.
 *
 * States:
 *  CONNECTING -> READY: remote session is up, commands flow.
 *  NEEDS_PAIRING -> PAIRING_AWAITING_PIN: not paired yet (or the TV forgot
 *  our certificate); the pairing handshake is running and the TV shows a
 *  6-digit code on screen. submitPin() completes it, then we reconnect.
 *  ERROR: the remote service is unreachable (TV off / service down) —
 *  retried automatically.
 *
 * The client certificate is generated once and persisted, so pairing is a
 * one-time step; later reconnects go straight to the remote session.
 */
sealed class BridgeState {
    object Connecting : BridgeState()
    object Ready : BridgeState()
    object NeedsPairing : BridgeState()
    object PairingAwaitingPin : BridgeState()
    data class Error(val message: String) : BridgeState()
}

class AtvBridge(private val context: Context) {

    companion object {
        const val HOST = "127.0.0.1"
        const val REMOTE_PORT = 6466
        const val PAIRING_PORT = 6467
        private const val READY_TIMEOUT_MS = 8000L
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val mutex = Mutex()

    private val _state = MutableStateFlow<BridgeState>(BridgeState.Connecting)
    val state: StateFlow<BridgeState> = _state.asStateFlow()

    private val _pairingError = MutableStateFlow<String?>(null)
    val pairingError: StateFlow<String?> = _pairingError.asStateFlow()

    private var identity: ClientIdentity? = null
    private var remote: AtvRemoteClient? = null
    private var pairing: AtvPairingClient? = null

    private fun getIdentity(): ClientIdentity {
        var id = identity
        if (id == null) {
            id = AtvCertificateStore.getOrCreate(context, HOST)
            identity = id
        }
        return id
    }

    val isReady: Boolean
        get() = _state.value is BridgeState.Ready

    /** Idempotent: connect if needed, start pairing if the TV doesn't trust us yet. */
    fun ensureConnected() {
        scope.launch {
            mutex.withLock {
                when (_state.value) {
                    is BridgeState.Ready -> return@withLock
                    is BridgeState.PairingAwaitingPin -> return@withLock
                    else -> {
                        // fall through and (re)connect
                    }
                }
                _state.value = BridgeState.Connecting
                if (tryRemoteConnect()) {
                    _state.value = BridgeState.Ready
                } else {
                    startPairing()
                }
            }
        }
    }

    /** Try the remote session; returns true once the TV reports remote_start. */
    private suspend fun tryRemoteConnect(): Boolean {
        return try {
            remote?.close()
            val client = AtvRemoteClient(HOST, getIdentity(), scope, REMOTE_PORT)
            var ready = false
            client.onStateChanged = { s ->
                when (s) {
                    is AtvRemoteState.Ready -> ready = true
                    is AtvRemoteState.Disconnected -> ready = false
                    else -> {}
                }
            }
            remote = client
            client.connect()
            withTimeoutOrNull(READY_TIMEOUT_MS) {
                while (!ready) {
                    delay(200)
                    // If the socket died while waiting, stop early.
                    if (_state.value is BridgeState.Error) return@withTimeoutOrNull false
                }
                true
            } ?: false
        } catch (_: Exception) {
            false
        }
    }

    /** Run the pairing handshake; the TV shows the 6-digit code when it reaches AwaitingPin. */
    private suspend fun startPairing() {
        _state.value = BridgeState.NeedsPairing
        _pairingError.value = null
        try {
            pairing?.close()
            val p = AtvPairingClient(HOST, getIdentity(), PAIRING_PORT)
            pairing = p
            p.connect()
            when (val r = p.startPairingUntilPinShown()) {
                is AtvPairingClient.Result.AwaitingPin -> {
                    _state.value = BridgeState.PairingAwaitingPin
                }
                is AtvPairingClient.Result.Error -> {
                    _state.value = BridgeState.Error(r.message)
                }
                else -> {
                    _state.value = BridgeState.Error("فشل الاقتران")
                }
            }
        } catch (e: Exception) {
            _state.value = BridgeState.Error(e.message ?: "تعذر الوصول لخدمة الريموت")
        }
    }

    /** Submit the 6-digit code shown on the TV. On success, reconnects the remote session. */
    fun submitPin(pin: String, onResult: (Boolean, String) -> Unit) {
        scope.launch {
            mutex.withLock {
                val p = pairing
                if (p == null || _state.value !is BridgeState.PairingAwaitingPin) {
                    onResult(false, "الاقتران مش شغال دلوقتي — دوس إعادة الاقتران")
                    return@withLock
                }
                when (val r = p.submitPin(pin)) {
                    is AtvPairingClient.Result.Success -> {
                        _pairingError.value = null
                        p.close()
                        pairing = null
                        _state.value = BridgeState.Connecting
                        if (tryRemoteConnect()) {
                            _state.value = BridgeState.Ready
                            onResult(true, "تم الاقتران ✓ الريموت جاهز")
                        } else {
                            _state.value = BridgeState.Error("تم الاقتران بس الاتصال فشل — حاول تاني")
                            onResult(false, "تم الاقتران بس الاتصال فشل")
                        }
                    }
                    is AtvPairingClient.Result.Error -> {
                        _pairingError.value = r.message
                        onResult(false, r.message)
                    }
                    else -> onResult(false, "خطأ غير متوقع")
                }
            }
        }
    }

    /** Forget the stored certificate and start pairing from scratch. */
    fun resetPairing() {
        scope.launch {
            mutex.withLock {
                remote?.close()
                remote = null
                pairing?.close()
                pairing = null
                identity = null
                AtvCertificateStore.clear(context, HOST)
                _pairingError.value = null
                _state.value = BridgeState.Connecting
                if (tryRemoteConnect()) {
                    _state.value = BridgeState.Ready
                } else {
                    startPairing()
                }
            }
        }
    }

    /** Restart the pairing handshake (e.g. after a failed attempt). */
    fun retryPairing() {
        scope.launch {
            mutex.withLock {
                pairing?.close()
                pairing = null
                _pairingError.value = null
                startPairing()
            }
        }
    }

    fun sendKey(keyName: String): Pair<Boolean, String> {
        val code = KEY_MAP[keyName] ?: return false to "مفتاح غير معروف: $keyName"
        val client = remote
        if (!isReady || client == null) return false to "الريموت مش متصل بالشاشة"
        return try {
            client.sendKey(code, RemoteDirection.SHORT)
            true to ""
        } catch (e: Exception) {
            false to (e.message ?: "خطأ أثناء الإرسال")
        }
    }

    fun sendText(text: String): Pair<Boolean, String> {
        val client = remote
        if (!isReady || client == null) return false to "الريموت مش متصل بالشاشة"
        if (text.isEmpty()) return false to "لا يوجد نص"
        return try {
            client.sendText(text)
            true to ""
        } catch (e: Exception) {
            false to (e.message ?: "خطأ أثناء الإرسال")
        }
    }

    fun launchApp(packageName: String): Pair<Boolean, String> {
        val client = remote
        if (!isReady || client == null) return false to "الريموت مش متصل بالشاشة"
        if (packageName.isEmpty()) return false to "لا توجد حزمة"
        return try {
            client.launchApp(packageName)
            true to ""
        } catch (e: Exception) {
            false to (e.message ?: "خطأ أثناء التشغيل")
        }
    }

    fun close() {
        remote?.close()
        pairing?.close()
    }

    companion object {
        val KEY_MAP: Map<String, RemoteKeyCode> = mapOf(
            "DPAD_UP" to RemoteKeyCode.KEYCODE_DPAD_UP,
            "DPAD_DOWN" to RemoteKeyCode.KEYCODE_DPAD_DOWN,
            "DPAD_LEFT" to RemoteKeyCode.KEYCODE_DPAD_LEFT,
            "DPAD_RIGHT" to RemoteKeyCode.KEYCODE_DPAD_RIGHT,
            "DPAD_CENTER" to RemoteKeyCode.KEYCODE_DPAD_CENTER,
            "BACK" to RemoteKeyCode.KEYCODE_BACK,
            "HOME" to RemoteKeyCode.KEYCODE_HOME,
            "VOLUME_UP" to RemoteKeyCode.KEYCODE_VOLUME_UP,
            "VOLUME_DOWN" to RemoteKeyCode.KEYCODE_VOLUME_DOWN,
            "VOLUME_MUTE" to RemoteKeyCode.KEYCODE_VOLUME_MUTE,
            "POWER" to RemoteKeyCode.KEYCODE_POWER,
            "MEDIA_PLAY_PAUSE" to RemoteKeyCode.KEYCODE_MEDIA_PLAY_PAUSE,
            "MENU" to RemoteKeyCode.KEYCODE_MENU,
            "GUIDE" to RemoteKeyCode.KEYCODE_GUIDE,
            "DEL" to RemoteKeyCode.KEYCODE_DEL
        )
    }
}
