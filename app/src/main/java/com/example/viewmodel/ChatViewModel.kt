package com.example.viewmodel

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.AppScreen
import com.example.data.AttachmentHelper
import com.example.data.ChatMessage
import com.example.data.ChatMode
import com.example.data.Conversation
import com.example.data.DataState
import com.example.data.GeminiAiService
import com.example.data.HistoryBucket
import com.example.data.ImageSaver
import com.example.data.PendingAttachment
import com.example.data.StreamState
import com.example.data.UserSettings
import com.example.data.VoiceChatPhase
import com.example.data.VoiceChatUiState
import com.example.data.ZerionRepository
import com.example.firebase.warmUpAppCheckToken
import com.example.voice.VoiceController
import com.example.voice.VoiceUiState
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Calendar

private const val TAG = "ChatViewModel"

class ChatViewModel(
    private val repository: ZerionRepository?,
    private val aiService: GeminiAiService,
    val voiceController: VoiceController,
    private val currentUserId: String,
    userDisplayName: String,
    userEmail: String?,
    userPhotoUrl: String?,
    val isGuest: Boolean = false
) : ViewModel() {

    private val _currentScreen = MutableStateFlow(AppScreen.CHAT)
    val currentScreen: StateFlow<AppScreen> = _currentScreen.asStateFlow()

    private val _activeConversationId = MutableStateFlow<String?>(null)
    val activeConversationId: StateFlow<String?> = _activeConversationId.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _draftInput = MutableStateFlow("")
    val draftInput: StateFlow<String> = _draftInput.asStateFlow()

    private val _pendingAttachment = MutableStateFlow<PendingAttachment?>(null)
    val pendingAttachment: StateFlow<PendingAttachment?> = _pendingAttachment.asStateFlow()

    private val _editImageMode = MutableStateFlow(false)
    val editImageMode: StateFlow<Boolean> = _editImageMode.asStateFlow()

    private val _streamState = MutableStateFlow<StreamState>(StreamState.Idle)
    val streamState: StateFlow<StreamState> = _streamState.asStateFlow()

    private val _chatMode = MutableStateFlow(ChatMode.FAST)
    val chatMode: StateFlow<ChatMode> = _chatMode.asStateFlow()

    private val _voiceChatState = MutableStateFlow(VoiceChatUiState())
    val voiceChatState: StateFlow<VoiceChatUiState> = _voiceChatState.asStateFlow()

    private var consecutiveNoMatchCount = 0

    // In-memory bitmap cache so uploaded & AI-edited photos stay visible in chat without bloating Firestore docs
    private val _messageBitmaps = MutableStateFlow<Map<String, Pair<Bitmap, Boolean>>>(emptyMap())

    // Optimistic messages shown immediately at 0ms while Firestore persists in background
    private val _optimisticMessages = MutableStateFlow<List<ChatMessage>>(emptyList())
    private val persistMutex = Mutex()

    // Ephemeral in-memory state used in Guest Mode OR when "Save Chat History" is turned off
    private val _ephemeralMessages = MutableStateFlow<List<ChatMessage>>(emptyList())
    private val _guestConversations = MutableStateFlow<List<Conversation>>(emptyList())
    private val _guestMessagesMap = MutableStateFlow<Map<String, List<ChatMessage>>>(emptyMap())
    private val _guestSettings = MutableStateFlow(UserSettings(userId = currentUserId, saveHistory = !isGuest))

    private val _snackbarEvents = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val snackbarEvents: SharedFlow<String> = _snackbarEvents.asSharedFlow()

    val voiceState: StateFlow<VoiceUiState> = voiceController.state

    private var activeGenerationJob: Job? = null
    private var voiceRetryJob: Job? = null

    val settingsState: StateFlow<UserSettings> = if (isGuest || repository == null) {
        _guestSettings.asStateFlow()
    } else {
        repository.observeSettings(currentUserId)
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                Log.w(TAG, "Error observing settings", firestoreError ?: error)
                emit(UserSettings(userId = currentUserId))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000L),
                initialValue = UserSettings(userId = currentUserId)
            )
    }

    val conversationsState: StateFlow<DataState<List<Conversation>>> = if (isGuest || repository == null) {
        _guestConversations
            .map<List<Conversation>, DataState<List<Conversation>>> { DataState.Success(it) }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000L),
                initialValue = DataState.Success(emptyList())
            )
    } else {
        repository.observeConversations(currentUserId)
            .map<List<Conversation>, DataState<List<Conversation>>> { DataState.Success(it) }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val root = firestoreError ?: error
                Log.w(TAG, "Error observing conversations", root)
                emit(DataState.Error(root.message ?: "Failed to load chat history"))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000L),
                initialValue = DataState.Loading
            )
    }

    val groupedConversations: StateFlow<Map<HistoryBucket, List<Conversation>>> =
        combine(conversationsState, _searchQuery) { state, query ->
            val list = (state as? DataState.Success)?.data.orEmpty()
            val trimmed = query.trim().lowercase()
            val filtered = if (trimmed.isEmpty()) list else {
                list.filter {
                    it.title.lowercase().contains(trimmed) ||
                        it.lastMessagePreview.lowercase().contains(trimmed)
                }
            }
            groupByBucket(filtered)
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyMap()
        )

    @OptIn(ExperimentalCoroutinesApi::class)
    private val rawMessagesState: StateFlow<List<ChatMessage>> = if (isGuest || repository == null) {
        combine(_activeConversationId, _guestMessagesMap, _ephemeralMessages) { convId, map, ephemeral ->
            if (convId == null) ephemeral else map[convId].orEmpty()
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList()
        )
    } else {
        combine(_activeConversationId, _ephemeralMessages) { convId, ephemeral ->
            convId to ephemeral
        }.flatMapLatest { (convId, ephemeral) ->
            if (convId == null) {
                flowOf(ephemeral)
            } else {
                repository.observeMessages(currentUserId, convId)
                    .catch { error ->
                        val firestoreError = generateSequence(error) { it.cause }
                            .filterIsInstance<FirebaseFirestoreException>()
                            .firstOrNull()
                        if (firestoreError == null && error is CancellationException) throw error
                        Log.w(TAG, "Error observing messages", firestoreError ?: error)
                        emit(emptyList())
                    }
            }
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList()
        )
    }

    val messagesState: StateFlow<List<ChatMessage>> = combine(
        rawMessagesState,
        _optimisticMessages,
        _activeConversationId,
        _messageBitmaps
    ) { msgs, optimistic, activeConvId, cache ->
        val existingIds = msgs.mapTo(HashSet()) { it.id }
        val pendingForChat = optimistic.filter {
            (activeConvId == null || it.conversationId == activeConvId) && it.id !in existingIds
        }
        (msgs + pendingForChat).map { m ->
            val entry = cache[m.id]
            if (entry != null) {
                m.copy(localBitmap = entry.first, isGeneratedImage = entry.second)
            } else {
                m
            }
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = emptyList()
    )

    init {
        // Pre-warm App Check token asynchronously so the very first message replies fast
        viewModelScope.launch {
            warmUpAppCheckToken()
        }
        if (!isGuest && repository != null) {
            viewModelScope.launch {
                repository.ensureUserProfile(
                    displayName = userDisplayName,
                    email = userEmail,
                    photoUrl = userPhotoUrl
                )
            }
        }
        viewModelScope.launch {
            settingsState.collect { s ->
                voiceController.applyVoiceSettings(
                    rate = s.speechRate.toFloat(),
                    pitch = s.voicePitch.toFloat(),
                    voiceName = s.selectedVoiceName
                )
            }
        }
    }

    fun setChatMode(mode: ChatMode) {
        _chatMode.value = mode
    }

    fun exportActiveChatAsText(): String {
        val msgs = messagesState.value
        if (msgs.isEmpty()) return ""
        val activeTitle = (conversationsState.value as? DataState.Success)?.data
            ?.firstOrNull { it.id == _activeConversationId.value }?.title ?: "Zerion AI Chat"
        return buildString {
            appendLine(activeTitle)
            appendLine("— Exported from Zerion AI")
            appendLine()
            msgs.forEach { m ->
                val who = if (m.role == "user") "You" else "Zerion AI"
                appendLine("$who:")
                appendLine(m.text.replace(Regex("```followup[\\s\\S]*?```"), "").trim())
                appendLine()
            }
        }.trim()
    }

    fun navigateTo(screen: AppScreen) {
        _currentScreen.value = screen
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun updateDraftInput(text: String) {
        _draftInput.value = text
    }

    fun toggleEditImageMode() {
        _editImageMode.value = !_editImageMode.value
    }

    fun setEditImageMode(enabled: Boolean) {
        _editImageMode.value = enabled
    }

    fun applyQuickImageEditPrompt(instruction: String) {
        _editImageMode.value = true
        _draftInput.value = instruction
    }

    fun reuseImageForEditing(bitmap: Bitmap) {
        _pendingAttachment.value = PendingAttachment(
            name = "edited_photo.png",
            mimeType = "image/png",
            sizeBytes = 0L,
            bitmap = bitmap
        )
        _editImageMode.value = true
        _snackbarEvents.tryEmit("Image attached — describe your next edit.")
    }

    fun saveImageToGallery(context: Context, bitmap: Bitmap) {
        viewModelScope.launch {
            ImageSaver.saveBitmapToGallery(context, bitmap)
                .onSuccess { msg -> _snackbarEvents.tryEmit(msg) }
                .onFailure { err -> _snackbarEvents.tryEmit(err.message ?: "Could not save image to Gallery.") }
        }
    }

    fun appendDictatedText(transcript: String) {
        val cleaned = transcript.trim()
        if (cleaned.isEmpty()) return
        val existing = _draftInput.value.trim()
        _draftInput.value = if (existing.isEmpty()) cleaned else "$existing $cleaned"
    }

    fun startNewChat() {
        stopGeneration()
        voiceController.stopSpeaking()
        _activeConversationId.value = null
        _ephemeralMessages.value = emptyList()
        _optimisticMessages.value = emptyList()
        _draftInput.value = ""
        _pendingAttachment.value = null
        _editImageMode.value = false
        _streamState.value = StreamState.Idle
        _currentScreen.value = AppScreen.CHAT
    }

    fun selectConversation(conversationId: String) {
        if (_activeConversationId.value == conversationId) {
            _currentScreen.value = AppScreen.CHAT
            return
        }
        stopGeneration()
        voiceController.stopSpeaking()
        _ephemeralMessages.value = emptyList()
        _optimisticMessages.value = emptyList()
        _activeConversationId.value = conversationId
        _streamState.value = StreamState.Idle
        _currentScreen.value = AppScreen.CHAT
    }

    fun attachImage(context: Context, uri: Uri) {
        viewModelScope.launch {
            val result = AttachmentHelper.loadImage(context, uri)
            result.onSuccess { attachment ->
                _pendingAttachment.value = attachment
                _editImageMode.value = false
            }.onFailure { err ->
                _snackbarEvents.tryEmit(err.message ?: "Unable to attach image.")
            }
        }
    }

    fun attachDocument(context: Context, uri: Uri) {
        viewModelScope.launch {
            val result = AttachmentHelper.loadDocument(context, uri)
            result.onSuccess { attachment ->
                _pendingAttachment.value = attachment
                if (!attachment.isImage) {
                    _editImageMode.value = false
                }
            }.onFailure { err ->
                _snackbarEvents.tryEmit(err.message ?: "Unable to attach document.")
            }
        }
    }

    fun removeAttachment() {
        _pendingAttachment.value = null
        _editImageMode.value = false
    }

    private fun cacheBitmap(messageId: String, bitmap: Bitmap?, isGenerated: Boolean) {
        if (bitmap == null || messageId.isBlank()) return
        _messageBitmaps.value = _messageBitmaps.value + (messageId to (bitmap to isGenerated))
    }

    fun sendMessage(overridePrompt: String? = null, fromVoiceChat: Boolean = false) {
        val rawPrompt = (overridePrompt ?: _draftInput.value).trim()
        val attachment = if (fromVoiceChat) null else _pendingAttachment.value
        val explicitEdit = if (fromVoiceChat) false else _editImageMode.value
        if (rawPrompt.isEmpty() && attachment == null) return
        if (_streamState.value is StreamState.Thinking ||
            _streamState.value is StreamState.Streaming ||
            _streamState.value is StreamState.GeneratingImage
        ) return

        val shouldEditImage = !fromVoiceChat && (
            (explicitEdit && attachment?.isImage == true) ||
                GeminiAiService.shouldUseImageEditMode(rawPrompt, attachment?.isImage == true)
            )

        val effectivePrompt = rawPrompt.ifEmpty {
            if (shouldEditImage) "Enhance lighting, clarity, and color balance while preserving the subject naturally."
            else "Analyze and summarize this attached file (${attachment?.name ?: "file"})."
        }

        if (!fromVoiceChat) {
            _draftInput.value = ""
            _pendingAttachment.value = null
            _editImageMode.value = false
        }
        voiceController.stopSpeaking()

        val useCloud = !isGuest && repository != null && settingsState.value.saveHistory
        val language = settingsState.value.parsedLanguage

        val activeMode = _chatMode.value

        activeGenerationJob = viewModelScope.launch {
            _streamState.value = if (shouldEditImage) {
                StreamState.GeneratingImage("Editing your photo…")
            } else {
                StreamState.Thinking("Zerion is thinking…")
            }
            if (fromVoiceChat) {
                _voiceChatState.value = _voiceChatState.value.copy(
                    phase = VoiceChatPhase.THINKING,
                    liveTranscript = "",
                    lastUserText = effectivePrompt,
                    statusNote = null
                )
            }

            try {
                val historySnapshot = messagesState.value.toList()
                var convId = _activeConversationId.value
                val isFirstTurn = historySnapshot.isEmpty()
                val userMsgId: String
                var createdCloudConversation = false

                if (useCloud && repository != null) {
                    if (convId == null) {
                        convId = repository.newConversationId() ?: "local_${System.currentTimeMillis()}"
                        createdCloudConversation = true
                        _activeConversationId.value = convId
                    }
                    userMsgId = repository.newMessageId(convId) ?: "u_${System.currentTimeMillis()}"
                    cacheBitmap(userMsgId, attachment?.bitmap, isGenerated = false)
                    val optimisticUserMsg = ChatMessage(
                        id = userMsgId,
                        userId = currentUserId,
                        conversationId = convId,
                        role = "user",
                        text = effectivePrompt,
                        attachmentName = attachment?.name.orEmpty(),
                        attachmentMimeType = attachment?.mimeType.orEmpty(),
                        hasImage = attachment?.isImage == true,
                        createdAt = Timestamp.now()
                    )
                    _optimisticMessages.value = _optimisticMessages.value + optimisticUserMsg

                    // Persist to Firestore asynchronously so AI streaming starts immediately (0ms delay!)
                    val cloudConvId = convId
                    val isNewConv = createdCloudConversation
                    val msgCountNow = (historySnapshot.size + 1).toLong()
                    viewModelScope.launch {
                        persistMutex.withLock {
                            if (isNewConv) {
                                repository.createConversationWithId(
                                    conversationId = cloudConvId,
                                    title = "New Chat",
                                    firstPreview = effectivePrompt
                                )
                            }
                            repository.saveMessage(
                                conversationId = cloudConvId,
                                role = "user",
                                text = effectivePrompt,
                                attachmentName = attachment?.name,
                                attachmentMimeType = attachment?.mimeType,
                                hasImage = attachment?.isImage == true,
                                messageId = userMsgId
                            )
                            repository.updateConversationMeta(
                                conversationId = cloudConvId,
                                lastPreview = effectivePrompt,
                                messageCount = msgCountNow
                            )
                        }
                    }
                } else if (isGuest && settingsState.value.saveHistory) {
                    if (convId == null) {
                        convId = "guest_${System.currentTimeMillis()}"
                        val now = Timestamp.now()
                        val newConv = Conversation(
                            id = convId,
                            userId = currentUserId,
                            title = "New Chat",
                            lastMessagePreview = effectivePrompt.take(300),
                            messageCount = 1L,
                            createdAt = now,
                            updatedAt = now
                        )
                        _guestConversations.value = listOf(newConv) + _guestConversations.value
                        _activeConversationId.value = convId
                    }
                    userMsgId = "gu_${System.currentTimeMillis()}"
                    cacheBitmap(userMsgId, attachment?.bitmap, isGenerated = false)
                    val guestUserMsg = ChatMessage(
                        id = userMsgId,
                        userId = currentUserId,
                        conversationId = convId,
                        role = "user",
                        text = effectivePrompt,
                        attachmentName = attachment?.name.orEmpty(),
                        attachmentMimeType = attachment?.mimeType.orEmpty(),
                        hasImage = attachment?.isImage == true,
                        createdAt = Timestamp.now()
                    )
                    appendGuestMessage(convId, guestUserMsg, effectivePrompt)
                } else {
                    userMsgId = "temp_u_${System.currentTimeMillis()}"
                    cacheBitmap(userMsgId, attachment?.bitmap, isGenerated = false)
                    val tempUserMsg = ChatMessage(
                        id = userMsgId,
                        userId = currentUserId,
                        conversationId = "ephemeral",
                        role = "user",
                        text = effectivePrompt,
                        attachmentName = attachment?.name.orEmpty(),
                        attachmentMimeType = attachment?.mimeType.orEmpty(),
                        hasImage = attachment?.isImage == true,
                        createdAt = Timestamp.now()
                    )
                    _ephemeralMessages.value = historySnapshot + tempUserMsg
                }

                val modelText: String
                val modelUsed: String
                var generatedBitmap: Bitmap? = null

                if (shouldEditImage) {
                    val imgResult = aiService.generateOrEditImage(
                        inputBitmap = attachment?.bitmap,
                        instruction = effectivePrompt
                    )
                    generatedBitmap = imgResult.bitmap
                    modelText = imgResult.caption
                    modelUsed = imgResult.modelUsed
                } else {
                    val aiResult = aiService.streamReply(
                        historyMessages = historySnapshot,
                        userPrompt = effectivePrompt,
                        attachment = attachment,
                        language = language,
                        chatMode = activeMode,
                        conciseForVoice = fromVoiceChat,
                        onStatus = { status ->
                            if (_streamState.value !is StreamState.Streaming) {
                                _streamState.value = StreamState.Thinking(status)
                            }
                        }
                    ) { partial, modelLabel ->
                        _streamState.value = StreamState.Streaming(partial, modelLabel)
                        if (fromVoiceChat) {
                            _voiceChatState.value = _voiceChatState.value.copy(
                                lastAssistantText = partial
                            )
                        }
                    }
                    modelText = aiResult.text
                    modelUsed = aiResult.modelUsed
                }

                val modelMsgId: String
                if (useCloud && repository != null && convId != null) {
                    modelMsgId = repository.newMessageId(convId) ?: "m_${System.currentTimeMillis()}"
                    cacheBitmap(modelMsgId, generatedBitmap, isGenerated = true)
                    val optimisticModelMsg = ChatMessage(
                        id = modelMsgId,
                        userId = currentUserId,
                        conversationId = convId,
                        role = "model",
                        text = modelText,
                        hasImage = generatedBitmap != null,
                        modelUsed = modelUsed,
                        createdAt = Timestamp.now()
                    )
                    _optimisticMessages.value = _optimisticMessages.value + optimisticModelMsg

                    // Persist AI reply and title in background without delaying display
                    val cloudConvId = convId
                    val totalCount = (historySnapshot.size + 2).toLong()
                    viewModelScope.launch {
                        persistMutex.withLock {
                            repository.saveMessage(
                                conversationId = cloudConvId,
                                role = "model",
                                text = modelText,
                                hasImage = generatedBitmap != null,
                                modelUsed = modelUsed,
                                messageId = modelMsgId
                            )
                            val newTitle = if (isFirstTurn) {
                                aiService.generateConversationTitle(effectivePrompt, attachment?.name)
                            } else null
                            repository.updateConversationMeta(
                                conversationId = cloudConvId,
                                lastPreview = modelText,
                                messageCount = totalCount,
                                newTitle = newTitle
                            )
                        }
                    }
                } else if (isGuest && settingsState.value.saveHistory && convId != null) {
                    modelMsgId = "gm_${System.currentTimeMillis()}"
                    cacheBitmap(modelMsgId, generatedBitmap, isGenerated = true)
                    val guestModelMsg = ChatMessage(
                        id = modelMsgId,
                        userId = currentUserId,
                        conversationId = convId,
                        role = "model",
                        text = modelText,
                        hasImage = generatedBitmap != null,
                        modelUsed = modelUsed,
                        createdAt = Timestamp.now()
                    )
                    val newTitle = if (isFirstTurn) {
                        aiService.generateConversationTitle(effectivePrompt, attachment?.name)
                    } else null
                    appendGuestMessage(convId, guestModelMsg, modelText, newTitle)
                } else {
                    modelMsgId = "temp_m_${System.currentTimeMillis()}"
                    cacheBitmap(modelMsgId, generatedBitmap, isGenerated = true)
                    val tempModelMsg = ChatMessage(
                        id = modelMsgId,
                        userId = currentUserId,
                        conversationId = "ephemeral",
                        role = "model",
                        text = modelText,
                        hasImage = generatedBitmap != null,
                        modelUsed = modelUsed,
                        createdAt = Timestamp.now()
                    )
                    _ephemeralMessages.value = _ephemeralMessages.value + tempModelMsg
                }

                _streamState.value = StreamState.Idle

                if (fromVoiceChat && _voiceChatState.value.isOpen) {
                    _voiceChatState.value = _voiceChatState.value.copy(
                        phase = VoiceChatPhase.SPEAKING,
                        lastAssistantText = modelText,
                        statusNote = null
                    )
                    voiceController.speakForVoiceChat(
                        rawText = modelText,
                        languageTag = language.bcp47
                    ) {
                        if (_voiceChatState.value.isOpen && _voiceChatState.value.phase == VoiceChatPhase.SPEAKING) {
                            listenForNextVoiceTurn()
                        }
                    }
                } else if (settingsState.value.voiceEnabled && generatedBitmap == null) {
                    voiceController.toggleSpeakMessage(
                        messageId = modelMsgId,
                        rawText = modelText,
                        languageTag = language.bcp47
                    )
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "AI generation timed out", e)
                handleGenerationError("Response timed out. Check your connection and tap Retry.", effectivePrompt, fromVoiceChat)
            } catch (e: CancellationException) {
                val partial = (_streamState.value as? StreamState.Streaming)?.partialText
                if (!partial.isNullOrBlank()) {
                    val convId = _activeConversationId.value
                    if (!isGuest && repository != null && settingsState.value.saveHistory && convId != null) {
                        viewModelScope.launch {
                            repository.saveMessage(
                                conversationId = convId,
                                role = "model",
                                text = "$partial\n\n*(Stopped)*",
                                modelUsed = "stopped"
                            )
                        }
                    } else if (isGuest && settingsState.value.saveHistory && convId != null) {
                        appendGuestMessage(
                            convId,
                            ChatMessage(
                                id = "gs_${System.currentTimeMillis()}",
                                userId = currentUserId,
                                conversationId = convId,
                                role = "model",
                                text = "$partial\n\n*(Stopped)*",
                                createdAt = Timestamp.now()
                            ),
                            partial
                        )
                    } else {
                        _ephemeralMessages.value = _ephemeralMessages.value + ChatMessage(
                            id = "temp_stop_${System.currentTimeMillis()}",
                            userId = currentUserId,
                            conversationId = "ephemeral",
                            role = "model",
                            text = "$partial\n\n*(Stopped)*",
                            createdAt = Timestamp.now()
                        )
                    }
                }
                _streamState.value = StreamState.Idle
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "AI generation failed", e)
                handleGenerationError(aiService.formatFriendlyError(e), effectivePrompt, fromVoiceChat)
            }
        }
    }

    private fun handleGenerationError(message: String, retryPrompt: String, fromVoiceChat: Boolean) {
        _streamState.value = StreamState.Error(message = message, retryPrompt = retryPrompt)
        if (fromVoiceChat && _voiceChatState.value.isOpen) {
            _voiceChatState.value = _voiceChatState.value.copy(
                phase = VoiceChatPhase.PAUSED,
                statusNote = message
            )
        }
    }

    // ---- Composer Dictation (Real MediaRecorder Audio + Gemini Transcription) ----

    fun startComposerDictation() {
        if (voiceController.state.value.isRecording) {
            stopAndTranscribeComposerDictation()
            return
        }
        val started = voiceController.startAudioRecording(maxDurationSec = 45) {
            stopAndTranscribeComposerDictation()
        }
        if (!started) {
            _snackbarEvents.tryEmit(
                voiceController.state.value.voiceError ?: "Microphone unavailable on this device."
            )
        }
    }

    fun cancelComposerDictation() {
        voiceController.cancelAudioRecording()
    }

    fun stopAndTranscribeComposerDictation() {
        val recorded = voiceController.stopAudioRecording()
        if (recorded == null) {
            _snackbarEvents.tryEmit("Recording was too short. Tap the mic and speak clearly.")
            return
        }
        viewModelScope.launch {
            voiceController.setTranscribing(true)
            try {
                val transcript = aiService.transcribeAudio(
                    audioBytes = recorded.bytes,
                    mimeType = recorded.mimeType,
                    language = settingsState.value.parsedLanguage
                )
                if (transcript.isNotBlank()) {
                    appendDictatedText(transcript)
                } else {
                    _snackbarEvents.tryEmit("No clear speech detected. Please try speaking again.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Audio transcription failed", e)
                _snackbarEvents.tryEmit(aiService.formatFriendlyError(e))
            } finally {
                voiceController.setTranscribing(false)
            }
        }
    }

    // ---- Hands-Free Live Voice Chat (Real Audio + Gemini + TTS) ----

    fun openVoiceChat() {
        stopGeneration()
        voiceController.stopSpeaking()
        voiceController.cancelAudioRecording()
        consecutiveNoMatchCount = 0
        _voiceChatState.value = VoiceChatUiState(
            isOpen = true,
            phase = VoiceChatPhase.LISTENING,
            liveTranscript = "",
            statusNote = null
        )
        listenForNextVoiceTurn()
    }

    private fun listenForNextVoiceTurn() {
        if (!_voiceChatState.value.isOpen) return
        val started = voiceController.startAudioRecording(maxDurationSec = 40) {
            if (_voiceChatState.value.isOpen && _voiceChatState.value.phase == VoiceChatPhase.LISTENING) {
                finishVoiceTurnAndReply()
            }
        }
        if (started) {
            _voiceChatState.value = _voiceChatState.value.copy(
                phase = VoiceChatPhase.LISTENING,
                liveTranscript = "",
                isTranscribing = false,
                statusNote = "Speak now, then tap the orb to send."
            )
        } else {
            _voiceChatState.value = _voiceChatState.value.copy(
                phase = VoiceChatPhase.UNAVAILABLE,
                isTranscribing = false,
                statusNote = voiceController.state.value.voiceError
                    ?: "Inline microphone couldn't start here. Tap \"Use System Voice Dialog\" below."
            )
        }
    }

    private fun finishVoiceTurnAndReply() {
        val recorded = voiceController.stopAudioRecording()
        if (!_voiceChatState.value.isOpen) return
        if (recorded == null) {
            _voiceChatState.value = _voiceChatState.value.copy(
                phase = VoiceChatPhase.PAUSED,
                isTranscribing = false,
                statusNote = "Recording was too short. Tap the orb and speak clearly."
            )
            return
        }
        _voiceChatState.value = _voiceChatState.value.copy(
            phase = VoiceChatPhase.THINKING,
            isTranscribing = true,
            statusNote = "Understanding your voice…"
        )
        viewModelScope.launch {
            try {
                val transcript = aiService.transcribeAudio(
                    audioBytes = recorded.bytes,
                    mimeType = recorded.mimeType,
                    language = settingsState.value.parsedLanguage
                )
                if (!_voiceChatState.value.isOpen) return@launch
                if (transcript.isBlank()) {
                    _voiceChatState.value = _voiceChatState.value.copy(
                        phase = VoiceChatPhase.PAUSED,
                        isTranscribing = false,
                        statusNote = "No clear speech heard. Tap the orb to try again."
                    )
                    return@launch
                }
                _voiceChatState.value = _voiceChatState.value.copy(
                    isTranscribing = false,
                    lastUserText = transcript,
                    liveTranscript = transcript,
                    statusNote = null
                )
                sendMessage(overridePrompt = transcript, fromVoiceChat = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Live voice transcription failed", e)
                if (_voiceChatState.value.isOpen) {
                    _voiceChatState.value = _voiceChatState.value.copy(
                        phase = VoiceChatPhase.PAUSED,
                        isTranscribing = false,
                        statusNote = aiService.formatFriendlyError(e)
                    )
                }
            }
        }
    }

    fun togglePauseVoiceChat() {
        val current = _voiceChatState.value
        if (!current.isOpen) return
        if (current.phase == VoiceChatPhase.PAUSED || current.phase == VoiceChatPhase.UNAVAILABLE) {
            listenForNextVoiceTurn()
        } else {
            voiceRetryJob?.cancel()
            voiceController.cancelAudioRecording()
            voiceController.stopListening()
            voiceController.stopSpeaking()
            stopGeneration()
            _voiceChatState.value = current.copy(
                phase = VoiceChatPhase.PAUSED,
                isTranscribing = false,
                liveTranscript = "",
                statusNote = "Paused. Tap the orb when you're ready to speak."
            )
        }
    }

    fun interruptOrSpeakVoiceChat() {
        val current = _voiceChatState.value
        if (!current.isOpen) return
        voiceRetryJob?.cancel()
        when (current.phase) {
            VoiceChatPhase.LISTENING -> {
                // User finished speaking — send recorded audio to Gemini!
                finishVoiceTurnAndReply()
            }
            VoiceChatPhase.SPEAKING -> {
                voiceController.stopSpeaking()
                listenForNextVoiceTurn()
            }
            VoiceChatPhase.THINKING -> {
                stopGeneration()
                listenForNextVoiceTurn()
            }
            VoiceChatPhase.PAUSED, VoiceChatPhase.UNAVAILABLE -> {
                listenForNextVoiceTurn()
            }
        }
    }

    fun closeVoiceChat() {
        voiceRetryJob?.cancel()
        voiceController.cancelAudioRecording()
        voiceController.stopListening()
        voiceController.stopSpeaking()
        _voiceChatState.value = VoiceChatUiState(isOpen = false)
    }

    private fun appendGuestMessage(
        convId: String,
        message: ChatMessage,
        preview: String,
        newTitle: String? = null
    ) {
        val currentMap = _guestMessagesMap.value.toMutableMap()
        val updatedMsgs = currentMap[convId].orEmpty() + message
        currentMap[convId] = updatedMsgs
        _guestMessagesMap.value = currentMap

        val now = Timestamp.now()
        _guestConversations.value = _guestConversations.value
            .map { conv ->
                if (conv.id == convId) {
                    conv.copy(
                        title = newTitle?.takeIf { it.isNotBlank() } ?: conv.title,
                        lastMessagePreview = preview.replace("\n", " ").trim().take(300),
                        messageCount = updatedMsgs.size.toLong(),
                        updatedAt = now
                    )
                } else conv
            }
            .sortedByDescending { it.updatedAt ?: it.createdAt ?: Timestamp(0, 0) }
    }

    fun regenerateLastResponse() {
        val currentMessages = messagesState.value
        val lastModelIndex = currentMessages.indexOfLast { it.role == "model" }
        val lastUserMsg = currentMessages.take(if (lastModelIndex >= 0) lastModelIndex else currentMessages.size)
            .lastOrNull { it.role == "user" } ?: return

        val historyBefore = currentMessages.takeWhile { it.id != lastUserMsg.id }
        val convId = _activeConversationId.value
        val lastModelMsg = if (lastModelIndex >= 0) currentMessages[lastModelIndex] else null
        val language = settingsState.value.parsedLanguage

        stopGeneration()
        voiceController.stopSpeaking()

        val activeMode = _chatMode.value
        activeGenerationJob = viewModelScope.launch {
            _streamState.value = StreamState.Thinking("Regenerating…")
            try {
                val aiResult = aiService.streamReply(
                    historyMessages = historyBefore,
                    userPrompt = lastUserMsg.text,
                    attachment = null,
                    language = language,
                    chatMode = activeMode,
                    onStatus = { status ->
                        if (_streamState.value !is StreamState.Streaming) {
                            _streamState.value = StreamState.Thinking(status)
                        }
                    }
                ) { partial, modelLabel ->
                    _streamState.value = StreamState.Streaming(partial, modelLabel)
                }

                if (!isGuest && repository != null && settingsState.value.saveHistory && convId != null && lastModelMsg != null && !lastModelMsg.id.startsWith("temp_")) {
                    repository.updateMessageText(
                        conversationId = convId,
                        messageId = lastModelMsg.id,
                        newText = aiResult.text,
                        modelUsed = aiResult.modelUsed
                    )
                    repository.updateConversationMeta(
                        conversationId = convId,
                        lastPreview = aiResult.text,
                        messageCount = currentMessages.size.toLong()
                    )
                } else if (isGuest && settingsState.value.saveHistory && convId != null) {
                    val map = _guestMessagesMap.value.toMutableMap()
                    val list = map[convId].orEmpty().toMutableList()
                    val idx = list.indexOfLast { it.role == "model" }
                    if (idx >= 0) {
                        list[idx] = list[idx].copy(text = aiResult.text, modelUsed = aiResult.modelUsed)
                        map[convId] = list
                        _guestMessagesMap.value = map
                    }
                } else {
                    val updatedList = _ephemeralMessages.value.toMutableList()
                    val idx = updatedList.indexOfLast { it.role == "model" }
                    if (idx >= 0) {
                        updatedList[idx] = updatedList[idx].copy(text = aiResult.text, modelUsed = aiResult.modelUsed)
                        _ephemeralMessages.value = updatedList
                    }
                }
                _streamState.value = StreamState.Idle
            } catch (e: TimeoutCancellationException) {
                _streamState.value = StreamState.Error("Regeneration timed out. Please retry.", lastUserMsg.text)
            } catch (e: CancellationException) {
                _streamState.value = StreamState.Idle
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Regenerate failed", e)
                _streamState.value = StreamState.Error(aiService.formatFriendlyError(e), lastUserMsg.text)
            }
        }
    }

    fun stopGeneration() {
        activeGenerationJob?.cancel()
        activeGenerationJob = null
    }

    fun dismissError() {
        if (_streamState.value is StreamState.Error) {
            _streamState.value = StreamState.Idle
        }
    }

    fun renameConversation(conversationId: String, newTitle: String) {
        val cleaned = newTitle.trim().take(120)
        if (cleaned.isEmpty()) return
        if (isGuest || repository == null) {
            _guestConversations.value = _guestConversations.value.map {
                if (it.id == conversationId) it.copy(title = cleaned, updatedAt = Timestamp.now()) else it
            }
            _snackbarEvents.tryEmit("Conversation renamed.")
            return
        }
        viewModelScope.launch {
            repository.renameConversation(conversationId, cleaned)
                .onSuccess { _snackbarEvents.tryEmit("Conversation renamed.") }
                .onFailure { _snackbarEvents.tryEmit(it.message ?: "Failed to rename conversation.") }
        }
    }

    fun deleteConversation(conversationId: String) {
        if (isGuest || repository == null) {
            _guestConversations.value = _guestConversations.value.filterNot { it.id == conversationId }
            val map = _guestMessagesMap.value.toMutableMap()
            map.remove(conversationId)
            _guestMessagesMap.value = map
            if (_activeConversationId.value == conversationId) {
                startNewChat()
            }
            _snackbarEvents.tryEmit("Conversation deleted.")
            return
        }
        viewModelScope.launch {
            repository.deleteConversation(conversationId)
                .onSuccess {
                    if (_activeConversationId.value == conversationId) {
                        startNewChat()
                    }
                    _snackbarEvents.tryEmit("Conversation deleted.")
                }
                .onFailure { _snackbarEvents.tryEmit(it.message ?: "Failed to delete conversation.") }
        }
    }

    fun clearActiveConversation() {
        val convId = _activeConversationId.value
        stopGeneration()
        voiceController.stopSpeaking()
        if (convId == null) {
            _ephemeralMessages.value = emptyList()
            _snackbarEvents.tryEmit("Conversation cleared.")
            return
        }
        if (isGuest || repository == null) {
            val map = _guestMessagesMap.value.toMutableMap()
            map[convId] = emptyList()
            _guestMessagesMap.value = map
            _guestConversations.value = _guestConversations.value.map {
                if (it.id == convId) it.copy(lastMessagePreview = "", messageCount = 0L, updatedAt = Timestamp.now()) else it
            }
            _snackbarEvents.tryEmit("Conversation cleared.")
            return
        }
        viewModelScope.launch {
            repository.clearMessagesInConversation(convId)
                .onSuccess { _snackbarEvents.tryEmit("Conversation cleared.") }
                .onFailure { _snackbarEvents.tryEmit(it.message ?: "Failed to clear conversation.") }
        }
    }

    fun deleteAllConversations() {
        stopGeneration()
        voiceController.stopSpeaking()
        if (isGuest || repository == null) {
            _guestConversations.value = emptyList()
            _guestMessagesMap.value = emptyMap()
            _messageBitmaps.value = emptyMap()
            startNewChat()
            _snackbarEvents.tryEmit("All conversations deleted.")
            return
        }
        viewModelScope.launch {
            repository.deleteAllConversations()
                .onSuccess {
                    _messageBitmaps.value = emptyMap()
                    startNewChat()
                    _snackbarEvents.tryEmit("All conversations deleted.")
                }
                .onFailure { _snackbarEvents.tryEmit(it.message ?: "Failed to delete conversations.") }
        }
    }

    fun updateSettings(transform: (UserSettings) -> UserSettings) {
        val updated = transform(settingsState.value).copy(userId = currentUserId)
        voiceController.applyVoiceSettings(
            rate = updated.speechRate.toFloat(),
            pitch = updated.voicePitch.toFloat(),
            voiceName = updated.selectedVoiceName
        )
        if (isGuest || repository == null) {
            _guestSettings.value = updated
            return
        }
        viewModelScope.launch {
            repository.saveSettings(updated)
                .onFailure { _snackbarEvents.tryEmit(it.message ?: "Failed to save settings.") }
        }
    }

    fun startVoiceInput() {
        openVoiceChat()
    }

    fun stopVoiceInput() {
        closeVoiceChat()
    }

    fun showToast(message: String) {
        _snackbarEvents.tryEmit(message)
    }

    private fun groupByBucket(list: List<Conversation>): Map<HistoryBucket, List<Conversation>> {
        if (list.isEmpty()) return emptyMap()
        val nowMs = System.currentTimeMillis()
        val startOfToday = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val sevenDaysAgo = nowMs - 7L * 24 * 60 * 60 * 1000
        val thirtyDaysAgo = nowMs - 30L * 24 * 60 * 60 * 1000

        val result = linkedMapOf<HistoryBucket, MutableList<Conversation>>()
        for (conv in list) {
            val tsMs = (conv.updatedAt ?: conv.createdAt)?.toDate()?.time ?: nowMs
            val bucket = when {
                tsMs >= startOfToday -> HistoryBucket.TODAY
                tsMs >= sevenDaysAgo -> HistoryBucket.PREVIOUS_7_DAYS
                tsMs >= thirtyDaysAgo -> HistoryBucket.PREVIOUS_30_DAYS
                else -> HistoryBucket.OLDER
            }
            result.getOrPut(bucket) { mutableListOf() }.add(conv)
        }
        return result
    }

    override fun onCleared() {
        super.onCleared()
        voiceRetryJob?.cancel()
        activeGenerationJob?.cancel()
        voiceController.release()
    }
}
