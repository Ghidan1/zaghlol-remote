package com.ahmed.zaghlolremote.store

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * User-added app shortcuts (label + Android package name), persisted in
 * SharedPreferences. The curated defaults live in the ViewModel; this
 * store only holds the ones the user added (or edited) himself — e.g.
 * Watch It or any other app — because the official remote protocol has
 * no "list installed apps" call, so the phone app cannot discover the
 * TV's real app list the way the TV bridge (v1.1.0) could.
 */
data class CustomApp(val label: String, val packageName: String)

class CustomAppStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("zaghlol_remote_custom_apps", Context.MODE_PRIVATE)

    fun load(): List<CustomApp> {
        val raw = prefs.getString("apps", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val label = o.optString("label")
                val pkg = o.optString("package")
                if (label.isNotEmpty() && pkg.isNotEmpty()) CustomApp(label, pkg) else null
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun add(app: CustomApp) {
        val current = load().toMutableList()
        current.removeAll { it.packageName == app.packageName }
        current.add(app)
        persist(current)
    }

    fun remove(packageName: String) {
        val current = load().toMutableList()
        current.removeAll { it.packageName == packageName }
        persist(current)
    }

    private fun persist(list: List<CustomApp>) {
        val arr = JSONArray()
        list.forEach { app ->
            arr.put(JSONObject().put("label", app.label).put("package", app.packageName))
        }
        prefs.edit().putString("apps", arr.toString()).apply()
    }
}
