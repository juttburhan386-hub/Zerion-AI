package com.example.data

import android.graphics.Bitmap
import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.Exclude
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

enum class AppThemeMode(val label: String) {
    DARK("Dark Mode"),
    LIGHT("Light Mode"),
    SYSTEM("System Default");

    companion object {
        fun fromRaw(raw: String?): AppThemeMode =
            entries.firstOrNull { it.name == raw } ?: DARK
    }
}

enum class AppLanguage(val label: String, val nativeLabel: String, val bcp47: String) {
    ENGLISH("English", "English", "en-US"),
    URDU("Urdu", "اردو", "ur-PK"),
    ROMAN_URDU("Roman Urdu", "Roman Urdu", "en-PK");

    companion object {
        fun fromRaw(raw: String?): AppLanguage =
            entries.firstOrNull { it.name == raw } ?: ENGLISH
    }
}

enum class AppTextSize(val label: String) {
    SMALL("Small"),
    NORMAL("Normal"),
    LARGE("Large");

    companion object {
        fun fromRaw(raw: String?): AppTextSize =
            entries.firstOrNull { it.name == raw } ?: NORMAL
    }
}

@Keep
@IgnoreExtraProperties
data class UserProfile(
    @DocumentId val id: String = "",
    val userId: String = "",
    val displayName: String = "",
    val email: String = "",
    val photoUrl: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class UserSettings(
    @DocumentId val id: String = "",
    val userId: String = "",
    val themeMode: String = AppThemeMode.DARK.name,
    val language: String = AppLanguage.ENGLISH.name,
    val textSize: String = AppTextSize.NORMAL.name,
    val voiceEnabled: Boolean = true,
    val speechRate: Double = 1.0,
    val voicePitch: Double = 1.0,
    val selectedVoiceName: String = "",
    val saveHistory: Boolean = true,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    val parsedThemeMode: AppThemeMode get() = AppThemeMode.fromRaw(themeMode)
    val parsedLanguage: AppLanguage get() = AppLanguage.fromRaw(language)
    val parsedTextSize: AppTextSize get() = AppTextSize.fromRaw(textSize)
}

@Keep
@IgnoreExtraProperties
data class Conversation(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "New Chat",
    val lastMessagePreview: String = "",
    val messageCount: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class ChatMessage(
    @DocumentId val id: String = "",
    val userId: String = "",
    val conversationId: String = "",
    val role: String = "user",
    val text: String = "",
    val attachmentName: String = "",
    val attachmentMimeType: String = "",
    val hasImage: Boolean = false,
    val modelUsed: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @get:Exclude @set:Exclude var localBitmap: Bitmap? = null,
    @get:Exclude @set:Exclude var isGeneratedImage: Boolean = false
)

data class PendingAttachment(
    val name: String,
    val mimeType: String,
    val sizeBytes: Long,
    val bitmap: Bitmap? = null,
    val inlineBytes: ByteArray? = null,
    val extractedText: String? = null
) {
    val isImage: Boolean get() = mimeType.startsWith("image/") && bitmap != null
}

data class SuggestionPrompt(
    val title: String,
    val subtitle: String,
    val prompt: String
)

enum class HistoryBucket(val title: String) {
    TODAY("Today"),
    PREVIOUS_7_DAYS("Previous 7 Days"),
    PREVIOUS_30_DAYS("Previous 30 Days"),
    OLDER("Older")
}

enum class ChatMode(val label: String, val badge: String, val description: String) {
    FAST("Fast", "⚡ Fast", "1–2s instant replies"),
    PRO("Pro", "🧠 Pro", "Deep coding & reasoning"),
    VISUAL("Visual", "🎨 Visual", "Diagrams, charts & tips"),
    TEACHER("Teacher", "📚 Teacher", "Step-by-step study guide");

    companion object {
        fun fromRaw(raw: String?): ChatMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: FAST
    }
}

sealed interface StreamState {
    data object Idle : StreamState
    data class Thinking(val status: String = "Zerion is thinking…") : StreamState
    data class GeneratingImage(val label: String) : StreamState
    data class Streaming(val partialText: String, val modelLabel: String) : StreamState
    data class Error(val message: String, val retryPrompt: String?) : StreamState
}

enum class VoiceChatPhase {
    LISTENING,
    THINKING,
    SPEAKING,
    PAUSED,
    UNAVAILABLE
}

data class VoiceChatUiState(
    val isOpen: Boolean = false,
    val phase: VoiceChatPhase = VoiceChatPhase.LISTENING,
    val liveTranscript: String = "",
    val lastUserText: String = "",
    val lastAssistantText: String = "",
    val statusNote: String? = null,
    val audioAmplitude: Float = 0f,
    val recordingDurationSec: Int = 0,
    val isTranscribing: Boolean = false
)

enum class AppScreen {
    CHAT,
    SETTINGS
}

sealed interface DataState<out T> {
    data object Loading : DataState<Nothing>
    data class Success<T>(val data: T) : DataState<T>
    data class Error(val message: String) : DataState<Nothing>
}
