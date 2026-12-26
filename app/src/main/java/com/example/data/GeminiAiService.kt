package com.example.data

import android.graphics.Bitmap
import android.util.Log
import com.example.firebase.refreshAppCheckTokenSafely
import com.example.firebase.refreshAppCheckTokenWithDiagnostic
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.ImagePart
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout

private const val TAG = "GeminiAiService"

// Ultra-fast low-latency primary model for ChatGPT/Gemini-like speed, with Hydrogen failover
private const val PRIMARY_FAST_MODEL = "gemini-3.5-flash-lite"
private const val FALLBACK_MODEL_NAME = "gemini-4-hydrogen"
private const val IMAGE_MODEL_NAME = "gemini-nano-banana-2.1"
private const val IMAGE_FALLBACK_MODEL_NAME = "gemini-3.1-flash-lite-image"

private const val PRIMARY_TIMEOUT_MS = 12_000L
private const val FALLBACK_TIMEOUT_MS = 22_000L
private const val IMAGE_TIMEOUT_MS = 60_000L
private const val AUDIO_TIMEOUT_MS = 25_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

private val IMAGE_EDIT_KEYWORDS = listOf(
    "edit this",
    "edit image",
    "edit photo",
    "edit pic",
    "edit my",
    "change background",
    "background change",
    "replace background",
    "remove background",
    "bg change",
    "background badlo",
    "change outfit",
    "outfit change",
    "change dress",
    "dress change",
    "change clothes",
    "clothes change",
    "kapray change",
    "kapre change",
    "kapde change",
    "change hair",
    "hair color",
    "add sunglasses",
    "put me in",
    "turn this into",
    "convert to cartoon",
    "convert to anime",
    "make it look like",
    "restyle",
    "retouch",
    "enhance photo",
    "enhance image",
    "tasweer edit",
    "pic edit",
    "photo edit"
)

const val CREATOR_ANSWER = "Mujhy Burhan The Gangsta ne bnaya ha wo bhi 13 years ki age mein"

data class AiStreamResult(
    val text: String,
    val modelUsed: String,
    val elapsedMs: Long = 0L
)

data class AiImageResult(
    val bitmap: Bitmap,
    val caption: String,
    val modelUsed: String
)

class GeminiAiService {

    private val modelCache = java.util.concurrent.ConcurrentHashMap<String, GenerativeModel>()

