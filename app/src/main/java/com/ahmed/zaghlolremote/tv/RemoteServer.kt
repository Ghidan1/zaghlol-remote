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
 * and executes commands via the local ADB daemon.
 *
 * Endpoints:
 *  GET  /            — the remote UI (single self-contained HTML page)
 *  GET  /api/status — {adbConnected, adbStatus, ip, url}
 *  GET  /api/apps   — installed leanback-launchable apps [{label, package, activity}]
 *  POST /api/key    — {"key": "DPAD_UP"|...} → `input keyevent <KEY>`
 *  POST /api/text   — {"text": "..."} → `input text <escaped>`
 *  POST /api/app    — {"package": "..."} → launch the app
 *
 * Fully offline: everything runs on the home Wi-Fi, no internet needed.
 */
class RemoteServer(
    private val context: Context,
    private val adb: AdbClient,
    port: Int = 8080
) : NanoHTTPD(port) {

    companion object {
        const val PORT = 8080
        val ALLOWED_KEYS = setOf(
            "DPAD_UP", "DPAD_DOWN", "DPAD_LEFT", "DPAD_RIGHT", "DPAD_CENTER",
            "BACK", "HOME", "VOLUME_UP", "VOLUME_DOWN", "VOLUME_MUTE",
            "POWER", "MEDIA_PLAY_PAUSE", "MENU", "GUIDE", "DEL"
        )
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

    private fun findActivity(packageName: String): String? {
        val apps = listApps()
        for (i in 0 until apps.length()) {
            val app = apps.getJSONObject(i)
            if (app.getString("package") == packageName) return app.getString("activity")
        }
        return null
    }

    /** Escape text for `adb shell input text` (spaces → %s, % → %%, shell single-quotes). */
    private fun escapeInputText(text: String): String {
        val converted = text
            .replace("\n", " ")
            .replace("%", "%%")
            .replace(" ", "%s")
        return "'" + converted.replace("'", "'\\''") + "'"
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
                    val status = adb.testConnection(2000)
                    val ip = localIp()
                    val obj = JSONObject()
                        .put("adbConnected", status == AdbStatus.CONNECTED)
                        .put("adbStatus", status.name)
                        .put("ip", ip)
                        .put("url", "http://$ip:$PORT")
                    jsonResponse(Response.Status.OK, obj)
                }
                session.uri == "/api/apps" && session.method == Method.GET -> {
                    jsonResponse(Response.Status.OK, JSONObject().put("apps", listApps()))
                }
                session.uri == "/api/key" && session.method == Method.POST -> {
                    val body = readBody(session)
                    val key = JSONObject(body).optString("key", "")
                    if (key !in ALLOWED_KEYS) return fail("مفتاح غير معروف: $key")
                    val (success, out) = adb.runShell("input keyevent $key")
                    if (success) ok() else fail(out)
                }
                session.uri == "/api/text" && session.method == Method.POST -> {
                    val body = readBody(session)
                    val text = JSONObject(body).optString("text", "")
                    if (text.isEmpty()) return fail("لا يوجد نص")
                    val (success, out) = adb.runShell("input text ${escapeInputText(text)}")
                    if (success) ok() else fail(out)
                }
                session.uri == "/api/app" && session.method == Method.POST -> {
                    val body = readBody(session)
                    val pkg = JSONObject(body).optString("package", "")
                    if (pkg.isEmpty()) return fail("لا توجد حزمة")
                    val activity = findActivity(pkg)
                    val (success, out) = if (activity != null) {
                        adb.runShell(
                            "am start -a android.intent.action.MAIN " +
                                "-c android.intent.category.LEANBACK_LAUNCHER -n $pkg/$activity"
                        )
                    } else {
                        false to "التطبيق غير موجود"
                    }
                    if (success && !out.contains("Error:", ignoreCase = true)) {
                        ok()
                    } else {
                        // Fallback: monkey (present on some TVs)
                        val (ok2, out2) = adb.runShell(
                            "monkey -p $pkg -c android.intent.category.LEANBACK_LAUNCHER 1"
                        )
                        if (ok2 && !out2.contains("No activities found", ignoreCase = true)) ok()
                        else fail(out.ifEmpty { out2 })
                    }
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
