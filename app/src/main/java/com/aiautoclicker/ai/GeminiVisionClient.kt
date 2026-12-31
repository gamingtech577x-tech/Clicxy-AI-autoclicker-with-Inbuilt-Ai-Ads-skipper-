package com.aiautoclicker.ai

import android.graphics.Bitmap
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Lightweight zero-dependency REST client for Google AI Studio's Free Tier Gemini Vision models
 * (default: `gemini-3.5-flash-lite`).
 *
 * Follows Gemini 3.5+ API rules:
 * - Authenticates via `x-goog-api-key` header (never leaks key in URL logs).
 * - Omits deprecated `temperature`, `top_p`, `top_k`, and penalty parameters.
 * - Uses `responseMimeType = "application/json"` for compact, low-token structured replies.
 */
object GeminiVisionClient {

    private const val BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models"
    private const val MAX_IMAGE_DIM = 512
    private const val JPEG_QUALITY = 62
    private const val CONNECT_TIMEOUT_MS = 4500
    private const val READ_TIMEOUT_MS = 8500

    private val AD_JUDGE_PROMPT = """
        You are an expert Android screen watcher inside an Ad Skipper app.
        Inspect this screenshot like a sharp human eye.

        FIRST, decide if this screen is a REAL FULL-SCREEN ADVERTISEMENT:
        - YES: full-screen video ad, interstitial ad, playable ad, full-screen app-install endcard, OR a Google Play inline install bottom-sheet overlay covering an ad.
        - NO (set is_fullscreen_ad=false, action="none"):
          * Normal apps, games, quizzes, math/earning apps, "My Offers", "Super Offer", "Reward 11/25"
          * Small top/bottom banner ads embedded inside a normal app screen
          * The full standalone Google Play Store app (with Games/Apps/Books/Kids bottom tabs)
          * Home screen, system dialogs, Settings, payment/UPI/OTP/password screens

        IF it IS a real full-screen ad:
        1. PLAY STORE OVERLAY RULE: If a Google Play inline install sheet/modal is covering an ad (showing "Google Play", app icon, rating, "Install", and an "×" close button on the sheet header), set is_fullscreen_ad=true, ad_type="play_overlay", countdown_active=false, action="tap", and return the EXACT center of that "×" close button (NEVER Install, Search, or screenshots).
        2. TIMER / COUNTDOWN RULE: If ANY countdown timer or progress ring is running (examples: "Skip in 5s", "Reward in 12s", "Close in 4", "Ad 0:15", circular timer showing a number like "8", or no dismiss button yet while video plays):
           - Set countdown_active=true
           - Set action="wait"
           - Set wait_seconds to the exact integer seconds remaining (1..60; estimate 4 if a progress bar is moving with no number).
           - Set x=null, y=null! NEVER tap during a timer.
        3. READY TO CLOSE RULE: ONLY when a REAL Skip, Close, or "×" button is visibly unlocked right now (in a corner/top header — NEVER a fake X drawn inside ad art, NEVER Install/Download/Open/Play/Claim/Mute/Sound/Info/AdChoices/Search), set countdown_active=false, action="tap", wait_seconds=0, and give its EXACT center coordinates on a 0..1000 normalized grid (x=0 left..1000 right, y=0 top..1000 bottom).
        4. If it is a real ad with NO timer and NO visible button yet, set action="wait", wait_seconds=3, x=null, y=null.

        Respond with ONLY compact JSON:
        {"is_fullscreen_ad":true|false,"confidence":0.0-1.0,"countdown_active":true|false,"wait_seconds":0,"ad_type":"video|interstitial|playable|app_install|play_overlay|none","action":"tap|wait|none","x":0-1000|null,"y":0-1000|null,"label":"short label","reason":"short 4-10 word explanation"}
    """.trimIndent()

    suspend fun analyzeAdScreen(
        bitmap: Bitmap,
        apiKey: String,
        modelId: String
    ): AiCallResult<AiAdVerdict> = withContext(Dispatchers.IO) {
        val jpegB64 = encodeScaledJpegBase64(bitmap)
            ?: return@withContext AiCallResult.Error("Failed to encode screenshot")
        val raw = postGenerateContent(apiKey, modelId, AD_JUDGE_PROMPT, jpegB64)
        when (raw) {
            is AiCallResult.Success -> {
                val parsed = GeminiResponseParser.parseAdVerdict(raw.value)
                    ?: return@withContext AiCallResult.Error("Invalid AI JSON response")
                AiCallResult.Success(parsed)
            }
            is AiCallResult.RateLimited -> raw
            is AiCallResult.Error -> raw
        }
    }

