package com.example.firebase

import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.BuildConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import java.util.UUID

private const val TAG = "AppCheckInit"

private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"
private const val DEBUG_STORE_PREFIX = "com.google.firebase.appcheck.debug.store."
private const val DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET"
private const val APPCHECK_META_PREFS = "zerion_appcheck_meta"
private const val KEY_HAS_INTENT_DEBUG_TOKEN = "has_intent_debug_token"
private const val KEY_HAS_USER_DEBUG_TOKEN = "has_user_debug_token"
private const val KEY_USER_DEBUG_TOKEN_VALUE = "user_debug_token_value"
private const val RECAPTCHA_SITE_KEY_RES = "recaptcha_site_key"

data class AppCheckRefreshResult(
    val ok: Boolean,
    val diagnostic: String? = null
)

fun configureAppCheck(context: Context, intent: Intent?) {
    try {
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(context)
        }

        if (BuildConfig.DEBUG) {
            val savedFromIntent = persistAppCheckDebugToken(context, intent)
            val hasIntentToken = savedFromIntent || hasIntentDebugToken(context)
            val userToken = getSavedUserAppCheckToken(context)

            when {
                hasIntentToken -> {
                    FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                        DebugAppCheckProviderFactory.getInstance()
                    )
                    Log.d(TAG, "DebugAppCheckProviderFactory installed with intent-provided debug token.")
                }
                !userToken.isNullOrBlank() -> {
                    writeDebugSecretSync(context, userToken)
                    FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                        DebugAppCheckProviderFactory.getInstance()
                    )
                    Log.d(TAG, "DebugAppCheckProviderFactory installed with user-configured debug token.")
                }
                !installRecaptchaProvider(context) -> {
                    FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                        DebugAppCheckProviderFactory.getInstance()
                    )
                    Log.w(TAG, "No debug token or reCAPTCHA site key found; falling back to DebugAppCheckProviderFactory.")
                }
            }
        } else {
            installRecaptchaProvider(context)
        }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to initialize Firebase App Check", e)
    }
}

private fun installRecaptchaProvider(context: Context): Boolean {
    val resId = context.resources.getIdentifier(RECAPTCHA_SITE_KEY_RES, "string", context.packageName)
    if (resId == 0) {
        Log.e(TAG, "recaptcha_site_key string resource not found in package.")
        return false
    }
    val siteKey = context.getString(resId)
    if (siteKey.isBlank()) {
        Log.e(TAG, "recaptcha_site_key resource string is blank.")
        return false
    }
    FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
        RecaptchaAppCheckProviderFactory.getInstance(siteKey)
    )
    Log.d(TAG, "RecaptchaAppCheckProviderFactory installed.")
    return true
}

private fun writeDebugSecretSync(context: Context, token: String): Boolean {
    if (FirebaseApp.getApps(context).isEmpty()) {
        FirebaseApp.initializeApp(context)
    }
    val persistenceKey = FirebaseApp.getInstance().persistenceKey
    val prefs = context.getSharedPreferences(
        "$DEBUG_STORE_PREFIX$persistenceKey",
        Context.MODE_PRIVATE
    )
    // Synchronous commit() is required so the secret is stored before DebugAppCheckProviderFactory reads it.
    return prefs.edit()
        .putString(DEBUG_SECRET_KEY, token)
        .commit()
}

private fun hasIntentDebugToken(context: Context): Boolean = try {
    val metaPrefs = context.getSharedPreferences(APPCHECK_META_PREFS, Context.MODE_PRIVATE)
    metaPrefs.getBoolean(KEY_HAS_INTENT_DEBUG_TOKEN, false)
} catch (_: Exception) {
    false
}

fun getSavedUserAppCheckToken(context: Context): String? = try {
    val metaPrefs = context.getSharedPreferences(APPCHECK_META_PREFS, Context.MODE_PRIVATE)
    if (metaPrefs.getBoolean(KEY_HAS_USER_DEBUG_TOKEN, false)) {
        metaPrefs.getString(KEY_USER_DEBUG_TOKEN_VALUE, null)?.trim()?.takeIf { it.isNotEmpty() }
    } else {
        null
    }
} catch (_: Exception) {
    null
}

