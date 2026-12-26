package com.example

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.PermanentNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.credentials.CredentialManager
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.auth.authStateFlow
import com.example.auth.onGoogleSignInClicked
import com.example.auth.signOut
import com.example.data.AppScreen
import com.example.data.DataState
import com.example.data.GeminiAiService
import com.example.data.StreamState
import com.example.data.ZerionRepository
import com.example.firebase.configureAppCheck
import com.example.firebase.persistAppCheckDebugToken
import com.example.ui.components.ChatComposerBar
import com.example.ui.components.ChatModeBar
import com.example.ui.components.ErrorBanner
import com.example.ui.components.MessageBubble
import com.example.ui.components.StreamingAssistantBubble
import com.example.ui.components.VoiceChatOverlay
import com.example.ui.components.WelcomeScreen
import com.example.ui.components.ZerionSidebarContent
import com.example.ui.components.ZerionTopBar
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.ZerionTheme
import com.example.viewmodel.ChatViewModel
import com.example.voice.VoiceController
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Configure Firebase App Check with launch intent before any UI or ViewModels
        configureAppCheck(this, intent)

        // STEP 2: Full edge-to-edge display
        enableEdgeToEdge()

        setContent {
            AppRoot()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        persistAppCheckDebugToken(this, intent)
    }
}

@Composable
private fun AppRoot() {
    val auth = remember { Firebase.auth }
    val authFlow = remember(auth) { auth.authStateFlow() }
    val currentUser by authFlow.collectAsStateWithLifecycle(initialValue = auth.currentUser)
    var isGuestMode by rememberSaveable { mutableStateOf(false) }
    val user = currentUser

    LaunchedEffect(user) {
        if (user != null) {
            isGuestMode = false
        }
    }

    when {
        user != null -> {
            key(user.uid) {
                ZerionAppSession(
                    user = user,
                    isGuest = false,
                    onExitGuest = { isGuestMode = false }
                )
            }
        }
        isGuestMode -> {
            key("guest_session") {
                ZerionAppSession(
                    user = null,
                    isGuest = true,
                    onExitGuest = { isGuestMode = false }
                )
            }
        }
        else -> {
            ZerionTheme {
                AuthScreen(
                    onAuthSuccess = { isGuestMode = false },
                    onContinueAsGuest = { isGuestMode = true }
                )
            }
        }
    }
}