    suspend fun findSmartClickTarget(
        bitmap: Bitmap,
        userGoal: String,
        apiKey: String,
        modelId: String
    ): AiCallResult<AiClickTarget> = withContext(Dispatchers.IO) {
        val cleanedGoal = userGoal.trim().take(280)
        if (cleanedGoal.isEmpty()) {
            return@withContext AiCallResult.Error("Enter an AI click goal first")
        }
        val prompt = """
            You are a fast Android UI assistant inside an Auto Clicker app.
            User goal: "$cleanedGoal"

            Locate the single best clickable button/element matching the goal right now.
            Do NOT tap payment/purchase/password/uninstall buttons or Clicxy's own floating toolbar/AD MONITOR overlay.
            Return coordinates on a 0..1000 normalized grid (x=0 left..1000 right, y=0 top..1000 bottom).
            If the button has a STATIC repeating text label (like "Next", "Claim", "Continue", "OK", "Submit" — NOT a changing number/quiz answer!), set reusable=true and put its exact visible text in match_text so the app can click it instantly offline next time.

            Respond with ONLY compact JSON:
            {"found":true|false,"confidence":0.0-1.0,"x":0-1000|null,"y":0-1000|null,"label":"short button text","reusable":true|false,"match_text":"","reason":"short 3-8 word reason"}
        """.trimIndent()
        val jpegB64 = encodeScaledJpegBase64(bitmap)
            ?: return@withContext AiCallResult.Error("Failed to encode screenshot")
        val raw = postGenerateContent(apiKey, modelId, prompt, jpegB64)
        when (raw) {
            is AiCallResult.Success -> {
                val parsed = GeminiResponseParser.parseClickTarget(raw.value)
                    ?: return@withContext AiCallResult.Error("Invalid AI JSON response")
                AiCallResult.Success(parsed)
            }
            is AiCallResult.RateLimited -> raw
            is AiCallResult.Error -> raw
        }
    }

    suspend fun generateMacroFromPrompt(
        userPrompt: String,
        screenshot: Bitmap?,
        apiKey: String,
        modelId: String
    ): AiCallResult<AiGeneratedMacro> = withContext(Dispatchers.IO) {
        val cleaned = userPrompt.trim().take(500)
        if (cleaned.isEmpty()) {
            return@withContext AiCallResult.Error("Describe the macro you want to create")
        }
        val hasShot = screenshot != null
        val prompt = """
            You are an Android automation macro builder inside the Clicxy Auto Clicker app.
            Convert the user's request into a valid ordered macro JSON.

            User request: "$cleaned"
            ${if (hasShot) "A screenshot of the current screen is attached. Use it to determine exact 0..1000 coordinates (x=0 left..1000 right, y=0 top..1000 bottom) for buttons mentioned by the user." else "No screenshot is attached. Prefer OCR_MATCH with exact button text when the user names a button/label, or use sensible 0..1000 screen coordinates (center=500,500; top-right=900,80; bottom-center=500,850) when the user specifies a location."}

            Allowed action types:
            - "FIXED_TAP": tap at x,y (0..1000)
            - "OCR_MATCH": find and tap visible text matching "text"
            - "DELAY": wait "duration_ms" milliseconds
            - "REPEAT": repeat "repeat_count" times starting from 0-based "repeat_from_index"

            Rules:
            - Include realistic delay_before_ms (e.g. 100) and delay_after_ms (e.g. 250-500).
            - Never create actions targeting payment/UPI/OTP/password/uninstall or Clicxy overlays.
            - Keep the macro concise (1 to 12 actions).

            Respond with ONLY compact JSON:
            {"name":"Short Name","repeat_mode":"ONCE|COUNT|INFINITE","repeat_count":1,"actions":[{"type":"FIXED_TAP|OCR_MATCH|DELAY|REPEAT","label":"Step name","x":500,"y":500,"text":"","delay_before_ms":100,"delay_after_ms":300,"duration_ms":1000,"repeat_count":2,"repeat_from_index":0}]}
        """.trimIndent()
        val jpegB64 = screenshot?.let { encodeScaledJpegBase64(it) }
        val raw = postGenerateContent(apiKey, modelId, prompt, jpegB64)
        when (raw) {
            is AiCallResult.Success -> {
                val parsed = GeminiResponseParser.parseGeneratedMacro(raw.value)
                    ?: return@withContext AiCallResult.Error("AI returned an invalid macro format")
                AiCallResult.Success(parsed)
            }
            is AiCallResult.RateLimited -> raw
            is AiCallResult.Error -> raw
        }
    }

