package com.peakcut.mobile

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class ClipMetadata(
    val hookTitle: String,
    val description: String,
    val hashtags: String
)

object GeminiHookHelper {

    fun generateClipMetadata(
        apiKey: String,
        movieName: String,
        clipIndex: Int,
        startSec: Long
    ): ClipMetadata {
        val cleanMovie = movieName.substringBeforeLast(".")
            .replace(Regex("[._-]+"), " ")
            .trim()
            .ifBlank { "Movie" }

        val fallback = ClipMetadata(
            hookTitle = "Highlight #$clipIndex",
            description = "Best moment from $cleanMovie (Part $clipIndex) — Watch till the end!",
            hashtags = "#Shorts #Reels #MovieClips #ViralScene #Cinema #Trending"
        )

        if (apiKey.isBlank()) return fallback

        return try {
            val endpoint =
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$apiKey"
            val prompt =
                "For clip #$clipIndex (at ${startSec}s) from '$cleanMovie', return strict JSON with keys: " +
                "\"hook\" (4-6 word catchy title), \"description\" (1 engaging sentence), " +
                "\"hashtags\" (5-7 relevant hashtags starting with #). Return ONLY JSON."

            val body = JSONObject().put(
                "contents",
                JSONArray().put(
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", prompt))
                    )
                )
            )

            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8000
                readTimeout = 8000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            conn.outputStream.use { it.write(body.toString().toByteArray()) }

            if (conn.responseCode in 200..299) {
                val resp = conn.inputStream.bufferedReader().readText()
                val rawText = JSONObject(resp)
                    .getJSONArray("candidates")
                    .getJSONObject(0)
                    .getJSONObject("content")
                    .getJSONArray("parts")
                    .getJSONObject(0)
                    .getString("text")
                    .trim()
                    .removePrefix("```json")
                    .removePrefix("```")
                    .removeSuffix("```")
                    .trim()

                val parsed = JSONObject(rawText)
                ClipMetadata(
                    hookTitle = parsed.optString("hook", fallback.hookTitle).ifBlank { fallback.hookTitle },
                    description = parsed.optString("description", fallback.description).ifBlank { fallback.description },
                    hashtags = parsed.optString("hashtags", fallback.hashtags).ifBlank { fallback.hashtags }
                )
            } else {
                fallback
            }
        } catch (_: Exception) {
            fallback
        }
    }
}