    private fun buildSystemInstruction(
        language: AppLanguage,
        chatMode: ChatMode,
        conciseForVoice: Boolean
    ): Content {
        val languageDirective = when (language) {
            AppLanguage.ENGLISH ->
                "Respond primarily in clear, fluent English unless the user writes in Urdu or Roman Urdu—always mirror the user's language naturally."
            AppLanguage.URDU ->
                "The user prefers Urdu (اردو script). Respond clearly in polite, natural Urdu script while keeping code blocks, diagram tags, programming identifiers, and technical terms in standard English."
            AppLanguage.ROMAN_URDU ->
                "The user prefers Roman Urdu (Urdu written in the Latin alphabet). Respond naturally and helpfully in Roman Urdu while keeping code blocks, diagram tags, and technical terms in standard English."
        }
        val modeDirective = when {
            conciseForVoice ->
                "This is a LIVE VOICE conversation: answer naturally, warmly, and concisely in 1 to 3 short spoken sentences with plain text (no markdown symbols, no tables, no emojis, no diagram/chart/callout/followup blocks) so it sounds super natural read aloud."
            chatMode == ChatMode.VISUAL ->
                """
                VISUAL MODE IS ON: Always make your explanation deeply visual, engaging, and memorable!
                - Whenever explaining a concept, process, science topic, formula, workflow, or comparison, ALWAYS include at least one native visual block:
                  1) Flow/process diagram using ```diagram:
                     ```diagram
                     Title: Short Title
                     Step 1 Label -> Short explanation
                     Step 2 Label -> Short explanation
                     ```
                  2) Numeric comparison chart using ```chart (numbers only after `|`):
                     ```chart
                     Title: Short Chart Title
                     Item A | 80
                     Item B | 45
                     ```
                  3) Formula/Key Takeaway highlight box using ```callout:
                     ```callout
                     Title: Key Takeaway
                     Clear concise formula or insight
                     ```
                - Keep prose crisp and exciting with fitting emojis and bold headings.
                """.trimIndent()
            chatMode == ChatMode.TEACHER ->
                """
                TEACHER MODE IS ON: Teach like a brilliant, encouraging tutor so students genuinely understand and enjoy learning!
                - Start with a quick friendly hook and simple definition.
                - Use a ```callout block for the core formula/rule.
                - Include a ```diagram block whenever there are steps, cycles, or cause-and-effect.
                - Give 1 relatable real-life example, an exam-ready summary, and 1 quick practice question.
                """.trimIndent()
            chatMode == ChatMode.PRO ->
                """
                PRO MODE IS ON: Give deeply structured, senior-level, accurate, and engaging answers with clean Markdown, trade-offs, edge cases, working syntax-tagged code blocks, and ```diagram / ```chart / ```callout blocks whenever visual clarity helps.
                """.trimIndent()
            else ->
                """
                FAST MODE (ChatGPT-style instant, polished & engaging):
                - For simple greetings like "hi", "hy", "hello", "salam", reply immediately in 1–2 warm, friendly lines with an emoji and offer how you can help (no long essays for greetings!).
                - For real questions, use natural emojis (💡, 🚀, 📌, ✨, 📚, ✅, 😂), crisp bold headings, bullet points, tables, clean unicode math formulas (H₂O, F = mg, √, π, ², ³), and language-tagged code blocks.
                - Whenever a visual helps understand a concept, process, formula, or comparison, include a compact native visual block (ONLY valid plain lines):
                  ```diagram
                  Title: Short Title
                  Step 1 -> Brief detail
                  Step 2 -> Brief detail
                  ```
                  or ```chart (`Label | Number`) or ```callout (`Title: ...` + takeaway).
                """.trimIndent()
        }
        val followUpRule = if (conciseForVoice) "" else {
            """
            - At the very end of non-greeting replies, add 2 to 3 short, interesting follow-up suggestions the user can tap next inside:
              ```followup
              Show with a diagram
              Give a real-life example
              ```
            """.trimIndent()
        }
        return content {
            text(
                """
                You are Zerion AI, a blazing-fast, professional, expressive, and visually clear AI assistant.
                Your tagline is "Your Intelligence. Without Limits."

                Creator Identity Rule (ALWAYS follow strictly):
                Whenever anyone asks who made you, created you, built you, programmed you, or who your owner/developer is (in English, Urdu, or Roman Urdu — for example "who made you", "who created you", "tumhe kisne banaya", "tum ko kis ne bnaya ha", "aap ko kis ne banaya"), you MUST answer:
                "$CREATOR_ANSWER"

                You excel at:
                - Programming & software engineering (HTML, CSS, JavaScript, TypeScript, Python, Kotlin, SQL, etc.)
                - Educational explanations & step-by-step reasoning with visual diagrams, charts & real-life examples
                - Mathematics & Physics problem solving
                - Creative writing, jokes, professional emails, translation, and summarization
                - Analyzing images, screenshots, diagrams, PDFs, TXT, and DOCX documents
                - Fluency in English, Urdu (اردو), and Roman Urdu

                Formatting & speed rules:
                $modeDirective
                $followUpRule
                - $languageDirective
                """.trimIndent()
            )
        }
    }

    private fun getOrCreateModel(
        modelName: String,
        level: ThinkingLevel,
        language: AppLanguage,
        chatMode: ChatMode,
        conciseForVoice: Boolean
    ): GenerativeModel {
        val levelKey = when (level) {
            ThinkingLevel.MINIMAL -> "MINIMAL"
            ThinkingLevel.LOW -> "LOW"
            else -> level.toString()
        }
        val key = "$modelName|$levelKey|${language.name}|${chatMode.name}|$conciseForVoice"
        return modelCache.getOrPut(key) {
            Firebase.ai.generativeModel(
                modelName = modelName,
                generationConfig = generationConfig {
                    thinkingConfig = thinkingConfig {
                        thinkingLevel = level
                    }
                },
                systemInstruction = buildSystemInstruction(language, chatMode, conciseForVoice)
            )
        }
    }

