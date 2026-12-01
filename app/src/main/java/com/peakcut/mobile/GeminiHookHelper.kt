package com.peakcut.mobile

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object GeminiHookHelper {

    fun generateHookTitle(
        apiKey: String,
        movieName: String,
        clipIndex: Int,
        startSec: Long
    ): String {
        if (apiKey.isBlank()) return ""
        return try {
            val endpoint =
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$apiKey"
            val prompt =
                "Write a 4 to 6 word catchy viral short-video hook title for clip #$clipIndex " +
                "(around ${startSec}s) of '$movieName'. Return only the plain title text, no quotes."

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
                val json = JSONObject(resp)
                json.getJSONArray("candidates")
                    .getJSONObject(0)
                    .getJSONObject("content")
                    .getJSONArray("parts")
                    .getJSONObject(0)
                    .getString("text")
                    .trim()
            } else {
                ""
            }
        } catch (_: Exception) {
            ""
        }
    }
}
