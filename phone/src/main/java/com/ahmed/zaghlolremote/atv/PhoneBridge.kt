package com.ahmed.zaghlolremote.atv

import android.content.Context
import com.ahmed.zaghlolremote.tv.proto.RemoteDirection
import com.ahmed.zaghlolremote.tv.proto.RemoteKeyCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
 *  SESSION_LOST: the session WAS up and then died (TV closed it, no reply
 *  for 15s, write failed). The UI shows "غير متصل" + reconnect — never a
 *  stale "متصل" while the buttons do nothing.
 *  ERROR: the remote service is unreachable (TV off / service down / wrong
 *  IP) — retried when the user taps again.
 *
 * v2.0.3 — the lesson from the Sharp test: v2.0.2 reached Ready (the TV
 * sent remote_start) and then the session died silently — the remote
 * client's Disconnected event was only ever read by a dead local flag
 * inside tryRemoteConnect(), so the bridge kept reporting Ready forever
 * and every key write failed silently into a dead socket. Now the bridge
 * listens to the remote client for the WHOLE life of the session, watches
 * the TV's ~5s ping heartbeat, and reconnects (once automatically, then
 * on the user's tap). The client certificate is generated once per TV and
 * persisted (keyed by [certKey], normally the TV's discovery service name
 * so it survives IP changes), so pairing is a one-time step; later
 * reconnects go straight to the remote session.
 */
sealed class PhoneBridgeState {
    object Connecting : PhoneBridgeState()
    object Ready : PhoneBridgeState()
    object NeedsPairing : PhoneBridgeState()
    object PairingAwaitingPin : PhoneBridgeState()
    /** The session was up and then died. Auto-reconnect already tried once;
     *  the user can retry from the remote screen. */
    data class SessionLost(val message: String) : PhoneBridgeState()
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
        /** The TV pings every ~5s while the session is alive; 15s of
         *  silence (3 missed pings — the TV's own rule for dropping a
         *  client) means the session is dead. */
        private const val SILENCE_LIMIT_MS = 15000L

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
    private var watchdogJob: Job? = null

    /** True once the TV accepted our certificate (submitPin success), even
     *  if the remote session right after it failed — retry then only needs
     *  another remote attempt, not a whole new pairing code. */
    private var pairingCompleted = false

    /** One automatic reconnect per lost session; after that the user
     *  retries manually so we never loop forever on a TV that keeps
     *  dropping the session. Reset on every successful Ready. */
    private var autoReconnectDone = false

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

    /** Manual reconnect from the remote screen ("إعادة الاتصال"). */
    fun reconnect() {
        scope.launch {
            mutex.withLock {
                watchdogJob?.cancel()
                remote?.close()
                remote = null
                autoReconnectDone = false
                _state.value = PhoneBridgeState.Connecting
                if (tryRemoteConnect()) {
                    _state.value = PhoneBridgeState.Ready
                } else {
                    startPairing()
                }
            }
        }
    }

    /** Try the remote session; returns true once the TV reports remote_start.
     *  Retries once if the session came up and died immediately — the TV
     *  sometimes drops the first session right after remote_start. */
    private suspend fun tryRemoteConnect(): Boolean {
        repeat(2) { attempt ->
            if (tryRemoteConnectOnce()) return true
            if (!reachedReadyOnce) return false
            reachedReadyOnce = false
            delay(500)
        }
        return false
    }

    /** Set when a connect attempt reached Ready at least once (even if the
     *  session died right after) — distinguishes "TV dropped the session"
     *  (worth one retry) from "TV rejected the certificate" (needs pairing). */
    private var reachedReadyOnce = false

