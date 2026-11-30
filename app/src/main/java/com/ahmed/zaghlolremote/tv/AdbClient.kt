package com.ahmed.zaghlolremote.tv

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.Signature

/**
 * Minimal pure-Java ADB protocol client (no external dependency).
 *
 * Talks to the TV's own adbd over localhost (127.0.0.1:5555) — the same
 * technique LADB-style apps use. A normal TV app cannot inject system-wide
 * key events, so every remote command goes through `adb shell` here.
 *
 * Protocol (AOSP system/core/adb):
 *  - 24-byte little-endian header: command, arg0, arg1, data length,
 *    data checksum (sum of payload bytes), magic (command ^ 0xFFFFFFFF).
 *  - Connect: send CNXN (version 0x01000000, max 4096, payload "host::\0").
 *    The daemon answers CNXN when ready, or AUTH TOKEN (sign it with our
 *    RSA key, SHA1withRSA) / AUTH RSAPublicKey (send our public key, then
 *    the user must accept the on-screen "Allow USB debugging?" prompt).
 *  - Run a command: OPEN "shell:<cmd>\0", read OKAY (remote id), then
 *    WRTE chunks (ack each with OKAY) until CLSE.
 */
enum class AdbStatus {
    CONNECTED,
    NOT_LISTENING, // nothing on 127.0.0.1:5555 — `adb tcpip 5555` was not run (or TV rebooted)
    AUTH_PENDING, // connected, but the user has not accepted the USB-debugging prompt yet
    ERROR
}

class AdbClient(private val keyStore: AdbKeyStore) {

    companion object {
        const val HOST = "127.0.0.1"
        const val PORT = 5555
        private const val CMD_CNXN = 0x4e584e43 // "CNXN"
        private const val CMD_AUTH = 0x48545541 // "AUTH"
        private const val CMD_OPEN = 0x4e45504f // "OPEN"
        private const val CMD_OKAY = 0x59414b4f // "OKAY"
        private const val CMD_CLSE = 0x45534c43 // "CLSE"
        private const val CMD_WRTE = 0x45545257 // "WRTE"
        private const val AUTH_TOKEN = 1
        private const val AUTH_SIGNATURE = 2
        private const val AUTH_RSAPUBLICKEY = 3
        private const val VERSION = 0x01000000
        private const val MAX_PAYLOAD = 4096
    }

    private data class AdbMessage(val command: Int, val arg0: Int, val arg1: Int, val data: ByteArray)

