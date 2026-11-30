package com.ahmed.zaghlolremote.diag

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * On-device diagnostics log — the tool that finally shows WHERE the remote
 * session dies, instead of guessing.
 *
 * Every session event gets a timestamped line: discovery, pairing, TLS
 * handshake, every message sent/received on the remote channel (type +
 * size, never key material), pings sent/answered, send failures with the
 * exception type, read-loop exits, watchdog triggers, reconnect attempts
 * and their results.
 *
 * Kept in memory (last 200 events) AND appended to a small file in the
 * app's private storage, so the log survives an app restart and can be
 * shared as plain text (share button on the diagnostics screen) — Ahmed
 * can send it to us and we can see the exact death point.
 *
 * Nothing sensitive is ever logged: no certificates, no private keys, no
 * PINs, no IPTV credentials — only a short SHA-256 fingerprint prefix of
 * the client certificate (to prove pairing and the remote session use the
 * SAME identity).
 */
object DiagLog {

    private const val MAX_MEMORY_LINES = 200
    private const val MAX_FILE_BYTES = 150_000L
    private const val FILE_NAME = "zaghlol-remote-diag.txt"

    private val lock = Any()
    private val memory = ArrayDeque<String>(MAX_MEMORY_LINES)
    private var filesDir: File? = null

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    fun init(context: Context) {
        synchronized(lock) {
            filesDir = context.applicationContext.filesDir
            // Reload the persisted log so a restart doesn't wipe the evidence.
            try {
                val f = File(filesDir, FILE_NAME)
                if (f.exists()) {
                    val persisted = f.readLines().takeLast(MAX_MEMORY_LINES)
                    memory.clear()
                    memory.addAll(persisted)
                    _lines.value = memory.toList()
                }
            } catch (_: Exception) {
                // Logging must never break the app.
            }
        }
        log("تشخيص", "سجل التشخيص بدأ — الإصدار 2.0.4")
    }

    fun log(tag: String, message: String) {
        val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        val line = "$time [$tag] $message"
        synchronized(lock) {
            if (memory.size >= MAX_MEMORY_LINES) memory.removeFirst()
            memory.addLast(line)
            _lines.value = memory.toList()
            try {
                val dir = filesDir ?: return
                val f = File(dir, FILE_NAME)
                if (f.exists() && f.length() > MAX_FILE_BYTES) {
                    // Rotate: keep only the last 250 lines.
                    val kept = f.readLines().takeLast(250)
                    f.writeText(kept.joinToString("\n") + "\n")
                }
                f.appendText(line + "\n")
            } catch (_: Exception) {
                // Logging must never break the app.
            }
        }
    }

    /** Full log, oldest first — what the share button sends. */
    fun shareText(): String {
        val header = listOf(
            "Zaghlol Remote — سجل التشخيص",
            "أُرسل من التطبيق — يوضح بالظبط الجلسة بتموت فين.",
            ""
        )
        val body = synchronized(lock) { memory.toList() }
        return (header + body).joinToString("\n")
    }

    fun clear() {
        synchronized(lock) {
            memory.clear()
            _lines.value = emptyList()
            try {
                val dir = filesDir ?: return
                File(dir, FILE_NAME).delete()
            } catch (_: Exception) {
            }
        }
    }
}