fun getActiveAppCheckMode(context: Context): String = when {
    !BuildConfig.DEBUG -> "reCAPTCHA Enterprise"
    hasIntentDebugToken(context) -> "Emulator Debug Token"
    !getSavedUserAppCheckToken(context).isNullOrBlank() -> "Custom Debug Token"
    else -> "reCAPTCHA Enterprise"
}

fun generateAppCheckDebugToken(): String = UUID.randomUUID().toString()

fun saveUserAppCheckDebugToken(context: Context, rawToken: String): Result<String> {
    if (!BuildConfig.DEBUG) {
        return Result.failure(IllegalStateException("Custom debug tokens are only available in debug builds."))
    }
    val clean = rawToken.trim()
    if (clean.length < 16 || clean.length > 128 || !clean.matches(Regex("^[A-Za-z0-9\\-]+$"))) {
        return Result.failure(
            IllegalArgumentException("Please enter a valid UUID debug token (letters, numbers, and hyphens only).")
        )
    }
    return try {
        val secretSaved = writeDebugSecretSync(context, clean)
        val metaSaved = context.getSharedPreferences(APPCHECK_META_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_HAS_USER_DEBUG_TOKEN, true)
            .putString(KEY_USER_DEBUG_TOKEN_VALUE, clean)
            .commit()
        if (secretSaved && metaSaved) {
            Result.success(clean)
        } else {
            Result.failure(IllegalStateException("Could not save debug token to device storage."))
        }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to save user App Check debug token", e)
        Result.failure(e)
    }
}

fun clearUserAppCheckDebugToken(context: Context): Boolean = try {
    val metaPrefs = context.getSharedPreferences(APPCHECK_META_PREFS, Context.MODE_PRIVATE)
    val hadIntent = metaPrefs.getBoolean(KEY_HAS_INTENT_DEBUG_TOKEN, false)
    val clearedMeta = metaPrefs.edit()
        .putBoolean(KEY_HAS_USER_DEBUG_TOKEN, false)
        .remove(KEY_USER_DEBUG_TOKEN_VALUE)
        .commit()
    if (!hadIntent && FirebaseApp.getApps(context).isNotEmpty()) {
        val persistenceKey = FirebaseApp.getInstance().persistenceKey
        context.getSharedPreferences("$DEBUG_STORE_PREFIX$persistenceKey", Context.MODE_PRIVATE)
            .edit()
            .remove(DEBUG_SECRET_KEY)
            .commit()
    }
    clearedMeta
} catch (e: Exception) {
    Log.e(TAG, "Failed to clear user App Check debug token", e)
    false
}

fun persistAppCheckDebugToken(context: Context, intent: Intent?): Boolean {
    if (!BuildConfig.DEBUG) return false
    return try {
        val debugToken = intent?.getStringExtra(DEBUG_TOKEN_EXTRA)
        if (!debugToken.isNullOrEmpty()) {
            val saved = writeDebugSecretSync(context, debugToken)
            if (saved) {
                context.getSharedPreferences(APPCHECK_META_PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_HAS_INTENT_DEBUG_TOKEN, true)
                    .commit()
            }
            Log.d(TAG, "App Check debug secret configured successfully (saved=$saved).")
            saved
        } else {
            Log.w(TAG, "No debug token found in Intent extra.")
            false
        }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to persist App Check debug token", e)
        false
    }
}

suspend fun warmUpAppCheckToken() {
    try {
        withTimeout(5_000L) {
            FirebaseAppCheck.getInstance().getAppCheckToken(false).await()
        }
    } catch (e: Exception) {
        Log.d(TAG, "Background App Check warm-up skipped/failed: ${e.message}")
    }
}

suspend fun refreshAppCheckTokenWithDiagnostic(): AppCheckRefreshResult = try {
    val result = withTimeout(6_000L) {
        FirebaseAppCheck.getInstance().getAppCheckToken(true).await()
    }
    if (result.token.isNotBlank()) {
        AppCheckRefreshResult(ok = true)
    } else {
        AppCheckRefreshResult(ok = false, diagnostic = "Received blank App Check token.")
    }
} catch (e: Exception) {
    val msg = "${e.javaClass.simpleName}: ${e.localizedMessage ?: e.message ?: "unknown error"}"
    Log.w(TAG, "App Check token force-refresh failed: $msg", e)
    AppCheckRefreshResult(ok = false, diagnostic = msg)
}

suspend fun refreshAppCheckTokenSafely(): Boolean = refreshAppCheckTokenWithDiagnostic().ok