    inner class Connection(private val socket: Socket) {
        private val input = DataInputStream(socket.getInputStream())
        private val output = DataOutputStream(socket.getOutputStream())
        private var nextLocalId = 1

        private fun writeMessage(command: Int, arg0: Int, arg1: Int, data: ByteArray?) {
            val payload = data ?: ByteArray(0)
            var checksum = 0L
            for (b in payload) checksum += (b.toInt() and 0xff)
            val header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
            header.putInt(command)
            header.putInt(arg0)
            header.putInt(arg1)
            header.putInt(payload.size)
            header.putInt(checksum.toInt())
            header.putInt(command xor -1)
            output.write(header.array())
            if (payload.isNotEmpty()) output.write(payload)
            output.flush()
        }

        private fun readMessage(): AdbMessage {
            val header = ByteArray(24)
            input.readFully(header)
            val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            val command = bb.int
            val arg0 = bb.int
            val arg1 = bb.int
            val len = bb.int
            bb.int // checksum (not verified — localhost)
            val magic = bb.int
            if (magic != (command xor -1)) throw IOException("bad ADB magic")
            if (len < 0 || len > 1024 * 1024) throw IOException("bad ADB length: $len")
            val data = ByteArray(len)
            if (len > 0) input.readFully(data)
            return AdbMessage(command, arg0, arg1, data)
        }

        /** Full CNXN/AUTH handshake. Returns the resulting status. */
        fun handshake(): AdbStatus {
            writeMessage(CMD_CNXN, VERSION, MAX_PAYLOAD, "host::\u0000".toByteArray(Charsets.UTF_8))
            var sentPubKey = false
            while (true) {
                val msg = try {
                    readMessage()
                } catch (e: SocketTimeoutException) {
                    return if (sentPubKey) AdbStatus.AUTH_PENDING else AdbStatus.ERROR
                } catch (e: EOFException) {
                    return AdbStatus.ERROR
                }
                when (msg.command) {
                    CMD_CNXN -> return AdbStatus.CONNECTED
                    CMD_AUTH -> when (msg.arg0) {
                        AUTH_TOKEN -> {
                            val sig = Signature.getInstance("SHA1withRSA").apply {
                                initSign(keyStore.privateKey())
                                update(msg.data)
                            }.sign()
                            writeMessage(CMD_AUTH, AUTH_SIGNATURE, 0, sig)
                        }
                        AUTH_RSAPUBLICKEY -> {
                            val key = keyStore.publicKeyString() + "\u0000"
                            writeMessage(CMD_AUTH, AUTH_RSAPUBLICKEY, 0, key.toByteArray(Charsets.UTF_8))
                            sentPubKey = true
                        }
                        else -> return AdbStatus.ERROR
                    }
                    else -> return AdbStatus.ERROR
                }
            }
        }

        /** Run one shell command and return its combined stdout/stderr. */
        fun execShell(command: String, timeoutMs: Int = 10_000): String {
            val localId = nextLocalId++
            writeMessage(CMD_OPEN, localId, 0, "shell:$command\u0000".toByteArray(Charsets.UTF_8))
            var remoteId = -1
            val out = StringBuilder()
            val deadline = System.currentTimeMillis() + timeoutMs
            while (true) {
                val remaining = (deadline - System.currentTimeMillis()).toInt().coerceAtLeast(100)
                socket.soTimeout = remaining
                val msg = try {
                    readMessage()
                } catch (e: IOException) {
                    break
                }
                when (msg.command) {
                    CMD_OKAY -> if (remoteId == -1) remoteId = msg.arg0
                    CMD_WRTE -> {
                        if (msg.arg0 == remoteId) {
                            out.append(String(msg.data, Charsets.UTF_8))
                            try {
                                writeMessage(CMD_OKAY, localId, remoteId, null)
                            } catch (_: IOException) {
                                break
                            }
                        }
                    }
                    CMD_CLSE -> {
                        try {
                            writeMessage(CMD_CLSE, localId, msg.arg0, null)
                        } catch (_: IOException) {
                        }
                        break
                    }
                    else -> break
                }
            }
            return out.toString()
        }

        fun closeQuietly() {
            try {
                socket.close()
            } catch (_: IOException) {
            }
        }
    }

    /** Open a TCP connection to local adbd. Null = refused (port not listening). */
    private fun openSocket(timeoutMs: Int): Socket? {
        val socket = Socket()
        return try {
            socket.connect(InetSocketAddress(HOST, PORT), timeoutMs)
            socket.soTimeout = timeoutMs
            socket
        } catch (e: IOException) {
            try {
                socket.close()
            } catch (_: IOException) {
            }
            null
        }
    }

    /** Probe adbd: connect + handshake, then close. Used for status display. */
    fun testConnection(timeoutMs: Int = 4000): AdbStatus {
        val socket = openSocket(timeoutMs) ?: return AdbStatus.NOT_LISTENING
        val conn = Connection(socket)
        return try {
            conn.handshake()
        } catch (e: IOException) {
            AdbStatus.ERROR
        } finally {
            conn.closeQuietly()
        }
    }

    /**
     * Run one shell command over a fresh ADB connection.
     * Returns Pair(success, outputOrError).
     */
    fun runShell(command: String, timeoutMs: Int = 10_000): Pair<Boolean, String> {
        val socket = openSocket(3000) ?: return false to "ADB غير متصل (المنفذ 5555 مغلق)"
        val conn = Connection(socket)
        return try {
            val status = conn.handshake()
            if (status != AdbStatus.CONNECTED) {
                false to when (status) {
                    AdbStatus.AUTH_PENDING -> "بانتظار الموافقة على إذن تصحيح USB على الشاشة"
                    AdbStatus.NOT_LISTENING -> "ADB غير متصل (المنفذ 5555 مغلق)"
                    else -> "تعذر الاتصال بـ ADB"
                }
            } else {
                true to conn.execShell(command, timeoutMs)
            }
        } catch (e: IOException) {
            false to "تعذر الاتصال بـ ADB: ${e.message}"
        } finally {
            conn.closeQuietly()
        }
    }
}
