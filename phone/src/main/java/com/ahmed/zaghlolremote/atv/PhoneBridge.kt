package com.ahmed.zaghlolremote.atv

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
 * Phone-side orchestrator for the Android TV Remote Service v2 connection
 * to ONE TV on the LAN (host = TV's IP address).
 *
 * Same state machine as the TV bridge in v1.1.0 (AtvBridge), adapted from
 * "connect to localhost" to "connect to the TV's LAN IP":
 *
 *  CONNECTING -> READY: remote session is up, commands flow.
 *  NEEDS_PAIRING -> PAIRING_AWAITING_PIN: not paired yet (or the TV forgot
 *  our certificate); the pairing handshake is running and the TV shows a
 *  6-digit code on screen. submitPin() completes it, then we reconnect.
 *  ERROR: the remote service is unreachable (TV off / service down / wrong
 *  IP) — retried when the user taps again.
 *
 * The client certificate is generated once per TV and persisted (keyed by
 * [certKey], normally the TV's discovery service name so it survives IP
 * changes), so pairing is a one-time step; later reconnects go straight to
 * the remote session.
 */
sealed class PhoneBridgeState {
    object Connecting : PhoneBridgeState()
    object Ready : PhoneBridgeState()
    object NeedsPairing : PhoneBridgeState()
    object PairingAwaitingPin : PhoneBridgeState()
    data class Error(val message: String) : PhoneBridgeState()
}

class PhoneBridge(
    private val context: Context,
    private val host: String,
    /** Stable key for the persisted client certificate (TV service name, or "ip-<host>"). */
    private val certKey: String,
    private val remotePort: Int = 6466,
    private val pairingPort: Int = 6467
) {

    companion object {
        private const val READY_TIMEOUT_MS = 8000L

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

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val mutex = Mutex()

    private val _state = MutableStateFlow<PhoneBridgeState>(PhoneBridgeState.Connecting)
    val state: StateFlow<PhoneBridgeState> = _state.asStateFlow()

    private val _pairingError = MutableStateFlow<String?>(null)
    val pairingError: StateFlow<String?> = _pairingError.asStateFlow()

    private var identity: ClientIdentity? = null
    private var remote: AtvRemoteClient? = null
    private var pairing: AtvPairingClient? = null

    /** True once the TV accepted our certificate (submitPin success), even
     *  if the remote session right after it failed — retry then only needs
     *  another remote attempt, not a whole new pairing code. */
    private var pairingCompleted = false

    private fun getIdentity(): ClientIdentity {
        var id = identity
        if (id == null) {
            id = AtvCertificateStore.getOrCreate(context, certKey)
            identity = id
        }
        return id
    }

    val isReady: Boolean
        get() = _state.value is PhoneBridgeState.Ready

    /** Idempotent: connect if needed, start pairing if the TV doesn't trust us yet.
     *  [skipRemoteAttempt] goes straight to pairing — for a TV this phone has
     *  never paired with, an unpaired client certificate can never open a
     *  remote session, so trying first only burns ~8 seconds staring at the
     *  discovery screen while nothing visible happens. */
    fun ensureConnected(skipRemoteAttempt: Boolean = false) {
        scope.launch {
            mutex.withLock {
                when (_state.value) {
                    is PhoneBridgeState.Ready -> return@withLock
                    is PhoneBridgeState.PairingAwaitingPin -> return@withLock
                    else -> {
                        // fall through and (re)connect
                    }
                }
                _state.value = PhoneBridgeState.Connecting
                if (!skipRemoteAttempt && tryRemoteConnect()) {
                    _state.value = PhoneBridgeState.Ready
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
            val client = AtvRemoteClient(host, getIdentity(), scope, remotePort)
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
                    if (_state.value is PhoneBridgeState.Error) return@withTimeoutOrNull false
                }
                true
            } ?: false
        } catch (_: Exception) {
            false
        }
    }

    /** Run the pairing handshake; the TV shows the 6-digit code when it reaches AwaitingPin. */
    private suspend fun startPairing() {
        _state.value = PhoneBridgeState.NeedsPairing
        _pairingError.value = null
        try {
            pairing?.close()
            val p = AtvPairingClient(host, getIdentity(), pairingPort)
            pairing = p
            p.connect()
            when (val r = p.startPairingUntilPinShown()) {
                is AtvPairingClient.Result.AwaitingPin -> {
                    _state.value = PhoneBridgeState.PairingAwaitingPin
                }
                is AtvPairingClient.Result.Error -> {
                    _state.value = PhoneBridgeState.Error(r.message)
                }
                else -> {
                    _state.value = PhoneBridgeState.Error("فشل الاقتران")
                }
            }
        } catch (e: Exception) {
            _state.value = PhoneBridgeState.Error(e.message ?: "تعذر الوصول لخدمة الريموت")
        }
    }

    /** Submit the 6-digit code shown on the TV. On success, reconnects the remote session. */
    fun submitPin(pin: String, onResult: (Boolean, String) -> Unit) {
        scope.launch {
            mutex.withLock {
                val p = pairing
                if (p == null || _state.value !is PhoneBridgeState.PairingAwaitingPin) {
                    onResult(false, "الاقتران مش شغال دلوقتي — دوس إعادة الاقتران")
                    return@withLock
                }
                when (val r = p.submitPin(pin)) {
                    is AtvPairingClient.Result.Success -> {
                        pairingCompleted = true
                        _pairingError.value = null
                        p.close()
                        pairing = null
                        _state.value = PhoneBridgeState.Connecting
                        if (tryRemoteConnect()) {
                            _state.value = PhoneBridgeState.Ready
                            onResult(true, "تم الاقتران ✓ الريموت جاهز")
                        } else {
                            _state.value = PhoneBridgeState.Error("تم الاقتران بس الاتصال فشل — حاول تاني")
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

    /** Forget the stored certificate for this TV and start pairing from scratch. */
    fun resetPairing() {
        scope.launch {
            mutex.withLock {
                remote?.close()
                remote = null
                pairing?.close()
                pairing = null
                identity = null
                pairingCompleted = false
                AtvCertificateStore.clear(context, certKey)
                _pairingError.value = null
                _state.value = PhoneBridgeState.Connecting
                if (tryRemoteConnect()) {
                    _state.value = PhoneBridgeState.Ready
                } else {
                    startPairing()
                }
            }
        }
    }

    /** Restart the pairing handshake (e.g. after a failed attempt).
     *  If pairing already succeeded and only the remote session failed,
     *  just retry the remote session instead of making the user type a
     *  brand-new code. */
    fun retryPairing() {
        scope.launch {
            mutex.withLock {
                pairing?.close()
                pairing = null
                _pairingError.value = null
                if (pairingCompleted) {
                    _state.value = PhoneBridgeState.Connecting
                    if (tryRemoteConnect()) {
                        _state.value = PhoneBridgeState.Ready
                    } else {
                        startPairing()
                    }
                } else {
                    startPairing()
                }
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
}
