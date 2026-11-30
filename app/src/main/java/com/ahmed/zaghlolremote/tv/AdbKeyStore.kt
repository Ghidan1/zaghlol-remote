package com.ahmed.zaghlolremote.tv

import android.content.Context
import android.util.Base64
import java.io.File
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

/**
 * Own RSA keypair for ADB authentication, persisted in the app's private
 * files dir so the TV's RSA fingerprint stays stable across restarts
 * (otherwise the "Allow USB debugging?" prompt would reappear every time).
 *
 * The public key is serialized in the ADB blob format (AOSP adb/crypto):
 *   uint32 len | uint32 n0inv | uint32 modulus[len] | uint32 rr[len] | uint32 exponent
 * (all little-endian), then base64-encoded as "<base64> <name>".
 */
class AdbKeyStore(context: Context) {

    private val dir = File(context.filesDir, "adb").apply { mkdirs() }
    private val privFile = File(dir, "adbkey")
    private val pubFile = File(dir, "adbkey.pub")
    private val keyName = "zaghlol-remote"

    private val keyPair: KeyPair by lazy { loadOrCreate() }

    fun privateKey(): PrivateKey = keyPair.private

    fun publicKeyString(): String = pubFile.readText().trim()

    private fun loadOrCreate(): KeyPair {
        if (privFile.exists() && pubFile.exists()) {
            try {
                val kf = KeyFactory.getInstance("RSA")
                val priv = kf.generatePrivate(PKCS8EncodedKeySpec(privFile.readBytes()))
                val pub = kf.generatePublic(X509EncodedKeySpec(readPubX509()))
                return KeyPair(pub, priv)
            } catch (_: Exception) {
                // Corrupt key files — regenerate below.
                privFile.delete()
                pubFile.delete()
            }
        }
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        privFile.writeBytes(pair.private.encoded)
        pubFile.writeText(adbPublicKeyString(pair.public as RSAPublicKey))
        storePubX509(pair.public.encoded)
        return pair
    }

    private val pubX509File = File(dir, "adbkey.pub.x509")

    private fun readPubX509(): ByteArray = pubX509File.readBytes()

    private fun storePubX509(bytes: ByteArray) = pubX509File.writeBytes(bytes)

    private fun adbPublicKeyString(rsaPub: RSAPublicKey): String {
        val blob = adbPublicKeyBlob(rsaPub)
        val b64 = Base64.encodeToString(blob, Base64.NO_WRAP)
        return "$b64 $keyName"
    }

    private fun adbPublicKeyBlob(rsaPub: RSAPublicKey): ByteArray {
        val modulus = rsaPub.modulus
        val exponent = rsaPub.publicExponent.toInt()
        // Modulus as little-endian bytes, padded to a multiple of 4.
        var modBytes = modulus.toByteArray()
        if (modBytes.isNotEmpty() && modBytes[0] == 0.toByte()) {
            modBytes = modBytes.copyOfRange(1, modBytes.size)
        }
        val len = (modBytes.size + 3) / 4
        val modPadded = ByteArray(len * 4)
        for (i in modBytes.indices) modPadded[i] = modBytes[modBytes.size - 1 - i]
        // n0inv = -(modulus^-1) mod 2^32
        val two32 = BigInteger.ONE.shiftLeft(32)
        val m0 = modulus.mod(two32)
        val n0inv = two32.subtract(m0.modInverse(two32)).mod(two32)
        // rr = (2^(32*len))^2 mod n
        val r = BigInteger.ONE.shiftLeft(32 * len)
        val rr = r.modPow(BigInteger.TWO, modulus)
        var rrBytes = rr.toByteArray()
        if (rrBytes.isNotEmpty() && rrBytes[0] == 0.toByte()) {
            rrBytes = rrBytes.copyOfRange(1, rrBytes.size)
        }
        val rrPadded = ByteArray(len * 4)
        for (i in rrBytes.indices) rrPadded[i] = rrBytes[rrBytes.size - 1 - i]

        val buf = ByteBuffer.allocate(4 + 4 + len * 4 + len * 4 + 4)
            .order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(len)
        buf.putInt(n0inv.toInt())
        buf.put(modPadded)
        buf.put(rrPadded)
        buf.putInt(exponent)
        return buf.array()
    }
}
