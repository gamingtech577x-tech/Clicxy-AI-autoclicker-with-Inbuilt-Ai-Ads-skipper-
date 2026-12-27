package com.aiautoclicker.ai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.aiautoclicker.core.RuntimeState
import java.security.KeyStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores the user's free Google AI Studio API key privately on-device using Android Keystore AES-GCM
 * and tracks daily AI request usage (resetting at midnight Pacific to match Google AI Studio).
 */
class AiKeyStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun saveApiKey(rawKey: String) {
        val cleaned = rawKey.trim()
        if (cleaned.isEmpty()) {
            clearApiKey()
            return
        }
        val encoded = runCatching { encrypt(cleaned) }.getOrNull()
        if (encoded != null) {
            prefs.edit()
                .putString(KEY_API_ENC, encoded)
                .remove(KEY_API_FALLBACK)
                .apply()
        } else {
            // Rare fallback for broken vendor Keystores; kept strictly in private app storage.
            prefs.edit()
                .putString(KEY_API_FALLBACK, Base64.encodeToString(cleaned.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
                .remove(KEY_API_ENC)
                .apply()
        }
    }

    @Synchronized
    fun getApiKey(): String {
        val enc = prefs.getString(KEY_API_ENC, null)
        if (!enc.isNullOrBlank()) {
            val dec = runCatching { decrypt(enc) }.getOrNull()
            if (!dec.isNullOrBlank()) return dec
        }
        val fb = prefs.getString(KEY_API_FALLBACK, null)
        if (!fb.isNullOrBlank()) {
            return runCatching {
                String(Base64.decode(fb, Base64.NO_WRAP), Charsets.UTF_8)
            }.getOrDefault("")
        }
        return ""
    }

    @Synchronized
    fun hasApiKey(): Boolean = getApiKey().isNotBlank()

    @Synchronized
    fun clearApiKey() {
        prefs.edit().remove(KEY_API_ENC).remove(KEY_API_FALLBACK).apply()
    }

    @Synchronized
    fun getCallsToday(): Int {
        val today = currentQuotaDayKey()
        val storedDay = prefs.getString(KEY_USAGE_DAY, "")
        if (storedDay != today) {
            prefs.edit().putString(KEY_USAGE_DAY, today).putInt(KEY_USAGE_COUNT, 0).apply()
            RuntimeState.setAiCallsToday(0)
            return 0
        }
        val count = prefs.getInt(KEY_USAGE_COUNT, 0)
        RuntimeState.setAiCallsToday(count)
        return count
    }

    @Synchronized
    fun recordCall(): Int {
        val next = getCallsToday() + 1
        prefs.edit()
            .putString(KEY_USAGE_DAY, currentQuotaDayKey())
            .putInt(KEY_USAGE_COUNT, next)
            .apply()
        RuntimeState.setAiCallsToday(next)
        return next
    }

    @Synchronized
    fun resetDailyCount() {
        prefs.edit()
            .putString(KEY_USAGE_DAY, currentQuotaDayKey())
            .putInt(KEY_USAGE_COUNT, 0)
            .apply()
        RuntimeState.setAiCallsToday(0)
    }

    private fun currentQuotaDayKey(): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("America/Los_Angeles")
        return sdf.format(Date())
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        gen.init(spec)
        return gen.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
        val ctB64 = Base64.encodeToString(ct, Base64.NO_WRAP)
        return "$ivB64:$ctB64"
    }

    private fun decrypt(payload: String): String {
        val parts = payload.split(":")
        if (parts.size != 2) error("Invalid encrypted payload")
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val ct = Base64.decode(parts[1], Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(ct), Charsets.UTF_8)
    }

    companion object {
        private const val PREFS_NAME = "clicxy_ai_secure_prefs"
        private const val KEY_API_ENC = "gemini_api_key_gcm"
        private const val KEY_API_FALLBACK = "gemini_api_key_fb"
        private const val KEY_USAGE_DAY = "ai_usage_day"
        private const val KEY_USAGE_COUNT = "ai_usage_count"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "clicxy_gemini_key_alias"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