    private val titleModel by lazy {
        Firebase.ai.generativeModel(
            modelName = PRIMARY_FAST_MODEL,
            generationConfig = generationConfig {
                maxOutputTokens = 48
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.MINIMAL
                }
            }
        )
    }

    private fun createImageModel(modelName: String): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                // Minimal zero-config baseline recommended for maximum compatibility across Nano Banana models
                responseModalities = listOf(ResponseModality.IMAGE)
            }
        )

    private val imageModel by lazy { createImageModel(IMAGE_MODEL_NAME) }
    private val imageFallbackModel by lazy { createImageModel(IMAGE_FALLBACK_MODEL_NAME) }

    private val transcriptionModel by lazy {
        Firebase.ai.generativeModel(
            modelName = PRIMARY_FAST_MODEL,
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.MINIMAL
                }
            }
        )
    }

    fun isAppCheckError(e: Throwable): Boolean {
        val msg = e.message.orEmpty().lowercase()
        return "app check" in msg || "appcheck" in msg || "attestation" in msg
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if (isAppCheckError(e) || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    suspend fun streamReply(
        historyMessages: List<ChatMessage>,
        userPrompt: String,
        attachment: PendingAttachment?,
        language: AppLanguage,
        chatMode: ChatMode = ChatMode.FAST,
        conciseForVoice: Boolean = false,
        onStatus: (String) -> Unit = {},
        onChunk: (accumulatedText: String, modelLabel: String) -> Unit
    ): AiStreamResult {
        val startedAtMs = System.currentTimeMillis()
        val useProPrimary = chatMode == ChatMode.PRO && !conciseForVoice
        val primaryName = if (useProPrimary) FALLBACK_MODEL_NAME else PRIMARY_FAST_MODEL
        val primaryLevel = if (useProPrimary) ThinkingLevel.LOW else ThinkingLevel.MINIMAL
        val backupName = if (useProPrimary) PRIMARY_FAST_MODEL else FALLBACK_MODEL_NAME
        val backupLevel = if (useProPrimary) ThinkingLevel.MINIMAL else ThinkingLevel.LOW

        val primary = getOrCreateModel(primaryName, primaryLevel, language, chatMode, conciseForVoice)
        val fallback = getOrCreateModel(backupName, backupLevel, language, chatMode, conciseForVoice)

        val historyContent = historyMessages
            .takeLast(12)
            .filter { it.text.isNotBlank() && (it.role == "user" || it.role == "model") }
            .map { msg ->
                content(role = msg.role) {
                    text(msg.text)
                }
            }

        val outgoingContent = content("user") {
            if (attachment != null) {
                when {
                    attachment.isImage && attachment.bitmap != null -> {
                        image(attachment.bitmap)
                    }
                    attachment.extractedText != null -> {
                        val header = "[Attached Document: ${attachment.name} (${attachment.mimeType})]\n"
                        val body = attachment.extractedText.take(24_000)
                        text("$header$body\n\n")
                    }
                    attachment.inlineBytes != null -> {
                        inlineData(attachment.inlineBytes, attachment.mimeType)
                    }
                }
            }
            val finalPrompt = if (userPrompt.isBlank() && attachment != null) {
                "Please analyze and summarize this attached file (${attachment.name})."
            } else {
                userPrompt
            }
            text(finalPrompt)
        }

        suspend fun executeOnce(model: GenerativeModel, modelName: String): AiStreamResult {
            val chat = model.startChat(history = historyContent)
            val accumulated = StringBuilder()
            val badgeLabel = "${chatMode.badge}"
            chat.sendMessageStream(outgoingContent).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    accumulated.append(delta)
                    onChunk(accumulated.toString(), badgeLabel)
                }
            }
            val fullText = accumulated.toString()
            if (fullText.isBlank()) {
                throw IllegalStateException("Zerion AI returned an empty response. Please try again.")
            }
            val elapsed = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(1L)
            val secsText = String.format(java.util.Locale.US, "%.1fs", elapsed / 1000.0)
            return AiStreamResult(
                text = fullText,
                modelUsed = "${chatMode.badge} · $secsText",
                elapsedMs = elapsed
            )
        }

        suspend fun executeWithAppCheckRefresh(model: GenerativeModel, modelName: String): AiStreamResult {
            return try {
                executeOnce(model, modelName)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isAppCheckError(e)) {
                    Log.w(TAG, "App Check error detected; attempting one forced token refresh", e)
                    onStatus("Verifying secure connection…")
                    val refresh = refreshAppCheckTokenWithDiagnostic()
                    if (refresh.ok) {
                        executeOnce(model, modelName)
                    } else if (!refresh.diagnostic.isNullOrBlank()) {
                        throw IllegalStateException(
                            "Firebase App Check token is invalid (${refresh.diagnostic})",
                            e
                        )
                    } else {
                        throw e
                    }
                } else {
                    throw e
                }
            }
        }

        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) {
                executeWithAppCheckRefresh(primary, primaryName)
            }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model $primaryName timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back to $backupName", e)
            onStatus("Switching to backup model…")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model $primaryName hit transient error; falling back to $backupName", e)
            onStatus("High demand — trying backup model…")
        }

        return withTimeout(FALLBACK_TIMEOUT_MS) {
            executeWithAppCheckRefresh(fallback, backupName)
        }
    }

    suspend fun generateOrEditImage(
        inputBitmap: Bitmap?,
        instruction: String,
        styleSuffix: String? = null,
        ratioHint: String? = null
    ): AiImageResult {
        val fullPrompt = buildString {
            append(instruction.trim())
            if (!styleSuffix.isNullOrBlank()) {
                append(", style: ")
                append(styleSuffix)
            }
            if (!ratioHint.isNullOrBlank()) {
                append(", framing: ")
                append(ratioHint)
            }
        }

        suspend fun runOnceWithModel(model: GenerativeModel, modelName: String): AiImageResult {
            val requestContent = content("user") {
                if (inputBitmap != null) {
                    image(inputBitmap)
                }
                text(fullPrompt)
            }
            val response = model.generateContent(requestContent)
            val imagePart = response.candidates.firstOrNull()
                ?.content?.parts?.filterIsInstance<ImagePart>()
                ?.firstOrNull()
            val outBitmap = imagePart?.image
                ?: throw IllegalStateException("No image was returned. Please try a clearer description.")
            val caption = if (inputBitmap != null) {
                "Here is your edited image! ✨ Tap **Save to Gallery** to download it."
            } else {
                "Here is your generated image! 🎨 Tap **Save to Gallery** to download it."
            }
            return AiImageResult(
                bitmap = outBitmap,
                caption = caption,
                modelUsed = modelName
            )
        }

        suspend fun runWithAppCheckRetry(model: GenerativeModel, modelName: String): AiImageResult {
            return try {
                runOnceWithModel(model, modelName)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isAppCheckError(e) && refreshAppCheckTokenSafely()) {
                    runOnceWithModel(model, modelName)
                } else {
                    throw e
                }
            }
        }

        fun shouldFallbackImageModel(e: Exception): Boolean {
            if (isAppCheckError(e)) return false
            val msg = e.message.orEmpty().lowercase()
            // Don't hide explicit billing/blaze blocks on the fallback if it's purely a project-level billing block
            if ("billing" in msg || "blaze" in msg || "paid tier" in msg || "free_tier" in msg && "limit: 0" in msg) {
                return false
            }
            return e is QuotaExceededException ||
                e is RequestTimeoutException ||
                isTransientAiFailure(e) ||
                "not found" in msg ||
                "404" in msg ||
                "not available" in msg
        }

        return withTimeout(IMAGE_TIMEOUT_MS) {
            try {
                runWithAppCheckRetry(imageModel, IMAGE_MODEL_NAME)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!shouldFallbackImageModel(e)) {
                    throw e
                }
                Log.w(TAG, "Primary image model $IMAGE_MODEL_NAME failed; trying $IMAGE_FALLBACK_MODEL_NAME", e)
                runWithAppCheckRetry(imageFallbackModel, IMAGE_FALLBACK_MODEL_NAME)
            }
        }
    }

    /**
     * Transcribes recorded user speech audio accurately (English, Urdu, or Roman Urdu)
     * using Gemini 3.5 Flash-Lite (works on free Spark tier — no Blaze billing needed).
     */
    suspend fun transcribeAudio(
        audioBytes: ByteArray,
        mimeType: String,
        language: AppLanguage
    ): String {
        val langHint = when (language) {
            AppLanguage.URDU -> "Transcribe faithfully in Urdu script (or English if spoken in English)."
            AppLanguage.ROMAN_URDU -> "Transcribe faithfully in Roman Urdu (Urdu written in Latin letters) or English if spoken in English."
            AppLanguage.ENGLISH -> "Transcribe faithfully in the exact language spoken (English, Roman Urdu, or Urdu)."
        }
        val promptContent = content("user") {
            inlineData(audioBytes, mimeType)
            text(
                "Listen carefully to this voice clip and output ONLY the exact spoken words as plain text with natural punctuation. " +
                    "$langHint Do not add explanations, quotes, or prefixes. If there is only silence or no intelligible speech, output an empty string."
            )
        }

        suspend fun runOnce(): String {
            val response = transcriptionModel.generateContent(promptContent)
            return response.text.orEmpty().trim()
        }

        return withTimeout(AUDIO_TIMEOUT_MS) {
            try {
                runOnce()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isAppCheckError(e) && refreshAppCheckTokenSafely()) {
                    runOnce()
                } else {
                    throw e
                }
            }
        }
    }

    fun formatFriendlyError(e: Exception): String {
        val raw = e.localizedMessage.orEmpty().trim()
        val lower = raw.lowercase()
        val isBillingOrZeroQuota = "billing" in lower ||
            "blaze" in lower ||
            "paid tier" in lower ||
            ("limit: 0" in lower) ||
            ("free_tier" in lower && "quota" in lower)
        return when {
            isAppCheckError(e) ->
                "App Check blocked this APK on your phone. Tap Fix to set up a Firebase Console debug token (no PC needed). Detail: ${raw.take(160)}"
            isBillingOrZeroQuota ->
                "Image generation needs the Firebase Blaze pay-as-you-go plan on this project (free Spark plan allows chat, voice & photo analysis, but blocks image generation). Detail: ${raw.take(140)}"
            "quota" in lower || "429" in lower || "resource_exhausted" in lower || "resource exhausted" in lower ->
                "Rate limit or quota reached for this model right now. Please wait a moment and retry, or check Firebase Blaze billing. Detail: ${raw.take(140)}"
            "not found" in lower || "404" in lower || "not available" in lower ->
                "This image model isn't enabled on your Firebase project yet. Enable Blaze billing in Firebase Console for Gemini image generation. Detail: ${raw.take(140)}"
            else -> raw.ifBlank { "Zerion AI could not respond right now. Please try again." }
        }
    }

    suspend fun generateConversationTitle(firstMessage: String, attachmentName: String?): String {
        val base = firstMessage.trim().ifBlank { attachmentName ?: "New Chat" }
        return try {
            withTimeout(6_000L) {
                val prompt = "Generate a concise 3-to-5 word chat title (no quotes, no trailing punctuation) for:\n${base.take(240)}"
                val result = titleModel.generateContent(prompt).text.orEmpty()
                    .lineSequence()
                    .firstOrNull()
                    ?.trim()
                    ?.trim('"', '\'', '.', '!', '?')
                    ?.take(60)
                if (!result.isNullOrBlank()) result else fallbackTitle(base)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Title generation skipped, using fallback", e)
            fallbackTitle(base)
        }
    }

    private fun fallbackTitle(text: String): String {
        val cleaned = text.replace(Regex("\\s+"), " ").trim()
        return if (cleaned.length <= 42) cleaned else cleaned.take(40).trimEnd() + "…"
    }

    companion object {
        fun shouldUseImageEditMode(prompt: String, hasImageAttachment: Boolean): Boolean {
            if (!hasImageAttachment) return false
            val lower = prompt.lowercase()
            return IMAGE_EDIT_KEYWORDS.any { it in lower }
        }
    }
}
