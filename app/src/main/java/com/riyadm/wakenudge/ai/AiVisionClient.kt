package com.riyadm.wakenudge.ai

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** The AI's answer to one photo: [pass] and a short human-readable [reason] (empty when the model gave none). */
data class AiVerdict(val pass: Boolean, val reason: String)

/**
 * Minimal client for any OpenAI-compatible chat-completions endpoint (OpenAI, OpenRouter, Ollama, llama.cpp, ...).
 * Uses plain [HttpURLConnection] so the app needs no extra networking dependency. The API key is only ever put in the
 * Authorization header: it is never logged, never included in an error message, and redacted from error bodies.
 */
object AiVisionClient {
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 45_000
    private const val MAX_RESPONSE_BYTES = 64 * 1024
    private const val MAX_ERROR_SNIPPET = 200

    /**
     * Sends [prompt] together with the JPEG (base64, no data-URI prefix) in [jpegBase64] and parses the reply as
     * `{"pass": bool, "reason": string}`. Never throws: network, HTTP and parsing problems come back as a failure.
     */
    suspend fun verify(baseUrl: String, apiKey: String, model: String, prompt: String, jpegBase64: String): Result<AiVerdict> =
        withContext(Dispatchers.IO) {
            try {
                val body = requestChat(baseUrl, apiKey, buildVisionRequestBody(model, prompt, jpegBase64))
                extractVerdict(body)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    /** Sends a tiny text-only message to check that the endpoint, key and model work. Returns the model's reply. */
    suspend fun testConnection(baseUrl: String, apiKey: String, model: String): Result<String> =
        withContext(Dispatchers.IO) {
            try {
                val content = requestChat(baseUrl, apiKey, buildTextRequestBody(model, "ping"))
                Result.success(content.trim().take(200).ifBlank { "OK" })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    // ---- pure helpers (unit-tested, no network) ------------------------------------------------------------------

    /** `{baseUrl}/chat/completions`, with trailing slashes dropped and `https://` assumed when no scheme is given. */
    internal fun chatCompletionsUrl(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        require(trimmed.isNotEmpty()) { "AI base URL is not set" }
        val withScheme = if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            trimmed
        } else {
            "https://$trimmed"
        }
        return "$withScheme/chat/completions"
    }

    internal fun buildVisionRequestBody(model: String, prompt: String, jpegBase64: String): String = buildJsonObject {
        put("model", model.trim())
        putJsonArray("messages") {
            addJsonObject {
                put("role", "user")
                putJsonArray("content") {
                    addJsonObject {
                        put("type", "text")
                        put("text", prompt)
                    }
                    addJsonObject {
                        put("type", "image_url")
                        putJsonObject("image_url") {
                            put("url", "data:image/jpeg;base64,${jpegBase64.trim()}")
                        }
                    }
                }
            }
        }
    }.toString()

    internal fun buildTextRequestBody(model: String, prompt: String): String = buildJsonObject {
        put("model", model.trim())
        putJsonArray("messages") {
            addJsonObject {
                put("role", "user")
                put("content", prompt)
            }
        }
    }.toString()

    /** `choices[0].message.content` from an OpenAI-compatible response; handles string or array-of-parts content. */
    internal fun parseChatContent(body: String): String? {
        val root = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: return null
        val choices = root["choices"] as? JsonArray ?: return null
        val message = (choices.firstOrNull() as? JsonObject)?.get("message") as? JsonObject ?: return null
        return when (val content = message["content"]) {
            is JsonPrimitive -> content.contentOrNull
            is JsonArray -> content.mapNotNull { part ->
                ((part as? JsonObject)?.get("text") as? JsonPrimitive)?.contentOrNull
            }.joinToString("\n").takeIf { it.isNotBlank() }
            else -> null
        }
    }

    /** Extracts `error.message` (or `error` / `detail`) from an error-shaped response body, for a readable failure. */
    internal fun parseApiError(body: String): String? {
        val root = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: return null
        val error = root["error"]
        val message = when (error) {
            is JsonObject -> (error["message"] as? JsonPrimitive)?.contentOrNull
            is JsonPrimitive -> error.contentOrNull
            else -> (root["detail"] as? JsonPrimitive)?.contentOrNull
        }
        return message?.trim()?.takeIf { it.isNotEmpty() }
    }

    /**
     * Reads the model's reply text as a verdict. Tolerates markdown fences and chatter around the JSON by scanning for
     * the first balanced `{...}` object that has a `pass` key. `pass` must be a boolean or the string "true"/"false";
     * anything else is a failure, so a malformed reply can never count as a pass.
     */
    internal fun parseVerdict(content: String): Result<AiVerdict> {
        val obj = extractVerdictJson(content)
            ?: return Result.failure(IOException("AI reply was not valid JSON"))
        val pass = parsePass(obj["pass"])
            ?: return Result.failure(IOException("AI reply had no pass/fail verdict"))
        val reason = (obj["reason"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().take(240)
        return Result.success(AiVerdict(pass, reason))
    }

    /** The first JSON object in [text] that carries a `pass` key (or the first object if none has one). */
    internal fun extractVerdictJson(text: String): JsonObject? {
        var first: JsonObject? = null
        var i = 0
        while (i < text.length) {
            if (text[i] == '{') {
                val end = matchingBrace(text, i)
                if (end > i) {
                    val obj = runCatching { Json.parseToJsonElement(text.substring(i, end + 1)) }.getOrNull() as? JsonObject
                    if (obj != null) {
                        if (obj.containsKey("pass")) return obj
                        if (first == null) first = obj
                    }
                }
            }
            i++
        }
        return first
    }

    /** Index of the `}` matching the `{` at [start], skipping braces inside strings; -1 if unbalanced. */
    private fun matchingBrace(text: String, start: Int): Int {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until text.length) {
            val c = text[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
            } else {
                when (c) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return i
                    }
                }
            }
        }
        return -1
    }

    /** Boolean true/false, or the strings "true"/"false" (case-insensitive). Anything else is null (not a verdict). */
    internal fun parsePass(element: JsonElement?): Boolean? {
        val primitive = element as? JsonPrimitive ?: return null
        primitive.booleanOrNull?.let { return it }
        return when (primitive.contentOrNull?.trim()?.lowercase()) {
            "true" -> true
            "false" -> false
            else -> null
        }
    }

    // ---- HTTP ----------------------------------------------------------------------------------------------------

    private fun requestChat(baseUrl: String, apiKey: String, body: String): String {
        val key = apiKey.trim()
        val connection = (URL(chatCompletionsUrl(baseUrl)).openConnection() as? HttpURLConnection)
            ?: throw IOException("Unsupported AI endpoint")
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.doOutput = true
            connection.useCaches = false
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Accept", "application/json")
            if (key.isNotEmpty()) connection.setRequestProperty("Authorization", "Bearer $key")
            val payload = body.toByteArray(Charsets.UTF_8)
            connection.setFixedLengthStreamingMode(payload.size)
            connection.outputStream.use { it.write(payload) }

            val code = connection.responseCode
            val stream: InputStream? = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.use { readCapped(it) }.orEmpty()
            if (code !in 200..299) {
                var snippet = text.replace(Regex("\\s+"), " ").trim()
                if (key.isNotEmpty()) snippet = snippet.replace(key, "***")
                snippet = snippet.take(MAX_ERROR_SNIPPET)
                throw IOException("AI request failed (HTTP $code)" + if (snippet.isNotEmpty()) ": $snippet" else "")
            }
            return text
        } finally {
            connection.disconnect()
        }
    }

    private fun readCapped(stream: InputStream, limit: Int = MAX_RESPONSE_BYTES): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (out.size() < limit) {
            val n = stream.read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        return out.toByteArray().toString(Charsets.UTF_8)
    }
}

/** Reads `choices[0].message.content` and turns it into a verdict; a readable failure when the reply is unusable. */
internal fun extractVerdict(responseBody: String): Result<AiVerdict> {
    val content = AiVisionClient.parseChatContent(responseBody)
        ?: return Result.failure(IOException(AiVisionClient.parseApiError(responseBody) ?: "AI returned an unexpected response"))
    return AiVisionClient.parseVerdict(content)
}
