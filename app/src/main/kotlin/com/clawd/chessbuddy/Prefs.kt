package com.clawd.chessbuddy

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/** La API key se guarda cifrada en el teléfono, nunca en el código. */
object Prefs {
    private fun sp(c: Context): SharedPreferences {
        val mk = MasterKey.Builder(c).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        return EncryptedSharedPreferences.create(
            c, "secure_prefs", mk,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    fun apiKey(c: Context): String = sp(c).getString("api_key", "") ?: ""
    fun model(c: Context): String = sp(c).getString("model", "gemini-2.5-flash") ?: "gemini-2.5-flash"
    fun save(c: Context, key: String, model: String) {
        sp(c).edit().putString("api_key", key.trim()).putString("model", model.trim().ifEmpty { "gemini-2.5-flash" }).apply()
    }
}
