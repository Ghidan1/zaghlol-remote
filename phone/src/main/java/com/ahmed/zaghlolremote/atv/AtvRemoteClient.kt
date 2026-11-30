package com.ahmed.zaghlolremote.atv

import com.ahmed.zaghlolremote.diag.DiagLog
import com.ahmed.zaghlolremote.tv.proto.RemoteAppLinkLaunchRequest
import com.ahmed.zaghlolremote.tv.proto.RemoteConfigure
import com.ahmed.zaghlolremote.tv.proto.RemoteDeviceInfo
import com.ahmed.zaghlolremote.tv.proto.RemoteDirection
import com.ahmed.zaghlolremote.tv.proto.RemoteEditInfo
import com.ahmed.zaghlolremote.tv.proto.RemoteImeBatchEdit
import com.ahmed.zaghlolremote.tv.proto.RemoteImeObject
import com.ahmed.zaghlolremote.tv.proto.RemoteKeyCode
import com.ahmed.zaghlolremote.tv.proto.RemoteKeyInject
import com.ahmed.zaghlolremote.tv.proto.RemoteMessage
import com.ahmed.zaghlolremote.tv.proto.RemotePingRequest
import com.ahmed.zaghlolremote.tv.proto.RemotePingResponse
import com.ahmed.zaghlolremote.tv.proto.RemoteSetActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import javax.net.ssl.SSLSocket

sealed class AtvRemoteState {
    object Connecting : AtvRemoteState()
    object Ready : AtvRemoteState()
    data class Disconnected(val reason: String) : AtvRemoteState()
}

/**
 * Android TV Remote Service v2, remote-control channel (port 6466).
 * Reuses the client certificate established during pairing - the TV
 * identifies this device by that certificate, there's no separate token.
 *
 * Wire reference: tronikos/androidtvremote2 (remote.py).
 * Feature bits: PING=1 | KEY=2 | IME=4 | POWER=32 | VOLUME=64 | APP_LINK=512
 * = 615 — exactly the reference's DEFAULT (enable_ime=True in
 * androidtvremote2). 611 is only the IME-disabled variant; we implement
 * IME (text input is a requested feature), so 615 is correct.
 *
 * Text input follows the reference: RemoteImeBatchEdit with the IME
 * counters the TV reports for the currently focused text field
 * (remote_ime_key_inject / remote_ime_show_request / remote_ime_batch_edit).
 * Counters start at 0; the TV updates them when a text field gains focus.
 *
 * v2.0.3 — session liveness: the TV pings every ~5s while the session is
 * alive, so this client tracks the last received message and fails loudly
 * (Disconnected) on 20s of silence instead of hanging forever on a dead
 * socket. Every send returns whether the bytes actually went out — a
 * failed write is a lost session, never a silent no-op. The bridge owns
 * the reconnect; this client only reports the truth about the socket.
 *
 * v2.0.4 — the Sharp test showed v2.0.3 still dying right after connect
 * with every button failing, so this version stops guessing and produces
 * evidence instead:
 *  - A diagnostics log (DiagLog) records the full session timeline:
 *    TLS handshake, every message sent/received, pings sent/answered,
 *    send failures with the exception, read-loop exits. The log is
 *    shareable from the app, so the next test shows the exact death point.
 *  - The read loop no longer dies on ONE bad message: a parse/handle
 *    failure is logged and the loop carries on (the reference does the
 *    same — it logs a decode error and continues). The TV's remote_error
 *    is now recorded IN FULL instead of throwing its content away.
 *  - The client also pings the TV every 8s while the session is up: the
 *    protocol is symmetric (the TV answers ping requests with ping
 *    responses, same as we answer its), so a ping response is PROOF the
 *    session is alive — the watchdog can no longer kill a healthy but
 *    quiet session just because this TV's service doesn't ping on its own.
 *  - Replies (configure / set_active / ping) go out on the IO scope, not
 *    the read-loop thread: a blocked write must never stall the loop and
 *    leave the TV's pings unanswered (3 unanswered pings = the TV closes
 *    the session, per the reference).
 *  - IME counters now follow the reference exactly: batch_edit counters
 *    are only adopted when we don't already have them from key_inject.
 */
