package com.clawd.chessbuddy

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/** Todo se guarda cifrado en el teléfono (API key, modelos descartados, latencias). */
object Prefs {
    @Volatile private var cached: SharedPreferences? = null

    private fun sp(c: Context): SharedPreferences = cached ?: synchronized(this) {
        cached ?: run {
            val mk = MasterKey.Builder(c.applicationContext).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            EncryptedSharedPreferences.create(
                c.applicationContext, "secure_prefs", mk,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }.also { cached = it }
    }

    fun get(c: Context, k: String): String = sp(c).getString(k, "") ?: ""
    fun put(c: Context, k: String, v: String) { sp(c).edit().putString(k, v).apply() }

    fun apiKey(c: Context): String = get(c, "api_key")
    fun saveKey(c: Context, key: String) = put(c, "api_key", key.trim())
}
