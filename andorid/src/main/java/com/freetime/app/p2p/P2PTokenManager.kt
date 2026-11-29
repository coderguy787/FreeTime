package com.freetime.app.p2p

import android.content.Context
import com.freetime.app.data.local.SharedPreferencesHelper
import java.security.MessageDigest
import java.util.Locale

object P2PTokenManager {
    private const val PREF_TOKEN = "p2p_token"

    fun getOrCreateToken(context: Context): String {
        val prefs = SharedPreferencesHelper(context)
        val stored = prefs.getString(PREF_TOKEN)
        if (!stored.isNullOrEmpty()) {
            return stored
        }
        val token = generateToken(prefs.getUsername())
        prefs.saveString(PREF_TOKEN, token)
        return token
    }

    fun getToken(context: Context): String? {
        val stored = SharedPreferencesHelper(context).getString(PREF_TOKEN)
        if (stored.isNullOrEmpty()) {
            return null
        }
        return stored
    }

    fun clearToken(context: Context) {
        SharedPreferencesHelper(context).saveString(PREF_TOKEN, "")
    }

    fun generateToken(username: String?): String {
        val base = (username ?: "").trim().lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "")
        val digest = MessageDigest.getInstance("SHA-256").digest((base + "freetime-p2p-salt").toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString(separator = "") { String.format("%02x", it) }.uppercase(Locale.ROOT)
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val sb = StringBuilder("FT-")
        for (i in 0 until 12) {
            if (i > 0 && i % 4 == 0) {
                sb.append('-')
            }
            sb.append(alphabet[(hex[i * 2].digitToInt(16) * 16) % alphabet.length])
        }
        return sb.toString()
    }
}
