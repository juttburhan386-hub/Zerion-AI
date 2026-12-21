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

private const val TAG = "AppCheckInit"

private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"
private const val DEBUG_STORE_PREFIX = "com.google.firebase.appcheck.debug.store."
private const val DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET"
private const val APPCHECK_META_PREFS = "zerion_appcheck_meta"
private const val KEY_HAS_INTENT_DEBUG_TOKEN = "has_intent_debug_token"
private const val RECAPTCHA_SITE_KEY_RES = "recaptcha_site_key"

fun configureAppCheck(context: Context, intent: Intent?) {
    try {
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(context)
        }

        if (BuildConfig.DEBUG) {
            val savedFromIntent = persistAppCheckDebugToken(context, intent)
            val hasTrustedDebugToken = savedFromIntent || hasIntentDebugToken(context)

            if (hasTrustedDebugToken) {
                FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                    DebugAppCheckProviderFactory.getInstance()
                )
                Log.d(TAG, "DebugAppCheckProviderFactory installed with intent-provided debug token.")
            } else if (!installRecaptchaProvider(context)) {
                FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                    DebugAppCheckProviderFactory.getInstance()
                )
                Log.w(TAG, "No intent debug token or reCAPTCHA site key found; falling back to DebugAppCheckProviderFactory.")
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

private fun hasIntentDebugToken(context: Context): Boolean = try {
    val metaPrefs = context.getSharedPreferences(APPCHECK_META_PREFS, Context.MODE_PRIVATE)
    metaPrefs.getBoolean(KEY_HAS_INTENT_DEBUG_TOKEN, false)
} catch (_: Exception) {
    false
}

fun persistAppCheckDebugToken(context: Context, intent: Intent?): Boolean {
    if (!BuildConfig.DEBUG) return false
    return try {
        val debugToken = intent?.getStringExtra(DEBUG_TOKEN_EXTRA)
        if (!debugToken.isNullOrEmpty()) {
            val persistenceKey = FirebaseApp.getInstance().persistenceKey
            val prefs = context.getSharedPreferences(
                "$DEBUG_STORE_PREFIX$persistenceKey",
                Context.MODE_PRIVATE
            )
            // Synchronous commit() is required so the secret is stored before DebugAppCheckProviderFactory reads it.
            val saved = prefs.edit()
                .putString(DEBUG_SECRET_KEY, debugToken)
                .commit()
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

suspend fun refreshAppCheckTokenSafely(): Boolean = try {
    val result = FirebaseAppCheck.getInstance().getAppCheckToken(true).await()
    result.token.isNotBlank()
} catch (e: Exception) {
    Log.w(TAG, "App Check token force-refresh failed: ${e.message}")
    false
}
