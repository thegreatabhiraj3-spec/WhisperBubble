package com.whisperbubble.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Talks to Groq's OpenAI-compatible speech-to-text endpoint. */
object GroqClient {
    private const val ENDPOINT = "https://api.groq.com/openai/v1/audio/transcriptions"

    /** An error whose message is safe to show to the user as-is. */
    class GroqException(message: String) : Exception(message)

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    suspend fun transcribe(
        file: File,
        apiKey: String,
        model: String,
        language: String
    ): String = withContext(Dispatchers.IO) {
        val form = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", "recording.m4a", file.asRequestBody("audio/mp4".toMediaType()))
            .addFormDataPart("model", model)
            .addFormDataPart("response_format", "json")
            .addFormDataPart("temperature", "0")
        if (language.isNotBlank()) {
            form.addFormDataPart("language", language)
        }

        val request = Request.Builder()
            .url(ENDPOINT)
            .header("Authorization", "Bearer $apiKey")
            .post(form.build())
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw GroqException(errorMessage(response.code, raw))
                }
                JSONObject(raw).optString("text", "")
            }
        } catch (e: IOException) {
            throw GroqException("Network error. Check your connection.")
        }
    }

    private fun errorMessage(code: Int, raw: String): String {
        val apiMessage = try {
            JSONObject(raw).optJSONObject("error")?.optString("message")
        } catch (e: Exception) {
            null
        }
        return when (code) {
            401 -> "Invalid Groq API key. Check it in the app."
            413 -> "Recording is too large."
            429 -> "Groq rate limit reached. Try again in a moment."
            else -> apiMessage?.takeIf { it.isNotBlank() } ?: "Groq error ($code)."
        }
    }
}
