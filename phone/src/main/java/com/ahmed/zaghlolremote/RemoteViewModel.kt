package com.ahmed.zaghlolremote

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ahmed.zaghlolremote.atv.AtvCertificateStore
import com.ahmed.zaghlolremote.atv.PhoneBridge
import com.ahmed.zaghlolremote.atv.PhoneBridgeState
import com.ahmed.zaghlolremote.discovery.DiscoveredTv
import com.ahmed.zaghlolremote.discovery.TvDiscovery
import com.ahmed.zaghlolremote.store.CustomApp
import com.ahmed.zaghlolremote.store.CustomAppStore
import com.ahmed.zaghlolremote.store.PairedTv
import com.ahmed.zaghlolremote.store.PairedTvStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** One TV the user can connect to: name + LAN IP + the pairing identity key. */
data class TvTarget(
    val name: String,
    val host: String,
    val port: Int = 6466,
    val certKey: String
)

sealed class Screen {
    object Discovery : Screen()
    data class Pairing(val tv: TvTarget) : Screen()
    data class Remote(val tv: TvTarget) : Screen()
}

data class AppShortcut(val label: String, val packageName: String, val custom: Boolean)

class RemoteViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        /**
         * Curated app launcher: the official remote protocol has no
         * "list installed apps" call, so the phone app cannot show the
         * TV's real app list (the TV bridge v1.1.0 could, it reads the
         * PackageManager on the TV itself). These are well-known Android
         * TV package names; anything else goes in through "add by package
         * name" below. Shahid's documented package is net.shahid.app —
         * if the TV build uses a different one, edit it in the app.
         */
        val CURATED_APPS = listOf(
            AppShortcut("يوتيوب", "com.google.android.youtube.tv", false),
            AppShortcut("نتفليكس", "com.netflix.ninja", false),
            AppShortcut("برايم فيديو", "com.amazon.amazonvideo.livingroom", false),
            AppShortcut("ديزني+", "com.disney.disneyplus", false),
            AppShortcut("شاهد", "net.shahid.app", false),
            AppShortcut("زغلول بلاير", "com.ahmed.zaghlolplayer.tv", false)
        )

        private val IP_REGEX = Regex("^\\d{1,3}(\\.\\d{1,3}){3}\$")

        fun certKeyForService(serviceName: String): String {
            val clean = serviceName.map { c ->
                if (c.isLetterOrDigit() || c == '-' || c == '_') c else '-'
            }.joinToString("").trim('-').ifEmpty { "tv" }
            return "svc-$clean"
        }
    }

    private val appContext = application.applicationContext
    private val discovery = TvDiscovery(application)
    private val pairedStore = PairedTvStore(application)
    private val customAppStore = CustomAppStore(application)

    val discoveredTvs: StateFlow<List<DiscoveredTv>> = discovery.tvs
    val scanning: StateFlow<Boolean> = discovery.scanning

    private val _pairedTvs = MutableStateFlow<List<PairedTv>>(emptyList())
    val pairedTvs: StateFlow<List<PairedTv>> = _pairedTvs.asStateFlow()

    private val _screen = MutableStateFlow<Screen>(Screen.Discovery)
    val screen: StateFlow<Screen> = _screen.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _pinError = MutableStateFlow<String?>(null)
    val pinError: StateFlow<String?> = _pinError.asStateFlow()

    private val _customApps = MutableStateFlow<List<CustomApp>>(emptyList())
    val customApps: StateFlow<List<CustomApp>> = _customApps.asStateFlow()

    private var bridge: PhoneBridge? = null
    private var stateJob: Job? = null
    private var activeTv: TvTarget? = null

    init {
        _pairedTvs.value = pairedStore.load()
        _customApps.value = customAppStore.load()
        discovery.start()
        // Returning user: try the last-used TV straight away, in the
        // background — discovery keeps running for the list meanwhile.
        pairedStore.load().firstOrNull()?.let { last ->
            connectTo(TvTarget(last.name, last.host, 6466, last.certKey), auto = true)
        }
    }

    fun refreshDiscovery() {
        discovery.stop()
        discovery.start()
    }

    fun targetFromDiscovered(tv: DiscoveredTv): TvTarget =
        TvTarget(
            name = tv.name,
            host = tv.host,
            port = if (tv.port > 0) tv.port else 6466,
            certKey = certKeyForService(tv.name)
        )

    fun connectTo(tv: TvTarget, auto: Boolean = false) {
        stateJob?.cancel()
        bridge?.close()
        activeTv = tv
        _pinError.value = null
        if (!auto) _statusMessage.value = null
        val b = PhoneBridge(appContext, tv.host, tv.certKey, tv.port)
        bridge = b
        stateJob = viewModelScope.launch {
            b.state.collect { state ->
                when (state) {
                    is PhoneBridgeState.Ready -> {
                        pairedStore.save(
                            PairedTv(tv.name, tv.host, tv.certKey, System.currentTimeMillis())
                        )
                        pairedStore.touch(tv.certKey)
                        _pairedTvs.value = pairedStore.load()
                        _statusMessage.value = null
                        _screen.value = Screen.Remote(tv)
                    }
                    is PhoneBridgeState.PairingAwaitingPin -> {
                        _screen.value = Screen.Pairing(tv)
                    }
                    is PhoneBridgeState.Error -> {
                        _statusMessage.value = state.message
                        if (!auto && _screen.value !is Screen.Pairing) {
                            _screen.value = Screen.Discovery
                        }
                    }
                    else -> {
                        // Connecting / NeedsPairing: stay on the current screen.
                    }
                }
            }
        }
        b.ensureConnected()
    }

    /** Manual IP fallback when discovery finds nothing. */
    fun connectManualIp(rawIp: String) {
        val ip = rawIp.trim()
        if (!IP_REGEX.matches(ip)) {
            _statusMessage.value = "اكتب IP صحيح — مثال: 192.168.1.50"
            return
        }
        connectTo(TvTarget(name = ip, host = ip, certKey = "ip-$ip"))
    }

    fun submitPin(pin: String) {
        val b = bridge ?: return
        _pinError.value = null
        b.submitPin(pin) { ok, message ->
            if (ok) {
                _pinError.value = null
                // The state flow flips to Ready and moves us to Remote.
            } else {
                _pinError.value = message
            }
        }
    }

    fun retryPairing() {
        bridge?.retryPairing()
    }

    fun sendKey(keyName: String) {
        val (ok, message) = bridge?.sendKey(keyName) ?: (false to "الريموت مش متصل")
        if (!ok) _statusMessage.value = message
    }

    /** Returns true when the text was handed to the TV. */
    fun sendText(text: String): Boolean {
        val (ok, message) = bridge?.sendText(text) ?: (false to "الريموت مش متصل")
        if (!ok) _statusMessage.value = message
        return ok
    }

    fun launchApp(packageName: String) {
        val (ok, message) = bridge?.launchApp(packageName) ?: (false to "الريموت مش متصل")
        if (!ok) _statusMessage.value = message
    }

    /** Back to discovery (keeps the pairing for next time). */
    fun disconnect() {
        stateJob?.cancel()
        bridge?.close()
        bridge = null
        activeTv = null
        _screen.value = Screen.Discovery
        _pairedTvs.value = pairedStore.load()
        discovery.start()
    }

    /** Forget this TV completely: drop its pairing certificate + list entry. */
    fun forgetTv(tv: TvTarget) {
        AtvCertificateStore.clear(appContext, tv.certKey)
        pairedStore.remove(tv.certKey)
        _pairedTvs.value = pairedStore.load()
        disconnect()
    }

    fun addCustomApp(label: String, packageName: String): Boolean {
        val l = label.trim()
        val p = packageName.trim()
        if (l.isEmpty() || p.isEmpty() || !p.contains('.')) return false
        customAppStore.add(CustomApp(l, p))
        _customApps.value = customAppStore.load()
        return true
    }

    fun removeCustomApp(packageName: String) {
        customAppStore.remove(packageName)
        _customApps.value = customAppStore.load()
    }

    fun dismissStatus() {
        _statusMessage.value = null
    }

    override fun onCleared() {
        discovery.stop()
        bridge?.close()
        super.onCleared()
    }
}