    private suspend fun tryRemoteConnectOnce(): Boolean {
        return try {
            remote?.close()
            val client = AtvRemoteClient(host, getIdentity(), scope, remotePort)
            var ready = false
            client.onStateChanged = { s ->
                when (s) {
                    is AtvRemoteState.Ready -> {
                        ready = true
                        reachedReadyOnce = true
                    }
                    is AtvRemoteState.Disconnected -> {
                        ready = false
                        // A disconnect AFTER the session was up is a lost
                        // session — but only if this is still the live
                        // client (a replaced/closed client must not fire).
                        // During the connect window the state is Connecting,
                        // so this only fires once we are actually Ready.
                        if (client === remote) {
                            onRemoteSessionLost(client, s.reason)
                        }
                    }
                    else -> {}
                }
            }
            remote = client
            client.connect()
            val ok = withTimeoutOrNull(READY_TIMEOUT_MS) {
                while (!ready) {
                    delay(200)
                    if (_state.value is PhoneBridgeState.Error) return@withTimeoutOrNull false
                }
                true
            } ?: false
            if (ok) {
                autoReconnectDone = false
                startWatchdog(client)
            }
            ok
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Watch the TV's ~5s ping heartbeat. If nothing arrives for 15s the
     * session is dead even though the socket still looks open — report it
     * instead of leaving the UI on a stale "متصل".
     */
    private fun startWatchdog(client: AtvRemoteClient) {
        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            while (client === remote) {
                delay(2000)
                if (client !== remote) break
                if (_state.value is PhoneBridgeState.Ready) {
                    val silentMs = System.currentTimeMillis() - client.lastRxMillis()
                    if (silentMs > SILENCE_LIMIT_MS) {
                        onRemoteSessionLost(client, "لا يوجد رد من الشاشة")
                        break
                    }
                }
            }
        }
    }

    /** The live session died. One automatic reconnect, then stop and let
     *  the user retry manually — never loop forever. */
    private fun onRemoteSessionLost(client: AtvRemoteClient, reason: String) {
        scope.launch {
            mutex.withLock {
                if (client !== remote) return@withLock
                if (_state.value !is PhoneBridgeState.Ready) return@withLock
                _state.value = PhoneBridgeState.SessionLost(reason)
                if (!autoReconnectDone) {
                    autoReconnectDone = true
                    _state.value = PhoneBridgeState.Connecting
                    if (tryRemoteConnect()) {
                        _state.value = PhoneBridgeState.Ready
                    } else {
                        _state.value = PhoneBridgeState.SessionLost("انقطع الاتصال بالشاشة")
                    }
                }
            }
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
                watchdogJob?.cancel()
                remote?.close()
                remote = null
                pairing?.close()
                pairing = null
                identity = null
                pairingCompleted = false
                autoReconnectDone = false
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
            if (client.sendKey(code, RemoteDirection.SHORT)) {
                true to ""
            } else {
                // The write failed — the session is dead. Kick off the
                // reconnect in the background and say so, instead of
                // silently doing nothing.
                onRemoteSessionLost(client, "تعذر إرسال الأمر للشاشة")
                false to "تعذر إرسال الأمر — بيحاول يعيد الاتصال…"
            }
        } catch (e: Exception) {
            false to (e.message ?: "خطأ أثناء الإرسال")
        }
    }

    fun sendText(text: String): Pair<Boolean, String> {
        val client = remote
        if (!isReady || client == null) return false to "الريموت مش متصل بالشاشة"
        if (text.isEmpty()) return false to "لا يوجد نص"
        return try {
            if (client.sendText(text)) {
                true to ""
            } else {
                onRemoteSessionLost(client, "تعذر إرسال النص للشاشة")
                false to "تعذر إرسال النص — بيحاول يعيد الاتصال…"
            }
        } catch (e: Exception) {
            false to (e.message ?: "خطأ أثناء الإرسال")
        }
    }

    fun launchApp(packageName: String): Pair<Boolean, String> {
        val client = remote
        if (!isReady || client == null) return false to "الريموت مش متصل بالشاشة"
        if (packageName.isEmpty()) return false to "لا توجد حزمة"
        return try {
            if (client.launchApp(packageName)) {
                true to ""
            } else {
                onRemoteSessionLost(client, "تعذر تشغيل التطبيق")
                false to "تعذر تشغيل التطبيق — بيحاول يعيد الاتصال…"
            }
        } catch (e: Exception) {
            false to (e.message ?: "خطأ أثناء الإرسال")
        }
    }

    fun close() {
        watchdogJob?.cancel()
        remote?.close()
        pairing?.close()
    }
}
