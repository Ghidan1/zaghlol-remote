package com.ahmed.zaghlolremote.store

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * A TV this phone has paired with before: name + LAN address + the stable
 * key used for its persisted client certificate.
 *
 * Stored in SharedPreferences as a small JSON array (org.json is part of
 * the Android framework, no extra dependency). The list is shown on the
 * discovery screen so returning to a known TV is one tap, even if the
 * TV's mDNS advertisement is not visible right now.
 */
data class PairedTv(
    val name: String,
    val host: String,
    /** Stable certificate key: "svc-<mDNS service name>" or "ip-<host>". */
    val certKey: String,
    val lastUsed: Long = System.currentTimeMillis()
)

class PairedTvStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("zaghlol_remote_paired_tvs", Context.MODE_PRIVATE)

    fun load(): List<PairedTv> {
        val raw = prefs.getString("tvs", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                PairedTv(
                    name = o.optString("name"),
                    host = o.optString("host"),
                    certKey = o.optString("certKey"),
                    lastUsed = o.optLong("lastUsed", 0L)
                )
            }.filter { it.host.isNotEmpty() && it.certKey.isNotEmpty() }
                .sortedByDescending { it.lastUsed }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun save(tv: PairedTv) {
        val current = load().toMutableList()
        current.removeAll { it.certKey == tv.certKey || it.host == tv.host }
        current.add(0, tv)
        persist(current)
    }

    fun touch(certKey: String) {
        val current = load().toMutableList()
        val idx = current.indexOfFirst { it.certKey == certKey }
        if (idx >= 0) {
            val tv = current[idx].copy(lastUsed = System.currentTimeMillis())
            current.removeAt(idx)
            current.add(0, tv)
            persist(current)
        }
    }

    fun remove(certKey: String) {
        val current = load().toMutableList()
        current.removeAll { it.certKey == certKey }
        persist(current)
    }

    fun findByCertKey(certKey: String): PairedTv? =
        load().firstOrNull { it.certKey == certKey }

    private fun persist(list: List<PairedTv>) {
        val arr = JSONArray()
        list.take(10).forEach { tv ->
            arr.put(
                JSONObject()
                    .put("name", tv.name)
                    .put("host", tv.host)
                    .put("certKey", tv.certKey)
                    .put("lastUsed", tv.lastUsed)
            )
        }
        prefs.edit().putString("tvs", arr.toString()).apply()
    }
}