    suspend fun testConnection(apiKey: String, modelId: String): AiCallResult<String> =
        withContext(Dispatchers.IO) {
            val raw = postGenerateContent(
                apiKey = apiKey,
                modelId = modelId,
                prompt = "Reply with ONLY compact JSON: {\"ok\":true,\"model\":\"ok\"}",
                imageJpegBase64 = null
            )
            when (raw) {
                is AiCallResult.Success -> AiCallResult.Success("Connected to ${modelId.trim()}")
                is AiCallResult.RateLimited -> raw
                is AiCallResult.Error -> raw
            }
        }

    private fun postGenerateContent(
        apiKey: String,
        modelId: String,
        prompt: String,
        imageJpegBase64: String?
    ): AiCallResult<String> {
        val key = apiKey.trim()
        val model = modelId.trim().removePrefix("models/")
        if (key.isEmpty()) return AiCallResult.Error("Gemini API key is missing")
        if (model.isEmpty()) return AiCallResult.Error("Model ID is empty")

        val endpoint = "$BASE_URL/$model:generateContent"
        var conn: HttpURLConnection? = null
        return try {
            val parts = JSONArray().apply {
                put(JSONObject().put("text", prompt))
                if (imageJpegBase64 != null) {
                    put(
                        JSONObject().put(
                            "inline_data",
                            JSONObject()
                                .put("mime_type", "image/jpeg")
                                .put("data", imageJpegBase64)
                        )
                    )
                }
            }
            val body = JSONObject()
                .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
                .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))

            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("x-goog-api-key", key)
            }

            conn.outputStream.use { os ->
                os.write(body.toString().toByteArray(Charsets.UTF_8))
                os.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val respText = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()

            if (code == 429) {
                return AiCallResult.RateLimited("Free-tier rate limit hit (HTTP 429) — falling back locally", 60_000L)
            }
            if (code !in 200..299) {
                val errMsg = runCatching {
                    JSONObject(respText).optJSONObject("error")?.optString("message").orEmpty()
                }.getOrDefault("")
                return AiCallResult.Error(
                    if (errMsg.isNotBlank()) "HTTP $code: ${errMsg.take(120)}" else "HTTP $code error"
                )
            }

            val root = JSONObject(respText)
            val candidates = root.optJSONArray("candidates")
                ?: return AiCallResult.Error("No candidates returned")
            if (candidates.length() == 0) return AiCallResult.Error("Empty AI response")
            val contentParts = candidates.getJSONObject(0)
                .optJSONObject("content")
                ?.optJSONArray("parts")
                ?: return AiCallResult.Error("No text parts in AI response")

            val textBuilder = StringBuilder()
            for (i in 0 until contentParts.length()) {
                val t = contentParts.getJSONObject(i).optString("text", "")
                if (t.isNotEmpty()) textBuilder.append(t)
            }
            val finalStr = textBuilder.toString().trim()
            if (finalStr.isEmpty()) AiCallResult.Error("Empty text in AI response")
            else AiCallResult.Success(finalStr)
        } catch (t: Throwable) {
            AiCallResult.Error(t.message?.take(100) ?: t.javaClass.simpleName)
        } finally {
            conn?.disconnect()
        }
    }

    private fun encodeScaledJpegBase64(src: Bitmap): String? {
        return runCatching {
            val w = src.width
            val h = src.height
            if (w <= 0 || h <= 0) return null
            val maxDim = max(w, h)
            val scaled = if (maxDim > MAX_IMAGE_DIM) {
                val scale = MAX_IMAGE_DIM.toFloat() / maxDim.toFloat()
                Bitmap.createScaledBitmap(
                    src,
                    (w * scale).roundToInt().coerceAtLeast(1),
                    (h * scale).roundToInt().coerceAtLeast(1),
                    true
                )
            } else {
                src
            }
            try {
                val out = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            } finally {
                if (scaled !== src) scaled.recycle()
            }
        }.getOrNull()
    }
}
