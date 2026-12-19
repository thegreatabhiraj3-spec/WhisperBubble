package com.whisperbubble.app

import android.content.Context
import android.content.SharedPreferences

/** Settings stored in the app's private storage (never leaves the phone, never in the repo). */
object Prefs {
    private const val FILE = "settings"

    const val KEY_OPACITY = "opacity"
    const val KEY_SHOW_MODE = "show_mode"

    const val DEFAULT_MODEL = "whisper-large-v3"
    const val SHOW_TYPING = "typing"
    const val SHOW_ALWAYS = "always"
    const val DEFAULT_OPACITY = 35

    /** Model id to label. The first entry is the default. */
    val MODELS: List<Pair<String, String>> = listOf(
        "whisper-large-v3" to "Whisper Large V3 (most accurate)",
        "whisper-large-v3-turbo" to "Whisper Large V3 Turbo (faster, cheaper)"
    )

    /** ISO-639-1 code to label. An empty code means auto-detect. */
    val LANGUAGES: List<Pair<String, String>> = listOf(
        "" to "Auto-detect",
        "en" to "English",
        "es" to "Spanish",
        "fr" to "French",
        "de" to "German",
        "it" to "Italian",
        "pt" to "Portuguese",
        "nl" to "Dutch",
        "ru" to "Russian",
        "uk" to "Ukrainian",
        "pl" to "Polish",
        "tr" to "Turkish",
        "ar" to "Arabic",
        "hi" to "Hindi",
        "id" to "Indonesian",
        "vi" to "Vietnamese",
        "tl" to "Tagalog",
        "zh" to "Chinese",
        "ja" to "Japanese",
        "ko" to "Korean"
    )

    /** When the bubble is on screen. */
    val SHOW_MODES: List<Pair<String, String>> = listOf(
        SHOW_TYPING to "Only when typing (recommended)",
        SHOW_ALWAYS to "Always visible"
    )

    private fun sp(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun registerListener(ctx: Context, l: SharedPreferences.OnSharedPreferenceChangeListener) =
        sp(ctx).registerOnSharedPreferenceChangeListener(l)

    fun unregisterListener(ctx: Context, l: SharedPreferences.OnSharedPreferenceChangeListener) =
        sp(ctx).unregisterOnSharedPreferenceChangeListener(l)

    fun apiKey(ctx: Context): String = sp(ctx).getString("api_key", "") ?: ""
    fun setApiKey(ctx: Context, v: String) = sp(ctx).edit().putString("api_key", v).apply()

    fun model(ctx: Context): String = sp(ctx).getString("model", DEFAULT_MODEL) ?: DEFAULT_MODEL
    fun setModel(ctx: Context, v: String) = sp(ctx).edit().putString("model", v).apply()

    fun language(ctx: Context): String = sp(ctx).getString("language", "") ?: ""
    fun setLanguage(ctx: Context, v: String) = sp(ctx).edit().putString("language", v).apply()

    fun showMode(ctx: Context): String =
        sp(ctx).getString(KEY_SHOW_MODE, SHOW_TYPING) ?: SHOW_TYPING
    fun setShowMode(ctx: Context, v: String) = sp(ctx).edit().putString(KEY_SHOW_MODE, v).apply()

    /** Opacity of the idle bubble, in percent (10 to 100). */
    fun opacity(ctx: Context): Int = sp(ctx).getInt(KEY_OPACITY, DEFAULT_OPACITY).coerceIn(10, 100)
    fun setOpacity(ctx: Context, v: Int) = sp(ctx).edit().putInt(KEY_OPACITY, v.coerceIn(10, 100)).apply()

    fun historyEnabled(ctx: Context): Boolean = sp(ctx).getBoolean("history_enabled", true)
    fun setHistoryEnabled(ctx: Context, v: Boolean) =
        sp(ctx).edit().putBoolean("history_enabled", v).apply()

    /** Last bubble position in pixels, or -1 if never moved. */
    fun bubbleX(ctx: Context): Int = sp(ctx).getInt("bubble_x", -1)
    fun bubbleY(ctx: Context): Int = sp(ctx).getInt("bubble_y", -1)
    fun setBubblePosition(ctx: Context, x: Int, y: Int) =
        sp(ctx).edit().putInt("bubble_x", x).putInt("bubble_y", y).apply()

    fun notifAsked(ctx: Context): Boolean = sp(ctx).getBoolean("notif_asked", false)
    fun setNotifAsked(ctx: Context) = sp(ctx).edit().putBoolean("notif_asked", true).apply()
}
