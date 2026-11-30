package com.ahmed.zaghlolremote.atv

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
import com.ahmed.zaghlolremote.tv.proto.RemotePingResponse
import com.ahmed.zaghlolremote.tv.proto.RemoteSetActive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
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
 * Feature bits: PING=1 | KEY=2 | IME=4 | POWER=32 | VOLUME=64 | APP_LINK=512.
 *
 * Text input follows the reference: RemoteImeBatchEdit with the IME
 * counters the TV reports for the currently focused text field
 * (remote_ime_key_inject / remote_ime_show_request / remote_ime_batch_edit).
 * Counters start at 0; the TV updates them when a text field gains focus.
 */
class AtvRemoteClient(
    private val host: String,
    private val identity: ClientIdentity,
    private val scope: CoroutineScope,
    private val port: Int = 6466
) {
    // PING | KEY | IME | POWER | VOLUME | APP_LINK
    private val desiredFeatures = 1 or 2 or 4 or 32 or 64 or 512
    private var activeFeatures = desiredFeatures

    private lateinit var socket: SSLSocket
    private lateinit var input: InputStream
    private lateinit var output: OutputStream
    private var readJob: Job? = null

    @Volatile private var imeCounter = 0
    @Volatile private var imeFieldCounter = 0

    var onStateChanged: ((AtvRemoteState) -> Unit)? = null

    private fun setState(s: AtvRemoteState) = onStateChanged?.invoke(s)

    suspend fun connect() {
        setState(AtvRemoteState.Connecting)
        try {
            withContext(Dispatchers.IO) {
                val sslContext = AtvCertificateStore.buildSslContext(identity)
                val s = sslContext.socketFactory.createSocket() as SSLSocket
                s.connect(InetSocketAddress(host, port), 5000)
                s.startHandshake()
                socket = s
                input = s.inputStream
                output = s.outputStream
            }
            readJob = scope.launch(Dispatchers.IO) { readLoop() }
        } catch (e: Exception) {
            setState(AtvRemoteState.Disconnected(e.message ?: "خطأ في الاتصال"))
        }
    }

    private fun readLoop() {
        try {
            while (true) {
                val bytes = Varint.readMessage(input) ?: break
                val msg = RemoteMessage.parseFrom(bytes)
                handle(msg)
            }
            setState(AtvRemoteState.Disconnected("connection closed"))
        } catch (e: Exception) {
            setState(AtvRemoteState.Disconnected(e.message ?: "read error"))
        }
    }

    private fun handle(msg: RemoteMessage) {
        when {
            msg.hasRemoteConfigure() -> {
                val serverCode1 = msg.remoteConfigure.code1
                activeFeatures = desiredFeatures and serverCode1
                val reply = RemoteMessage.newBuilder()
                    .setRemoteConfigure(
                        RemoteConfigure.newBuilder()
                            .setCode1(activeFeatures)
                            .setDeviceInfo(
                                RemoteDeviceInfo.newBuilder()
                                    .setUnknown1(1)
                                    .setUnknown2("1")
                                    .setPackageName("zaghlolremote")
                                    .setAppVersion("2.0.2")
                                    .build()
                            )
                            .build()
                    )
                    .build()
                send(reply)
            }

            msg.hasRemoteSetActive() -> {
                val reply = RemoteMessage.newBuilder()
                    .setRemoteSetActive(RemoteSetActive.newBuilder().setActive(activeFeatures).build())
                    .build()
                send(reply)
            }

            msg.hasRemoteStart() -> {
                if (msg.remoteStart.started) {
                    setState(AtvRemoteState.Ready)
                }
            }

            msg.hasRemotePingRequest() -> {
                val reply = RemoteMessage.newBuilder()
                    .setRemotePingResponse(
                        RemotePingResponse.newBuilder().setVal1(msg.remotePingRequest.val1).build()
                    )
                    .build()
                send(reply)
            }

            msg.hasRemoteImeKeyInject() -> {
                val inject = msg.remoteImeKeyInject
                if (inject.hasAppInfo()) imeCounter = inject.appInfo.counter
                if (inject.hasTextFieldStatus()) imeFieldCounter = inject.textFieldStatus.counterField
            }

            msg.hasRemoteImeShowRequest() -> {
                val req = msg.remoteImeShowRequest
                if (req.hasRemoteTextFieldStatus()) {
                    imeFieldCounter = req.remoteTextFieldStatus.counterField
                }
            }

            msg.hasRemoteImeBatchEdit() -> {
                imeCounter = msg.remoteImeBatchEdit.imeCounter
                imeFieldCounter = msg.remoteImeBatchEdit.fieldCounter
            }

            else -> {
                // ignore voice/volume-info/app-link messages we don't act on
            }
        }
    }

    /** direction defaults to SHORT (a normal tap); use START_LONG/END_LONG for a held press. */
    fun sendKey(keyCode: RemoteKeyCode, direction: RemoteDirection = RemoteDirection.SHORT) {
        val msg = RemoteMessage.newBuilder()
            .setRemoteKeyInject(
                RemoteKeyInject.newBuilder()
                    .setKeyCode(keyCode)
                    .setDirection(direction)
                    .build()
            )
            .build()
        send(msg)
    }

    /** Send text to the focused text field on the TV (IME batch edit, like the official app). */
    fun sendText(text: String) {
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
        send(msg)
    }

    /** Launch an app on the TV via its deep link (android-app://<package>). */
    fun launchApp(packageName: String) {
        val msg = RemoteMessage.newBuilder()
            .setRemoteAppLinkLaunchRequest(
                RemoteAppLinkLaunchRequest.newBuilder()
                    .setAppLink("android-app://$packageName")
                    .build()
            )
            .build()
        send(msg)
    }

    private fun send(msg: RemoteMessage) {
        try {
            synchronized(output) {
                Varint.writeMessage(output, msg.toByteArray())
            }
        } catch (_: Exception) {
            setState(AtvRemoteState.Disconnected("write error"))
        }
    }

    fun close() {
        readJob?.cancel()
        try {
            socket.close()
        } catch (_: Exception) {
        }
    }
}
