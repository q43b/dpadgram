package com.q43b.tgflip

import android.content.Context
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

// Server mode with a server older than the app needs (2.0): search, archive, muting, drafts, joining
// and blocking, contacts, typing and online status all came with server 2.0, and an older one answers
// them with 404 (and its chat list mixes archived chats in). The chat list asks when its live
// connection comes up: an older server gets one note per server version (not on every start), and
// tooOld stays true for this run, so the archive can say so instead of showing every chat.
object ServerVersion {
    const val NEEDED = "2.0.0"
    private const val KEY_NOTED = "server_old_noted"

    @Volatile var tooOld = false
        private set

    fun check(activity: AppCompatActivity, api: ApiClient) {
        activity.lifecycleScope.launch {
            val version = try {
                withContext(Dispatchers.IO) { api.getServerInfo() }?.version
            } catch (e: IOException) {
                return@launch
            } ?: return@launch
            tooOld = older(version, NEEDED)
            if (!tooOld) return@launch
            val prefs = activity.getSharedPreferences("settings", Context.MODE_PRIVATE)
            if (prefs.getString(KEY_NOTED, null) == version) return@launch
            prefs.edit().putString(KEY_NOTED, version).apply()
            AlertDialog.Builder(activity)
                .setTitle(R.string.server_old_title)
                .setMessage(activity.getString(R.string.server_old_message, version, NEEDED))
                .setPositiveButton(android.R.string.ok, null)
                .show()
                .also { Themer.apply(it) }
        }
    }

    // "1.9.1" < "2.0.0"; tags like "-beta" and "-dev" don't count (betas were all before 1.0.0)
    fun older(version: String, than: String): Boolean {
        fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 } + listOf(0, 0, 0)
        val a = parts(version)
        val b = parts(than)
        for (i in 0 until 3) if (a[i] != b[i]) return a[i] < b[i]
        return false
    }
}
