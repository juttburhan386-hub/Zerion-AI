package com.example.voice

import android.content.Context
import android.content.Intent
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.Locale
import java.util.UUID

data class RecordedAudio(
    val bytes: ByteArray,
    val mimeType: String,
    val durationSec: Int
)

data class VoiceUiState(
    val listening: Boolean = false,
    val isRecording: Boolean = false,
    val isTranscribing: Boolean = false,
    val audioAmplitude: Float = 0f,
    val recordingDurationSec: Int = 0,
    val partialTranscript: String = "",
    val speakingMessageId: String? = null,
    val paused: Boolean = false,
    val ttsReady: Boolean = false,
    val availableVoices: List<String> = emptyList(),
    val voiceError: String? = null
)

class VoiceController(context: Context) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var voicesByName: Map<String, Voice> = emptyMap()
    private var lastSpokenText: String = ""
    private var currentRate: Float = 1.0f
    private var currentPitch: Float = 1.0f
    private var currentVoiceName: String = ""

    private var onFinalTranscript: ((String) -> Unit)? = null
    private var onSoftNoMatch: (() -> Unit)? = null
    private var onFatalListenError: ((String) -> Unit)? = null
    private var onSpeechFinishedCallback: (() -> Unit)? = null
    private var pendingStartRunnable: Runnable? = null

    private var mediaRecorder: MediaRecorder? = null
    private var recordingFile: File? = null
    private var recordingStartedAtMs: Long = 0L
    private var onMaxDurationCallback: (() -> Unit)? = null
    private var amplitudePollRunnable: Runnable? = null

    private val _state = MutableStateFlow(VoiceUiState())
    val state: StateFlow<VoiceUiState> = _state.asStateFlow()

    init {
        initTts()
    }

    fun isSpeechRecognitionAvailable(): Boolean =
        runCatching { SpeechRecognizer.isRecognitionAvailable(appContext) }.getOrDefault(false)

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun initTts() {
        try {
            tts = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val engine = tts ?: return@TextToSpeech
                    engine.language = Locale.US
                    val voices = runCatching {
                        engine.voices
                            ?.filter { !it.isNetworkConnectionRequired }
                            ?.sortedWith(compareBy({ it.locale.language != "en" }, { it.locale.displayName }, { it.name }))
                            .orEmpty()
                    }.getOrDefault(emptyList())
                    voicesByName = voices.associateBy { it.name }
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}
                        override fun onDone(utteranceId: String?) {
                            mainHandler.post {
                                val doneCb = onSpeechFinishedCallback
                                onSpeechFinishedCallback = null
                                if (!_state.value.paused) {
                                    _state.value = _state.value.copy(speakingMessageId = null, paused = false)
                                }
                                doneCb?.invoke()
                            }
                        }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            mainHandler.post {
                                val doneCb = onSpeechFinishedCallback
                                onSpeechFinishedCallback = null
                                _state.value = _state.value.copy(speakingMessageId = null, paused = false)
                                doneCb?.invoke()
                            }
                        }
                    })
                    _state.value = _state.value.copy(
                        ttsReady = true,
                        availableVoices = voices.map { it.name }.take(30)
                    )
                    applyVoiceSettings(currentRate, currentPitch, currentVoiceName)
                }
            }
        } catch (_: Exception) {
            _state.value = _state.value.copy(ttsReady = false)
        }
    }

    fun applyVoiceSettings(rate: Float, pitch: Float, voiceName: String) {
        currentRate = rate.coerceIn(0.5f, 2.0f)
        currentPitch = pitch.coerceIn(0.5f, 2.0f)
        currentVoiceName = voiceName
        val engine = tts ?: return
        runCatching { engine.setSpeechRate(currentRate) }
        runCatching { engine.setPitch(currentPitch) }
        val matched = voicesByName[voiceName]
        if (matched != null) {
            runCatching { engine.voice = matched }
        }
    }

    private fun destroyRecognizerLocked() {
        runCatching { speechRecognizer?.cancel() }
        runCatching { speechRecognizer?.destroy() }
        speechRecognizer = null
    }

    fun startListening(
        languageTag: String,
        suppressSoftErrors: Boolean = false,
        onPartial: ((String) -> Unit)? = null,
        onNoMatch: (() -> Unit)? = null,
        onFatalError: ((String) -> Unit)? = null,
        onResult: (String) -> Unit
    ) {
        val safeLocale = resolveRecognitionLocale(languageTag)
        runOnMain {
            pendingStartRunnable?.let { mainHandler.removeCallbacks(it) }
            pendingStartRunnable = null

            if (!isSpeechRecognitionAvailable()) {
                val msg = "Inline voice service isn't available here. Tap the Mic Dialog button or type in chat."
                _state.value = _state.value.copy(listening = false, partialTranscript = "")
                if (onFatalError != null) onFatalError(msg)
                else _state.value = _state.value.copy(voiceError = msg)
                return@runOnMain
            }

            // Release TTS audio focus first, then start recognizer after a brief pause
            val wasSpeaking = _state.value.speakingMessageId != null
            stopSpeaking()

            onFinalTranscript = onResult
            onSoftNoMatch = onNoMatch
            onFatalListenError = onFatalError

            val startAction = Runnable {
                try {
                    destroyRecognizerLocked()
                    val recognizer = SpeechRecognizer.createSpeechRecognizer(appContext)
                    speechRecognizer = recognizer
                    recognizer.setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {
                            _state.value = _state.value.copy(
                                listening = true,
                                partialTranscript = "",
                                voiceError = null
                            )
                        }
                        override fun onBeginningOfSpeech() {}
                        override fun onRmsChanged(rmsdB: Float) {}
                        override fun onBufferReceived(buffer: ByteArray?) {}
                        override fun onEndOfSpeech() {
                            _state.value = _state.value.copy(listening = false)
                        }
                        override fun onError(error: Int) {
                            _state.value = _state.value.copy(listening = false, partialTranscript = "")
                            when (error) {
                                SpeechRecognizer.ERROR_NO_MATCH,
                                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                                    if (suppressSoftErrors && onSoftNoMatch != null) {
                                        onSoftNoMatch?.invoke()
                                    } else {
                                        _state.value = _state.value.copy(
                                            voiceError = "No speech heard. Tap the mic and speak clearly."
                                        )
                                    }
                                }
                                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                                SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> {
                                    val msg = "Selected language voice pack missing. Switched to English — tap to retry."
                                    onFatalListenError?.invoke(msg) ?: run {
                                        _state.value = _state.value.copy(voiceError = msg)
                                    }
                                }
                                SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                                SpeechRecognizer.ERROR_CLIENT,
                                SpeechRecognizer.ERROR_AUDIO -> {
                                    val msg = "Microphone was busy. Tap the mic orb or use Voice Dialog."
                                    onFatalListenError?.invoke(msg) ?: run {
                                        _state.value = _state.value.copy(voiceError = msg)
                                    }
                                }
                                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                                    val msg = "Microphone permission is required."
                                    onFatalListenError?.invoke(msg) ?: run {
                                        _state.value = _state.value.copy(voiceError = msg)
                                    }
                                }
                                SpeechRecognizer.ERROR_NETWORK,
                                SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> {
                                    val msg = "Internet connection needed for voice recognition."
                                    onFatalListenError?.invoke(msg) ?: run {
                                        _state.value = _state.value.copy(voiceError = msg)
                                    }
                                }
                                else -> {
                                    val msg = "Tap the mic orb to speak again or use Voice Dialog."
                                    if (suppressSoftErrors) {
                                        onFatalListenError?.invoke(msg)
                                    }
                                }
                            }
                        }
                        override fun onResults(results: Bundle?) {
                            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            val text = matches?.firstOrNull().orEmpty().trim()
                            _state.value = _state.value.copy(listening = false, partialTranscript = "")
                            if (text.isNotEmpty()) {
                                onFinalTranscript?.invoke(text)
                            } else {
                                onSoftNoMatch?.invoke()
                            }
                        }
                        override fun onPartialResults(partialResults: Bundle?) {
                            val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                            _state.value = _state.value.copy(partialTranscript = partial)
                            if (partial.isNotBlank()) {
                                onPartial?.invoke(partial)
                            }
                        }
                        override fun onEvent(eventType: Int, params: Bundle?) {}
                    })

                    val intent = buildSpeechRecognizerIntent(safeLocale, prompt = null)
                    _state.value = _state.value.copy(listening = true, partialTranscript = "", voiceError = null)
                    recognizer.startListening(intent)
                } catch (e: Exception) {
                    val msg = e.localizedMessage ?: "Unable to start microphone."
                    _state.value = _state.value.copy(listening = false, partialTranscript = "")
                    if (onFatalError != null) onFatalError(msg)
                    else _state.value = _state.value.copy(voiceError = msg)
                }
            }

            if (wasSpeaking) {
                pendingStartRunnable = startAction
                mainHandler.postDelayed(startAction, 320L)
            } else {
                startAction.run()
            }
        }
    }

    fun stopListening() {
        runOnMain {
            pendingStartRunnable?.let { mainHandler.removeCallbacks(it) }
            pendingStartRunnable = null
            onSoftNoMatch = null
            destroyRecognizerLocked()
            _state.value = _state.value.copy(listening = false, partialTranscript = "")
        }
    }

    /**
     * Records real microphone audio to a temporary cache file (M4A/AAC, 16 kHz, 48 kbps)
     * so Gemini can transcribe Urdu, Roman Urdu, and English accurately without relying on
     * flaky device-specific SpeechRecognizer services.
     */
    fun startAudioRecording(
        maxDurationSec: Int = 45,
        onMaxDuration: (() -> Unit)? = null
    ): Boolean {
        stopSpeaking()
        stopListening()
        cancelAudioRecordingInternal(updateState = false)

        val outFile = File(appContext.cacheDir, "zerion_voice_${System.currentTimeMillis()}.m4a")
        return try {
            @Suppress("DEPRECATION")
            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(appContext)
            } else {
                MediaRecorder()
            }
            recorder.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(16_000)
                setAudioEncodingBitRate(48_000)
                setMaxDuration(maxDurationSec * 1000)
                setOutputFile(outFile.absolutePath)
                setOnInfoListener { _, what, _ ->
                    if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) {
                        mainHandler.post { onMaxDurationCallback?.invoke() }
                    }
                }
                prepare()
                start()
            }
            mediaRecorder = recorder
            recordingFile = outFile
            recordingStartedAtMs = System.currentTimeMillis()
            onMaxDurationCallback = onMaxDuration
            _state.value = _state.value.copy(
                isRecording = true,
                isTranscribing = false,
                audioAmplitude = 0.08f,
                recordingDurationSec = 0,
                voiceError = null
            )
            startAmplitudePolling()
            true
        } catch (e: Exception) {
            runCatching { outFile.delete() }
            mediaRecorder = null
            recordingFile = null
            onMaxDurationCallback = null
            val msg = "Unable to access microphone: ${e.localizedMessage ?: "Audio hardware busy or unavailable."}"
            _state.value = _state.value.copy(
                isRecording = false,
                audioAmplitude = 0f,
                recordingDurationSec = 0,
                voiceError = msg
            )
            false
        }
    }

    private fun startAmplitudePolling() {
        amplitudePollRunnable?.let { mainHandler.removeCallbacks(it) }
        val task = object : Runnable {
            override fun run() {
                val recorder = mediaRecorder ?: return
                val rawAmp = runCatching { recorder.maxAmplitude }.getOrDefault(0)
                val normalized = (rawAmp / 22_000f).coerceIn(0.05f, 1.0f)
                val elapsedSec = ((System.currentTimeMillis() - recordingStartedAtMs) / 1000L).toInt().coerceAtLeast(0)
                _state.value = _state.value.copy(
                    audioAmplitude = normalized,
                    recordingDurationSec = elapsedSec
                )
                mainHandler.postDelayed(this, 85L)
            }
        }
        amplitudePollRunnable = task
        mainHandler.postDelayed(task, 85L)
    }

    private fun stopAmplitudePolling() {
        amplitudePollRunnable?.let { mainHandler.removeCallbacks(it) }
        amplitudePollRunnable = null
    }

    fun stopAudioRecording(): RecordedAudio? {
        stopAmplitudePolling()
        onMaxDurationCallback = null
        val recorder = mediaRecorder
        val file = recordingFile
        val elapsedSec = ((System.currentTimeMillis() - recordingStartedAtMs) / 1000L).toInt().coerceAtLeast(0)
        mediaRecorder = null
        recordingFile = null

        if (recorder != null) {
            runCatching { recorder.stop() }
            runCatching { recorder.reset() }
            runCatching { recorder.release() }
        }

        _state.value = _state.value.copy(
            isRecording = false,
            audioAmplitude = 0f,
            recordingDurationSec = 0
        )

        if (file == null || !file.exists()) return null
        return try {
            val bytes = file.readBytes()
            runCatching { file.delete() }
            if (bytes.size < 256) {
                null
            } else {
                RecordedAudio(
                    bytes = bytes,
                    mimeType = "audio/mp4",
                    durationSec = elapsedSec.coerceAtLeast(1)
                )
            }
        } catch (_: Exception) {
            runCatching { file.delete() }
            null
        }
    }

    fun cancelAudioRecording() {
        cancelAudioRecordingInternal(updateState = true)
    }

    private fun cancelAudioRecordingInternal(updateState: Boolean) {
        stopAmplitudePolling()
        onMaxDurationCallback = null
        val recorder = mediaRecorder
        val file = recordingFile
        mediaRecorder = null
        recordingFile = null
        if (recorder != null) {
            runCatching { recorder.stop() }
            runCatching { recorder.reset() }
            runCatching { recorder.release() }
        }
        if (file != null) {
            runCatching { file.delete() }
        }
        if (updateState) {
            _state.value = _state.value.copy(
                isRecording = false,
                isTranscribing = false,
                audioAmplitude = 0f,
                recordingDurationSec = 0
            )
        }
    }

    fun setTranscribing(active: Boolean) {
        _state.value = _state.value.copy(isTranscribing = active)
    }

    fun speakForVoiceChat(
        rawText: String,
        languageTag: String,
        onDone: () -> Unit
    ) {
        val engine = tts
        if (engine == null || !_state.value.ttsReady) {
            mainHandler.postDelayed(onDone, 1000L)
            return
        }
        onSpeechFinishedCallback = onDone
        speakInternal(engine, "live_voice_reply", rawText, resolveTtsLocale(languageTag))
    }

    fun toggleSpeakMessage(messageId: String, rawText: String, languageTag: String) {
        val engine = tts ?: return
        onSpeechFinishedCallback = null
        val current = _state.value
        if (current.speakingMessageId == messageId) {
            if (!current.paused) {
                engine.stop()
                _state.value = current.copy(paused = true)
            } else {
                speakInternal(engine, messageId, lastSpokenText.ifBlank { rawText }, resolveTtsLocale(languageTag))
            }
            return
        }
        speakInternal(engine, messageId, rawText, resolveTtsLocale(languageTag))
    }

    private fun speakInternal(engine: TextToSpeech, messageId: String, rawText: String, languageBcp47: String) {
        val cleaned = cleanMarkdownForSpeech(rawText)
        if (cleaned.isBlank()) {
            val cb = onSpeechFinishedCallback
            onSpeechFinishedCallback = null
            cb?.invoke()
            return
        }
        lastSpokenText = cleaned
        applyVoiceSettings(currentRate, currentPitch, currentVoiceName)
        if (currentVoiceName.isBlank()) {
            val locale = Locale.forLanguageTag(languageBcp47)
            val availability = runCatching { engine.isLanguageAvailable(locale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
            if (availability >= TextToSpeech.LANG_AVAILABLE) {
                runCatching { engine.language = locale }
            } else {
                runCatching { engine.language = Locale.US }
            }
        }
        _state.value = _state.value.copy(speakingMessageId = messageId, paused = false)
        val result = runCatching {
            engine.speak(cleaned, TextToSpeech.QUEUE_FLUSH, null, UUID.randomUUID().toString())
        }.getOrDefault(TextToSpeech.ERROR)
        if (result == TextToSpeech.ERROR) {
            val cb = onSpeechFinishedCallback
            onSpeechFinishedCallback = null
            _state.value = _state.value.copy(speakingMessageId = null, paused = false)
            cb?.invoke()
        }
    }

    fun stopSpeaking() {
        onSpeechFinishedCallback = null
        runCatching { tts?.stop() }
        _state.value = _state.value.copy(speakingMessageId = null, paused = false)
    }

    fun testVoice(languageTag: String) {
        val sample = when {
            languageTag.startsWith("ur") -> "السلام علیکم، میں زیریون اے آئی ہوں۔"
            else -> "Hello, I am Zerion AI. Your intelligence, without limits."
        }
        val engine = tts ?: return
        onSpeechFinishedCallback = null
        speakInternal(engine, "voice_test_preview", sample, resolveTtsLocale(languageTag))
    }

    fun clearError() {
        _state.value = _state.value.copy(voiceError = null)
    }

    fun release() {
        mainHandler.removeCallbacksAndMessages(null)
        pendingStartRunnable = null
        cancelAudioRecordingInternal(updateState = false)
        onSpeechFinishedCallback = null
        onSoftNoMatch = null
        onFatalListenError = null
        onFinalTranscript = null
        destroyRecognizerLocked()
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
    }

    private fun cleanMarkdownForSpeech(input: String): String =
        input
            .replace(Regex("```[\\s\\S]*?```"), " Code snippet omitted. ")
            .replace(Regex("`([^`]*)`"), "$1")
            .replace(Regex("[#*_~>|]"), " ")
            // Strip common emoji/symbol ranges so TTS reads smoothly without saying emoji names
            .replace(Regex("[\\x{1F300}-\\x{1FAFF}\\x{2600}-\\x{27BF}]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(3800)

    companion object {
        fun resolveRecognitionLocale(rawTag: String): String = when {
            rawTag.equals("en-PK", ignoreCase = true) -> "en-US"
            rawTag.startsWith("ur", ignoreCase = true) -> "ur-PK"
            rawTag.isBlank() -> "en-US"
            else -> rawTag
        }

        fun resolveTtsLocale(rawTag: String): String = when {
            rawTag.equals("en-PK", ignoreCase = true) -> "en-US"
            rawTag.startsWith("ur", ignoreCase = true) -> "ur-PK"
            else -> rawTag.ifBlank { "en-US" }
        }

        fun buildSpeechRecognizerIntent(
            languageTag: String,
            prompt: String? = "Speak to Zerion AI…"
        ): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            val safeLocale = resolveRecognitionLocale(languageTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, safeLocale)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, safeLocale)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            if (!prompt.isNullOrBlank()) {
                putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
            }
        }
    }
}