class AtvRemoteClient(
    private val host: String,
    private val identity: ClientIdentity,
    private val scope: CoroutineScope,
    private val port: Int = 6466
) {
    // PING | KEY | IME | POWER | VOLUME | APP_LINK (reference default, IME on)
    private val desiredFeatures = 1 or 2 or 4 or 32 or 64 or 512
    private var activeFeatures = desiredFeatures

    private var socket: SSLSocket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null
    private var readJob: Job? = null
    private var pingJob: Job? = null

    @Volatile private var imeCounter = 0
    @Volatile private var imeFieldCounter = 0
    @Volatile private var hasImeCounter = false
    @Volatile private var hasImeFieldCounter = false
    private var pingCounter = 0

    /** True once remote_start arrived and we haven't been disconnected. */
    @Volatile private var ready = false

    /** Last time ANY message arrived from the TV (ms since epoch). The TV
     *  pings every ~5s while the session is alive, so a gap of 15s+ means
     *  the session is dead even if the socket still looks open. */
    @Volatile private var lastRxMillis = 0L
    fun lastRxMillis(): Long = lastRxMillis

    /** Last time the TV answered one of OUR pings (ms since epoch). */
    @Volatile private var lastPingResponseMillis = 0L
    fun lastPingResponseMillis(): Long = lastPingResponseMillis

    /** Last error the TV itself reported (remote_error), if any — kept for
     *  diagnostics, it does not by itself kill the session. */
    @Volatile private var lastRemoteError: String? = null
    fun lastRemoteError(): String? = lastRemoteError

    var onStateChanged: ((AtvRemoteState) -> Unit)? = null

    private fun setState(s: AtvRemoteState) {
        if (s is AtvRemoteState.Ready) ready = true
        if (s is AtvRemoteState.Disconnected) ready = false
        onStateChanged?.invoke(s)
    }

    suspend fun connect() {
        setState(AtvRemoteState.Connecting)
        DiagLog.log("ريموت", "اتصال بالجلسة $host:$port — شهادة ${AtvCertificateStore.fingerprint(identity.certificate)}")
        try {
            withContext(Dispatchers.IO) {
                val sslContext = AtvCertificateStore.buildSslContext(identity)
                val s = sslContext.socketFactory.createSocket() as SSLSocket
                s.connect(InetSocketAddress(host, port), 5000)
                s.startHandshake()
                DiagLog.log("ريموت", "مصافحة TLS نجحت مع $host:$port")
                // The TV pings every ~5s while the session is alive. A read
                // that stays silent for 20s means the session is dead —
                // fail loudly instead of hanging forever on a dead socket.
                s.soTimeout = 20000
                socket = s
                input = s.inputStream
                output = s.outputStream
                lastRxMillis = System.currentTimeMillis()
                lastPingResponseMillis = 0L
                imeCounter = 0
                imeFieldCounter = 0
                hasImeCounter = false
                hasImeFieldCounter = false
            }
            readJob = scope.launch(Dispatchers.IO) { readLoop() }
            pingJob = scope.launch(Dispatchers.IO) { pingLoop() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DiagLog.log("ريموت", "فشل الاتصال بالجلسة: ${e.javaClass.simpleName}: ${e.message}")
            setState(AtvRemoteState.Disconnected(e.message ?: "خطأ في الاتصال"))
        }
    }

    /**
     * The client also pings the TV while the session is up. The protocol
     * is symmetric — the TV answers a ping request with a ping response,
     * same as we answer its — so a response is proof the session is alive.
     * Without this, a TV whose service doesn't ping on its own looks
     * exactly like a dead session, and the watchdog would kill a healthy
     * one. Every ping and every answer is logged, so the diagnostics log
     * shows definitively whether this TV pings and whether it answers.
     */
    private suspend fun pingLoop() {
        while (true) {
            delay(8000)
            if (!ready) continue
            sendPing()
        }
    }

    private fun sendPing(): Boolean {
        val n = ++pingCounter
        val msg = RemoteMessage.newBuilder()
            .setRemotePingRequest(RemotePingRequest.newBuilder().setVal1(n).build())
            .build()
        return send(msg)
    }

    private fun readLoop() {
        var consecutiveParseFailures = 0
        try {
            val stream = input ?: return
            while (true) {
                val bytes = Varint.readMessage(stream) ?: break
                lastRxMillis = System.currentTimeMillis()
                try {
                    val msg = RemoteMessage.parseFrom(bytes)
                    consecutiveParseFailures = 0
                    DiagLog.log("ريموت", "← ${describeMessage(msg)} (${bytes.size} بايت)")
                    handle(msg)
                } catch (e: Exception) {
                    // One bad message must NEVER kill the session — the
                    // reference logs a decode error and carries on. (Before
                    // v2.0.4 a single unparseable message dropped the whole
                    // session with no trace of what it was.)
                    consecutiveParseFailures++
                    DiagLog.log(
                        "ريموت",
                        "رسالة من الشاشة مش مفهومة (${bytes.size} بايت): ${e.javaClass.simpleName}: ${e.message} — تجاهلتها ($consecutiveParseFailures ورا بعض)"
                    )
                    if (consecutiveParseFailures >= 10) {
                        DiagLog.log("ريموت", "10 رسائل مش مفهومة ورا بعض — بقفل الجلسة")
                        setState(AtvRemoteState.Disconnected("رسائل غير مفهومة من الشاشة"))
                        return
                    }
                }
            }
            DiagLog.log("ريموت", "الشاشة قفلت الاتصال (EOF)")
            setState(AtvRemoteState.Disconnected("connection closed"))
        } catch (e: SocketTimeoutException) {
            // No message from the TV for 20s (it pings every ~5s, and we
            // ping it every 8s) — the session is dead.
            DiagLog.log("ريموت", "مفيش أي رسالة من الشاشة من 20 ثانية — الجلسة ماتت (timeout)")
            setState(AtvRemoteState.Disconnected("لا يوجد رد من الشاشة"))
        } catch (e: Exception) {
            DiagLog.log("ريموت", "خطأ في قراءة الجلسة: ${e.javaClass.simpleName}: ${e.message}")
            setState(AtvRemoteState.Disconnected(e.message ?: "read error"))
        }
    }

    /** Short human-readable name for a message — what the diagnostics log shows. */
    private fun describeMessage(msg: RemoteMessage): String {
        return when {
            msg.hasRemoteConfigure() -> "remote_configure"
            msg.hasRemoteSetActive() -> "remote_set_active"
            msg.hasRemoteError() -> "remote_error"
            msg.hasRemotePingRequest() -> "remote_ping_request"
            msg.hasRemotePingResponse() -> "remote_ping_response"
            msg.hasRemoteKeyInject() -> "remote_key_inject"
            msg.hasRemoteImeKeyInject() -> "remote_ime_key_inject"
            msg.hasRemoteImeBatchEdit() -> "remote_ime_batch_edit"
            msg.hasRemoteImeShowRequest() -> "remote_ime_show_request"
            msg.hasRemoteVoiceBegin() -> "remote_voice_begin"
            msg.hasRemoteStart() -> "remote_start"
            msg.hasRemoteSetVolumeLevel() -> "remote_set_volume_level"
            msg.hasRemoteAppLinkLaunchRequest() -> "remote_app_link_launch_request"
            else -> "رسالة غير معروفة"
        }
    }

    private fun handle(msg: RemoteMessage) {
        when {
            msg.hasRemoteConfigure() -> {
                val cfg = msg.remoteConfigure
                val serverCode1 = cfg.code1
                activeFeatures = desiredFeatures and serverCode1
                val info = cfg.deviceInfo
                val deviceDesc = listOfNotNull(
                    info.model.takeIf { it.isNotEmpty() }?.let { "model=$it" },
                    info.vendor.takeIf { it.isNotEmpty() }?.let { "vendor=$it" },
                    info.appVersion.takeIf { it.isNotEmpty() }?.let { "app=$it" }
                ).joinToString(" ")
                DiagLog.log("ريموت", "الشاشة بعتت configure: code1=$serverCode1 $deviceDesc — هرد بـ code1=$activeFeatures")
                val reply = RemoteMessage.newBuilder()
                    .setRemoteConfigure(
                        RemoteConfigure.newBuilder()
                            .setCode1(activeFeatures)
                            .setDeviceInfo(
                                RemoteDeviceInfo.newBuilder()
                                    .setUnknown1(1)
                                    .setUnknown2("1")
                                    .setPackageName("zaghlolremote")
                                    .setAppVersion("2.0.4")
                                    .build()
                            )
                            .build()
                    )
                    .build()
                replyAsync(reply)
            }

            msg.hasRemoteSetActive() -> {
                DiagLog.log("ريموت", "الشاشة بعتت set_active=${msg.remoteSetActive.active} — هرد بـ active=$activeFeatures")
                val reply = RemoteMessage.newBuilder()
                    .setRemoteSetActive(RemoteSetActive.newBuilder().setActive(activeFeatures).build())
                    .build()
                replyAsync(reply)
            }

            msg.hasRemoteStart() -> {
                DiagLog.log("ريموت", "الشاشة بعتت remote_start started=${msg.remoteStart.started}")
                if (msg.remoteStart.started) {
                    setState(AtvRemoteState.Ready)
                }
            }

            msg.hasRemotePingRequest() -> {
                val v = msg.remotePingRequest.val1
                val reply = RemoteMessage.newBuilder()
                    .setRemotePingResponse(
                        RemotePingResponse.newBuilder().setVal1(v).build()
                    )
                    .build()
                replyAsync(reply)
            }

            msg.hasRemotePingResponse() -> {
                // The TV answered one of OUR pings — proof the session is alive.
                lastPingResponseMillis = System.currentTimeMillis()
                DiagLog.log("ريموت", "← ping رد val1=${msg.remotePingResponse.val1} — الجلسة حية")
            }

            msg.hasRemoteSetVolumeLevel() -> {
                val vol = msg.remoteSetVolumeLevel
                DiagLog.log("ريموت", "مستوى الصوت من الشاشة: ${vol.volumeLevel}/${vol.volumeMax} كتم=${vol.volumeMuted}")
            }

            msg.hasRemoteImeKeyInject() -> {
                val inject = msg.remoteImeKeyInject
                if (inject.hasAppInfo()) {
                    imeCounter = inject.appInfo.counter
                    hasImeCounter = true
                }
                if (inject.hasTextFieldStatus()) {
                    imeFieldCounter = inject.textFieldStatus.counterField
                    hasImeFieldCounter = true
                }
            }

            msg.hasRemoteImeShowRequest() -> {
                val req = msg.remoteImeShowRequest
                if (req.hasRemoteTextFieldStatus()) {
                    imeFieldCounter = req.remoteTextFieldStatus.counterField
                    hasImeFieldCounter = true
                }
            }

            msg.hasRemoteImeBatchEdit() -> {
                // Reference rule: batch_edit counters are only adopted
                // when we don't already have them from key_inject.
                if (!hasImeCounter) imeCounter = msg.remoteImeBatchEdit.imeCounter
                if (!hasImeFieldCounter) imeFieldCounter = msg.remoteImeBatchEdit.fieldCounter
            }

            msg.hasRemoteError() -> {
                // The TV rejected something — record it IN FULL. Before
                // v2.0.4 this content was thrown away, so the one message
                // that could explain a rejected session was lost.
                val err = msg.remoteError
                val nested = if (err.hasMessage()) describeMessage(err.message) else "لا يوجد"
                lastRemoteError = "remote_error value=${err.value} nested=$nested"
                DiagLog.log("ريموت", "الشاشة أرسلت remote_error: value=${err.value} رسالة داخلية=$nested")
            }

            else -> {
                // ignore voice/app-link-response messages we don't act on
                DiagLog.log("ريموت", "رسالة غير معالجة: ${describeMessage(msg)} — تجاهلتها")
            }
        }
    }

    /**
     * Replies (configure / set_active / ping) go out on the IO scope, not
     * the read-loop thread: a blocked write must never stall the loop and
     * leave the TV's pings unanswered (3 unanswered pings = the TV closes
     * the session, per the reference).
     */
    private fun replyAsync(msg: RemoteMessage) {
        scope.launch(Dispatchers.IO) { send(msg) }
    }

    /** direction defaults to SHORT (a normal tap); use START_LONG/END_LONG for a held press. */
    fun sendKey(keyCode: RemoteKeyCode, direction: RemoteDirection = RemoteDirection.SHORT): Boolean {
        val msg = RemoteMessage.newBuilder()
            .setRemoteKeyInject(
                RemoteKeyInject.newBuilder()
                    .setKeyCode(keyCode)
                    .setDirection(direction)
                    .build()
            )
            .build()
        return send(msg)
    }

    /** Send text to the focused text field on the TV (IME batch edit, like the official app). */
    fun sendText(text: String): Boolean {
        val imeObject = RemoteImeObject.newBuilder()
            .setStart(text.length)
            .setEnd(text.length)
            .setValue(text)
            .build()
        val editInfo = RemoteEditInfo.newBuilder()
            .setInsert(1)
            .setTextFieldStatus(imeObject)
            .build()
        val batchEdit = RemoteImeBatchEdit.newBuilder()
            .setImeCounter(imeCounter)
            .setFieldCounter(imeFieldCounter)
            .addEditInfo(editInfo)
            .build()
        val msg = RemoteMessage.newBuilder()
            .setRemoteImeBatchEdit(batchEdit)
            .build()
        return send(msg)
    }

    /** Launch an app on the TV via its deep link (android-app://<package>). */
    fun launchApp(packageName: String): Boolean {
        val msg = RemoteMessage.newBuilder()
            .setRemoteAppLinkLaunchRequest(
                RemoteAppLinkLaunchRequest.newBuilder()
                    .setAppLink("android-app://$packageName")
                    .build()
            )
            .build()
        return send(msg)
    }

    /**
     * Write one message. Returns false when the write failed — the socket
     * is dead and the session is lost. Callers must treat false as a lost
     * session, never as a silent no-op.
     */
    private fun send(msg: RemoteMessage): Boolean {
        val out = output ?: run {
            DiagLog.log("ريموت", "محاولة إرسال ${describeMessage(msg)} بس مفيش سوكت — الجلسة مش مفتوحة")
            return false
        }
        return try {
            synchronized(out) {
                Varint.writeMessage(out, msg.toByteArray())
            }
            DiagLog.log("ريموت", "→ ${describeMessage(msg)}")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DiagLog.log("ريموت", "فشل إرسال ${describeMessage(msg)}: ${e.javaClass.simpleName}: ${e.message}")
            setState(AtvRemoteState.Disconnected("write error"))
            false
        }
    }

    fun close() {
        // Detach first: a deliberate close must not look like a lost
        // session to whoever was listening.
        onStateChanged = null
        ready = false
        readJob?.cancel()
        pingJob?.cancel()
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
        input = null
        output = null
        DiagLog.log("ريموت", "قفلت سوكت الجلسة")
    }
}
