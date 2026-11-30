package com.ahmed.zaghlolremote.tv

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Tiny HTTP server on the TV (port 8080) that serves the remote web UI
 * and relays commands through the official Android TV Remote Service v2
 * (the same protocol the Google TV app uses) via AtvBridge.
 *
 * Endpoints:
 *  GET  /            — the remote UI (single self-contained HTML page)
 *  GET  /api/status — {connected, state, pairingNeeded, pairingError, ip, url}
 *  GET  /api/apps   — installed leanback-launchable apps [{label, package, activity}]
 *  POST /api/key    — {"key": "DPAD_UP"|...} → remote_key_inject
 *  POST /api/text   — {"text": "..."} → IME batch edit on the focused field
 *  POST /api/app    — {"package": "..."} → app deep link launch
 *  POST /api/pair   — {"pin": "A1B2C3"} → submit the on-screen pairing code
 *  POST /api/repair — restart the pairing handshake from scratch
 *
 * Fully offline: everything runs on the home Wi-Fi, no internet needed.
 * No ADB, no developer options, no PC.
 */
class RemoteServer(
    private val context: Context,
    private val bridge: AtvBridge,
    port: Int = 8080
) : NanoHTTPD(port) {

    companion object {
        const val PORT = 8080
        val ALLOWED_KEYS = AtvBridge.KEY_MAP.keys
    }

    private val htmlBytes: ByteArray by lazy {
        context.assets.open("remote.html").readBytes()
    }

    private var appsCache: Pair<Long, JSONArray>? = null

    /** The TV's LAN IPv4 address (wlan0/eth0), or 127.0.0.1 as a fallback. */
    fun localIp(): String {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val nic = interfaces.nextElement()
                if (!nic.isUp || nic.isLoopback) continue
                val addrs = nic.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        return addr.hostAddress ?: continue
                    }
                }
            }
        } catch (_: Exception) {
        }
        return "127.0.0.1"
    }

    fun url(): String = "http://${localIp()}:$PORT"

    private fun jsonResponse(status: Response.Status, obj: JSONObject): Response {
        val resp = newFixedLengthResponse(status, "application/json", obj.toString())
        resp.addHeader("Access-Control-Allow-Origin", "*")
        resp.addHeader("Access-Control-Allow-Headers", "Content-Type")
        resp.addHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        return resp
    }

    private fun ok(extra: JSONObject.() -> Unit = {}): Response {
        val obj = JSONObject().put("ok", true)
        obj.extra()
        return jsonResponse(Response.Status.OK, obj)
    }

    private fun fail(message: String): Response {
        val obj = JSONObject().put("ok", false).put("error", message)
        return jsonResponse(Response.Status.OK, obj)
    }

    private fun listApps(): JSONArray {
        val cached = appsCache
        if (cached != null && System.currentTimeMillis() - cached.first < 60_000) {
            return cached.second
        }
        val pm: PackageManager = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        val apps = JSONArray()
        val resolved = pm.queryIntentActivities(intent, 0)
            .map { it.activityInfo }
            .sortedBy { it.loadLabel(pm).toString().lowercase() }
        for (ai in resolved) {
            val obj = JSONObject()
                .put("label", ai.loadLabel(pm).toString())
                .put("package", ai.packageName)
                .put("activity", ai.name)
            apps.put(obj)
        }
        appsCache = System.currentTimeMillis() to apps
        return apps
    }

    override fun serve(session: IHTTPSession): Response {
        if (session.method == Method.OPTIONS) {
            val resp = newFixedLengthResponse(Response.Status.OK, "text/plain", "")
            resp.addHeader("Access-Control-Allow-Origin", "*")
            resp.addHeader("Access-Control-Allow-Headers", "Content-Type")
            resp.addHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
            return resp
        }
        return try {
            when {
                session.uri == "/" && session.method == Method.GET -> {
                    val resp = newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", htmlBytes.inputStream(), htmlBytes.size.toLong())
                    resp.addHeader("Access-Control-Allow-Origin", "*")
                    resp
                }
                session.uri == "/api/status" && session.method == Method.GET -> {
                    val state = bridge.state.value
                    val obj = JSONObject()
                        .put("connected", state is BridgeState.Ready)
                        .put(
                            "state", when (state) {
                                is BridgeState.Ready -> "READY"
                                is BridgeState.PairingAwaitingPin -> "PAIRING_AWAITING_PIN"
                                is BridgeState.NeedsPairing -> "NEEDS_PAIRING"
                                is BridgeState.Connecting -> "CONNECTING"
                                is BridgeState.Error -> "ERROR"
                            }
                        )
                        .put("pairingNeeded", state is BridgeState.PairingAwaitingPin || state is BridgeState.NeedsPairing)
                        .put("pairingError", bridge.pairingError.value ?: JSONObject.NULL)
                        .put("error", if (state is BridgeState.Error) state.message else JSONObject.NULL)
                        .put("ip", localIp())
                        .put("url", url())
                    jsonResponse(Response.Status.OK, obj)
                }
                session.uri == "/api/apps" && session.method == Method.GET -> {
                    jsonResponse(Response.Status.OK, JSONObject().put("apps", listApps()))
                }
                session.uri == "/api/key" && session.method == Method.POST -> {
                    val body = readBody(session)
                    val key = JSONObject(body).optString("key", "")
                    if (key !in ALLOWED_KEYS) return fail("مفتاح غير معروف: $key")
                    val (success, err) = bridge.sendKey(key)
                    if (success) ok() else fail(err)
                }
                session.uri == "/api/text" && session.method == Method.POST -> {
                    val body = readBody(session)
                    val text = JSONObject(body).optString("text", "")
                    if (text.isEmpty()) return fail("لا يوجد نص")
                    val (success, err) = bridge.sendText(text)
                    if (success) ok() else fail(err)
                }
                session.uri == "/api/app" && session.method == Method.POST -> {
                    val body = readBody(session)
                    val pkg = JSONObject(body).optString("package", "")
                    if (pkg.isEmpty()) return fail("لا توجد حزمة")
                    val (success, err) = bridge.launchApp(pkg)
                    if (success) ok() else fail(err)
                }
                session.uri == "/api/pair" && session.method == Method.POST -> {
                    val body = readBody(session)
                    val pin = JSONObject(body).optString("pin", "")
                    if (pin.isEmpty()) return fail("اكتب الكود اللي ظاهر على الشاشة")
                    // submitPin is async (coroutine); report acceptance now and let
                    // the status endpoint reflect the result on the next poll.
                    var resultOk = false
                    var resultMsg = ""
                    val latch = java.util.concurrent.CountDownLatch(1)
                    bridge.submitPin(pin) { ok, msg ->
                        resultOk = ok
                        resultMsg = msg
                        latch.countDown()
                    }
                    // Wait briefly (pairing round-trip is fast on localhost).
                    latch.await(15, java.util.concurrent.TimeUnit.SECONDS)
                    if (resultOk) ok() else fail(resultMsg.ifEmpty { "فشل تأكيد الكود" })
                }
                session.uri == "/api/repair" && session.method == Method.POST -> {
                    bridge.resetPairing()
                    ok()
                }
                else -> newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "not found")
            }
        } catch (e: Exception) {
            fail(e.message ?: "خطأ غير معروف")
        }
    }

    private fun readBody(session: IHTTPSession): String {
        val files = HashMap<String, String>()
        session.parseBody(files)
        return files["postData"] ?: ""
    }
}
