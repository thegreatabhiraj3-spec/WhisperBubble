package com.whisperbubble.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/**
 * Word counts and recent dictations, stored only on this phone.
 *
 * - Word counts (today / last 7 days / all time) are plain numbers and are always kept.
 * - The text of each dictation is kept (last 100) only while "Save dictation text" is on.
 */
object History {
    private const val FILE = "history"
    private const val MAX_ENTRIES = 100
    private const val KEEP_DAYS = 60L

    data class Entry(val time: Long, val text: String)

    private fun sp(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun countWords(text: String): Int {
        val t = text.trim()
        return if (t.isEmpty()) 0 else t.split(Regex("\\s+")).size
    }

    /** Call once for every successful transcription. */
    fun record(ctx: Context, text: String) {
        val words = countWords(text)
        if (words == 0) return

        val prefs = sp(ctx)
        val editor = prefs.edit()
        editor.putLong("total", prefs.getLong("total", 0L) + words)

        val daily = readDaily(ctx)
        val today = LocalDate.now()
        val key = today.toString() // yyyy-MM-dd
        daily.put(key, daily.optInt(key, 0) + words)
        val cutoff = today.minusDays(KEEP_DAYS).toString()
        for (k in daily.keys().asSequence().toList()) {
            if (k < cutoff) daily.remove(k)
        }
        editor.putString("daily", daily.toString())

        if (Prefs.historyEnabled(ctx)) {
            val old = readEntries(ctx)
            val fresh = JSONArray()
            fresh.put(JSONObject().put("t", System.currentTimeMillis()).put("x", text))
            for (i in 0 until minOf(old.length(), MAX_ENTRIES - 1)) {
                fresh.put(old.getJSONObject(i))
            }
            editor.putString("entries", fresh.toString())
        }
        editor.apply()
    }

    fun entries(ctx: Context): List<Entry> {
        val arr = readEntries(ctx)
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Entry(o.optLong("t"), o.optString("x"))
        }
    }

    fun wordsToday(ctx: Context): Int =
        readDaily(ctx).optInt(LocalDate.now().toString(), 0)

    /** Rolling last 7 days, including today. */
    fun wordsLast7Days(ctx: Context): Int {
        val daily = readDaily(ctx)
        val today = LocalDate.now()
        var sum = 0
        for (i in 0..6) {
            sum += daily.optInt(today.minusDays(i.toLong()).toString(), 0)
        }
        return sum
    }

    fun wordsAllTime(ctx: Context): Long = sp(ctx).getLong("total", 0L)

    /** Deletes the saved dictation texts. Word counts are kept. */
    fun clearEntries(ctx: Context) {
        sp(ctx).edit().remove("entries").apply()
    }

    private fun readEntries(ctx: Context): JSONArray =
        try {
            JSONArray(sp(ctx).getString("entries", "[]") ?: "[]")
        } catch (e: Exception) {
            JSONArray()
        }

    private fun readDaily(ctx: Context): JSONObject =
        try {
            JSONObject(sp(ctx).getString("daily", "{}") ?: "{}")
        } catch (e: Exception) {
            JSONObject()
        }
}
