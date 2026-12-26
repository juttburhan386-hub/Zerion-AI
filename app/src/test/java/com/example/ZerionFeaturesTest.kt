package com.example

import com.example.data.CREATOR_ANSWER
import com.example.data.GeminiAiService
import com.example.data.ChatMode
import com.example.ui.components.extractFollowUps
import com.example.voice.VoiceController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZerionFeaturesTest {

    @Test
    fun creatorAnswerMatchesRequestedMessage() {
        assertEquals(
            "Mujhy Burhan The Gangsta ne bnaya ha wo bhi 13 years ki age mein",
            CREATOR_ANSWER
        )
    }

    @Test
    fun detectsImageEditPromptsOnlyWhenImageAttached() {
        assertTrue(GeminiAiService.shouldUseImageEditMode("background change karo sunset beach", hasImageAttachment = true))
        assertTrue(GeminiAiService.shouldUseImageEditMode("outfit change karo black jacket mein", hasImageAttachment = true))
        assertTrue(GeminiAiService.shouldUseImageEditMode("Please edit this photo lighting", hasImageAttachment = true))
        assertFalse(GeminiAiService.shouldUseImageEditMode("background change karo", hasImageAttachment = false))
        assertFalse(GeminiAiService.shouldUseImageEditMode("Explain what is in this picture", hasImageAttachment = true))
    }

    @Test
    fun formatsAppCheckErrorsActionably() {
        val service = GeminiAiService()
        val msg = service.formatFriendlyError(IllegalStateException("Firebase App Check token is invalid."))
        assertTrue(msg.contains("App Check", ignoreCase = true))
        assertTrue(msg.contains("Firebase Console", ignoreCase = true) || msg.contains("Detail:", ignoreCase = true))
    }

    @Test
    fun resolvesSafeVoiceLocales() {
        assertEquals("en-US", VoiceController.resolveRecognitionLocale("en-PK"))
        assertEquals("ur-PK", VoiceController.resolveRecognitionLocale("ur-PK"))
        assertEquals("ur-PK", VoiceController.resolveRecognitionLocale("ur"))
        assertEquals("en-US", VoiceController.resolveRecognitionLocale(""))
        assertEquals("en-GB", VoiceController.resolveRecognitionLocale("en-GB"))
        assertEquals("en-US", VoiceController.resolveTtsLocale("en-PK"))
        assertEquals("ur-PK", VoiceController.resolveTtsLocale("ur-PK"))
    }

    @Test
    fun distinguishesBillingErrorFromRateLimit() {
        val service = GeminiAiService()
        val billingMsg = service.formatFriendlyError(
            IllegalStateException("Quota exceeded: free_tier limit: 0 for model gemini-nano-banana-2.1")
        )
        assertTrue(billingMsg.contains("Blaze", ignoreCase = true))
        assertTrue(billingMsg.contains("Detail:", ignoreCase = true))

        val rateLimitMsg = service.formatFriendlyError(
            IllegalStateException("429 RESOURCE_EXHAUSTED: too many requests")
        )
        assertTrue(rateLimitMsg.contains("Rate limit", ignoreCase = true) || rateLimitMsg.contains("wait", ignoreCase = true))
    }

    @Test
    fun extractsFollowUpsAndStripsTrailingBlock() {
        val raw = """
            Photosynthesis converts light into chemical energy.

            ```followup
            - Show with a diagram
            - Give a real-life example
            - Quiz me on this
            - Extra item ignored
            ```
        """.trimIndent()

        val parsed = extractFollowUps(raw)
        assertFalse(parsed.bodyMarkdown.contains("```followup"))
        assertTrue(parsed.bodyMarkdown.contains("Photosynthesis"))
        assertEquals(
            listOf("Show with a diagram", "Give a real-life example", "Quiz me on this"),
            parsed.followUps
        )
    }

    @Test
    fun parsesChatModeSafely() {
        assertEquals(ChatMode.FAST, ChatMode.fromRaw("FAST"))
        assertEquals(ChatMode.VISUAL, ChatMode.fromRaw("visual"))
        assertEquals(ChatMode.TEACHER, ChatMode.fromRaw("Teacher"))
        assertEquals(ChatMode.PRO, ChatMode.fromRaw("PRO"))
        assertEquals(ChatMode.FAST, ChatMode.fromRaw("unknown"))
    }
}