@Composable
private fun ZerionAppSession(
    user: FirebaseUser?,
    isGuest: Boolean,
    onExitGuest: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }
    val sessionKey = user?.uid ?: "guest_session"

    val viewModel: ChatViewModel = viewModel(
        key = sessionKey,
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY])
                val repo = if (isGuest || user == null) {
                    null
                } else {
                    val dbId = app.getString(R.string.firestore_database_id)
                    ZerionRepository(FirebaseFirestore.getInstance(dbId))
                }
                ChatViewModel(
                    repository = repo,
                    aiService = GeminiAiService(),
                    voiceController = VoiceController(app),
                    currentUserId = sessionKey,
                    userDisplayName = user?.displayName ?: if (isGuest) "Guest" else "Zerion User",
                    userEmail = user?.email,
                    userPhotoUrl = user?.photoUrl?.toString(),
                    isGuest = isGuest
                )
            }
        }
    )

    val triggerGoogleSignIn: () -> Unit = {
        onGoogleSignInClicked(
            context = context,
            credentialManager = credentialManager,
            onAuthSuccess = {
                viewModel.showToast("Signed in with Google! Your chats will now sync.")
            },
            onAuthError = { msg -> viewModel.showToast(msg) },
            scope = scope,
            onAuthCancelled = {}
        )
    }

    val settings by viewModel.settingsState.collectAsStateWithLifecycle()
    val currentScreen by viewModel.currentScreen.collectAsStateWithLifecycle()
    val groupedConversations by viewModel.groupedConversations.collectAsStateWithLifecycle()
    val conversationsData by viewModel.conversationsState.collectAsStateWithLifecycle()
    val activeConversationId by viewModel.activeConversationId.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val messages by viewModel.messagesState.collectAsStateWithLifecycle()
    val draftInput by viewModel.draftInput.collectAsStateWithLifecycle()
    val pendingAttachment by viewModel.pendingAttachment.collectAsStateWithLifecycle()
    val editImageMode by viewModel.editImageMode.collectAsStateWithLifecycle()
    val streamState by viewModel.streamState.collectAsStateWithLifecycle()
    val voiceState by viewModel.voiceState.collectAsStateWithLifecycle()
    val voiceChatState by viewModel.voiceChatState.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(viewModel) {
        viewModel.snackbarEvents.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }
    LaunchedEffect(voiceState.voiceError) {
        voiceState.voiceError?.let { err ->
            snackbarHostState.showSnackbar(err)
            viewModel.voiceController.clearError()
        }
    }

    // Legacy API 24-28 storage permission for gallery saving (API 29+ needs zero permissions)
    var pendingSaveBitmap by remember { mutableStateOf<Bitmap?>(null) }
    val legacySavePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        val bmp = pendingSaveBitmap
        pendingSaveBitmap = null
        if (granted && bmp != null) {
            viewModel.saveImageToGallery(context, bmp)
        } else if (!granted) {
            viewModel.showToast("Storage permission is needed to save images on older Android versions.")
        }
    }

    val onSaveImage: (Bitmap) -> Unit = { bmp ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            viewModel.saveImageToGallery(context, bmp)
        } else {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
            if (granted) {
                viewModel.saveImageToGallery(context, bmp)
            } else {
                pendingSaveBitmap = bmp
                legacySavePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
    }

    // Zero-permission Android Photo Picker
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            viewModel.attachImage(context, uri)
        }
    }

    // Zero-permission SAF Document Picker (PDF, TXT, DOCX, Images)
    val documentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.attachDocument(context, uri)
        }
    }

    // Reliable system speech recognition dialog (works for Live Voice fallback)
    var pendingVoiceDialogForLiveChat by remember { mutableStateOf(false) }
    val dictationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val forLive = pendingVoiceDialogForLiveChat
        pendingVoiceDialogForLiveChat = false
        if (result.resultCode == Activity.RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val spoken = matches?.firstOrNull()?.trim().orEmpty()
            if (spoken.isNotBlank()) {
                if (forLive || voiceChatState.isOpen) {
                    viewModel.sendMessage(overridePrompt = spoken, fromVoiceChat = true)
                } else {
                    viewModel.appendDictatedText(spoken)
                }
            }
        }
    }

    val launchSystemVoiceDialog: (Boolean) -> Unit = { forLiveChat ->
        pendingVoiceDialogForLiveChat = forLiveChat
        try {
            dictationLauncher.launch(
                VoiceController.buildSpeechRecognizerIntent(
                    languageTag = settings.parsedLanguage.bcp47,
                    prompt = if (forLiveChat) "Speak to Zerion AI…" else "Dictate your message…"
                )
            )
        } catch (_: Exception) {
            pendingVoiceDialogForLiveChat = false
            viewModel.showToast("Voice recognition service is unavailable on this device.")
        }
    }

    // Runtime Microphone Permission for both Dictation (MediaRecorder + Gemini) and Live Voice Chat
    val micPermissionNeededMsg = stringResource(R.string.mic_permission_needed)
    val copiedToClipboardMsg = stringResource(R.string.copied_to_clipboard)
    var pendingVoiceAction by remember { mutableStateOf("dictation") }
    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        val action = pendingVoiceAction
        if (granted) {
            if (action == "live") {
                viewModel.openVoiceChat()
            } else {
                viewModel.startComposerDictation()
            }
        } else {
            viewModel.showToast(micPermissionNeededMsg)
        }
    }

    val onMicDictationClick: () -> Unit = {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            viewModel.startComposerDictation()
        } else {
            pendingVoiceAction = "dictation"
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val onLiveVoiceClick: () -> Unit = {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            viewModel.openVoiceChat()
        } else {
            pendingVoiceAction = "live"
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val activeTitle = remember(conversationsData, activeConversationId) {
        val list = (conversationsData as? DataState.Success)?.data.orEmpty()
        list.firstOrNull { it.id == activeConversationId }?.title ?: "Zerion AI"
    }

    ZerionTheme(
        themeMode = settings.parsedThemeMode,
        textSize = settings.parsedTextSize
    ) {
        when (currentScreen) {
            AppScreen.SETTINGS -> {
                SettingsScreen(
                    settings = settings,
                    voiceState = voiceState,
                    userDisplayName = user?.displayName ?: if (isGuest) "Guest" else "Zerion User",
                    userEmail = user?.email.orEmpty(),
                    userPhotoUrl = user?.photoUrl?.toString(),
                    isGuest = isGuest,
                    onBack = { viewModel.navigateTo(AppScreen.CHAT) },
                    onUpdateSettings = viewModel::updateSettings,
                    onTestVoice = { viewModel.voiceController.testVoice(settings.parsedLanguage.bcp47) },
                    onDeleteAllHistory = viewModel::deleteAllConversations,
                    onSignOut = {
                        viewModel.stopGeneration()
                        viewModel.voiceController.stopSpeaking()
                        if (isGuest) {
                            onExitGuest()
                        } else {
                            signOut(credentialManager, scope)
                        }
                    },
                    onSignInClick = triggerGoogleSignIn,
                    onRestartApp = {
                        val relaunch = context.packageManager.getLaunchIntentForPackage(context.packageName)
                            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        if (relaunch != null) {
                            context.startActivity(relaunch)
                        }
                        (context as? Activity)?.finishAffinity()
                        kotlin.system.exitProcess(0)
                    }
                )
            }
            AppScreen.CHAT -> {
            val drawerState = rememberDrawerState(DrawerValue.Closed)
            var showClearDialog by remember { mutableStateOf(false) }

            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val isExpandedScreen = maxWidth >= 840.dp

                val sidebarComposable: @Composable () -> Unit = {
                    ZerionSidebarContent(
                        groupedConversations = groupedConversations,
                        activeConversationId = activeConversationId,
                        searchQuery = searchQuery,
                        userDisplayName = user?.displayName ?: if (isGuest) "Guest" else "Zerion User",
                        userEmail = user?.email.orEmpty(),
                        userPhotoUrl = user?.photoUrl?.toString(),
                        isGuest = isGuest,
                        onSearchChange = viewModel::updateSearchQuery,
                        onNewChat = {
                            viewModel.startNewChat()
                            if (!isExpandedScreen) scope.launch { drawerState.close() }
                        },
                        onSelectConversation = { id ->
                            viewModel.selectConversation(id)
                            if (!isExpandedScreen) scope.launch { drawerState.close() }
                        },
                        onRenameConversation = viewModel::renameConversation,
                        onDeleteConversation = viewModel::deleteConversation,
                        onDeleteAllConversations = viewModel::deleteAllConversations,
                        onOpenSettings = {
                            viewModel.navigateTo(AppScreen.SETTINGS)
                            if (!isExpandedScreen) scope.launch { drawerState.close() }
                        },
                        onSignInClick = {
                            if (!isExpandedScreen) scope.launch { drawerState.close() }
                            triggerGoogleSignIn()
                        }
                    )
                }

                val chatContent: @Composable () -> Unit = {
                    Scaffold(
                        containerColor = MaterialTheme.colorScheme.background,
                        snackbarHost = { SnackbarHost(snackbarHostState) },
                        contentWindowInsets = WindowInsets(0, 0, 0, 0),
                        topBar = {
                            Box(
                                modifier = Modifier.windowInsetsPadding(
                                    WindowInsets.safeDrawing.only(
                                        androidx.compose.foundation.layout.WindowInsetsSides.Top +
                                            androidx.compose.foundation.layout.WindowInsetsSides.Horizontal
                                    )
                                )
                            ) {
                                ZerionTopBar(
                                    title = activeTitle,
                                    showMenuButton = !isExpandedScreen,
                                    hasMessages = messages.isNotEmpty(),
                                    onMenuClick = { scope.launch { drawerState.open() } },
                                    onNewChatClick = viewModel::startNewChat,
                                    onClearClick = { showClearDialog = true },
                                    onExportChatClick = {
                                        val export = viewModel.exportActiveChatAsText()
                                        if (export.isNotBlank()) {
                                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                                type = "text/plain"
                                                putExtra(Intent.EXTRA_TEXT, export)
                                            }
                                            context.startActivity(Intent.createChooser(shareIntent, "Share chat"))
                                        }
                                    }
                                )
                            }
                        }
                    ) { innerPadding ->
                        val listState = rememberLazyListState()
                        val isGenerating = streamState is StreamState.Thinking ||
                            streamState is StreamState.Streaming ||
                            streamState is StreamState.GeneratingImage
                        val lastModelIdx = remember(messages) { messages.indexOfLast { it.role == "model" } }

                        LaunchedEffect(messages.size, streamState) {
                            val totalItems = messages.size + (if (isGenerating || streamState is StreamState.Error) 1 else 0)
                            if (totalItems > 0) {
                                listState.animateScrollToItem(totalItems - 1)
                            }
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding)
                                .background(MaterialTheme.colorScheme.background)
                                .imePadding()
                                .navigationBarsPadding(),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                contentAlignment = Alignment.TopCenter
                            ) {
                                if (messages.isEmpty() && streamState == StreamState.Idle) {
                                    LazyColumn(
                                        modifier = Modifier.fillMaxSize(),
                                        contentPadding = PaddingValues(vertical = 12.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        item {
                                            WelcomeScreen(
                                                onSuggestionClick = { prompt ->
                                                    viewModel.sendMessage(overridePrompt = prompt)
                                                }
                                            )
                                        }
                                    }
                                } else {
                                    LazyColumn(
                                        state = listState,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .widthIn(max = 780.dp),
                                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
                                        verticalArrangement = Arrangement.spacedBy(16.dp)
                                    ) {
                                        itemsIndexed(
                                            items = messages,
                                            key = { idx, m -> m.id.ifBlank { "msg_$idx" } }
                                        ) { index, msg ->
                                            MessageBubble(
                                                message = msg,
                                                isLastModelMessage = index == lastModelIdx && !isGenerating,
                                                voiceState = voiceState,
                                                onCopy = { viewModel.showToast(copiedToClipboardMsg) },
                                                onToggleSpeak = {
                                                    viewModel.voiceController.toggleSpeakMessage(
                                                        messageId = msg.id,
                                                        rawText = msg.text,
                                                        languageTag = settings.parsedLanguage.bcp47
                                                    )
                                                },
                                                onStopSpeak = viewModel.voiceController::stopSpeaking,
                                                onRegenerate = viewModel::regenerateLastResponse,
                                                onSaveImage = onSaveImage,
                                                onEditImageAgain = viewModel::reuseImageForEditing,
                                                onShare = { textToShare ->
                                                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                                        type = "text/plain"
                                                        putExtra(Intent.EXTRA_TEXT, textToShare)
                                                    }
                                                    context.startActivity(Intent.createChooser(shareIntent, "Share reply"))
                                                },
                                                onFollowUpClick = { followUp ->
                                                    viewModel.sendMessage(overridePrompt = followUp)
                                                }
                                            )
                                        }

                                        if (isGenerating) {
                                            item(key = "streaming_bubble") {
                                                StreamingAssistantBubble(streamState)
                                            }
                                        }

                                        if (streamState is StreamState.Error) {
                                            val err = streamState as StreamState.Error
                                            val isAppCheck = err.message.contains("App Check", ignoreCase = true)
                                            item(key = "error_banner") {
                                                ErrorBanner(
                                                    message = err.message,
                                                    canRetry = !err.retryPrompt.isNullOrBlank(),
                                                    onRetry = {
                                                        val retry = err.retryPrompt
                                                        viewModel.dismissError()
                                                        if (!retry.isNullOrBlank()) {
                                                            viewModel.sendMessage(overridePrompt = retry)
                                                        }
                                                    },
                                                    onDismiss = viewModel::dismissError,
                                                    actionLabel = if (isAppCheck) "Fix" else null,
                                                    onAction = if (isAppCheck) {
                                                        { viewModel.navigateTo(AppScreen.SETTINGS) }
                                                    } else {
                                                        null
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            val activeChatMode by viewModel.chatMode.collectAsStateWithLifecycle()
                            ChatModeBar(
                                selectedMode = activeChatMode,
                                onSelectMode = viewModel::setChatMode,
                                modifier = Modifier.widthIn(max = 780.dp)
                            )

                            ChatComposerBar(
                                inputText = draftInput,
                                onInputChange = viewModel::updateDraftInput,
                                pendingAttachment = pendingAttachment,
                                editImageMode = editImageMode,
                                isGenerating = isGenerating,
                                voiceState = voiceState,
                                onSend = { viewModel.sendMessage() },
                                onStop = viewModel::stopGeneration,
                                onPickImage = {
                                    photoPickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                onPickFile = {
                                    documentPickerLauncher.launch(
                                        arrayOf(
                                            "application/pdf",
                                            "text/plain",
                                            "text/markdown",
                                            "text/csv",
                                            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                                            "image/*"
                                        )
                                    )
                                },
                                onRemoveAttachment = viewModel::removeAttachment,
                                onToggleEditImageMode = viewModel::toggleEditImageMode,
                                onApplyQuickEditPrompt = viewModel::applyQuickImageEditPrompt,
                                onMicDictationClick = onMicDictationClick,
                                onCancelDictation = viewModel::cancelComposerDictation,
                                onLiveVoiceClick = onLiveVoiceClick,
                                modifier = Modifier.widthIn(max = 780.dp)
                            )
                        }
                    }
                }

                if (isExpandedScreen) {
                    PermanentNavigationDrawer(drawerContent = sidebarComposable) {
                        chatContent()
                    }
                } else {
                    ModalNavigationDrawer(
                        drawerState = drawerState,
                        drawerContent = sidebarComposable
                    ) {
                        chatContent()
                    }
                }
            }

            if (showClearDialog) {
                AlertDialog(
                    onDismissRequest = { showClearDialog = false },
                    title = { Text("Clear Conversation?") },
                    text = { Text("This clears all messages inside this chat.") },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                showClearDialog = false
                                viewModel.clearActiveConversation()
                            }
                        ) { Text("Clear") }
                    },
                    dismissButton = {
                        TextButton(onClick = { showClearDialog = false }) { Text("Cancel") }
                    }
                )
            }
            if (voiceChatState.isOpen) {
                VoiceChatOverlay(
                    state = voiceChatState,
                    liveAudioAmplitude = voiceState.audioAmplitude,
                    liveDurationSec = voiceState.recordingDurationSec,
                    onTogglePause = viewModel::togglePauseVoiceChat,
                    onInterruptOrSpeak = viewModel::interruptOrSpeakVoiceChat,
                    onLaunchVoiceDialog = {
                        viewModel.voiceController.cancelAudioRecording()
                        viewModel.voiceController.stopListening()
                        viewModel.voiceController.stopSpeaking()
                        launchSystemVoiceDialog(true)
                    },
                    onClose = viewModel::closeVoiceChat
                )
            }
            }
        }
    }
}
