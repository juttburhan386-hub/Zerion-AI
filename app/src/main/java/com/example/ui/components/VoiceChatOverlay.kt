package com.example.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.VoiceChatPhase
import com.example.data.VoiceChatUiState
import com.example.ui.theme.ZerionAccent
import com.example.ui.theme.ZerionAccentBright
import com.example.ui.theme.ZerionCyanSpark
import com.example.ui.theme.ZerionPrimaryBg
import com.example.ui.theme.ZerionTextMuted

@Composable
fun VoiceChatOverlay(
    state: VoiceChatUiState,
    liveAudioAmplitude: Float = 0f,
    liveDurationSec: Int = 0,
    onTogglePause: () -> Unit,
    onInterruptOrSpeak: () -> Unit,
    onLaunchVoiceDialog: () -> Unit,
    onClose: () -> Unit
) {
    val infinite = rememberInfiniteTransition(label = "voice_orb")
    val pulse by infinite.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "voice_pulse"
    )
    val outerPulse by infinite.animateFloat(
        initialValue = 1.0f,
        targetValue = 1.32f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "voice_outer_pulse"
    )

    val isActive = state.phase == VoiceChatPhase.LISTENING ||
        state.phase == VoiceChatPhase.SPEAKING ||
        state.phase == VoiceChatPhase.THINKING

    val orbGradient = when (state.phase) {
        VoiceChatPhase.LISTENING -> Brush.radialGradient(listOf(ZerionCyanSpark, ZerionAccent))
        VoiceChatPhase.THINKING -> Brush.radialGradient(listOf(ZerionAccentBright, Color(0xFF4C1D95)))
        VoiceChatPhase.SPEAKING -> Brush.radialGradient(listOf(Color(0xFFC084FC), ZerionAccent, Color(0xFF2563EB)))
        VoiceChatPhase.PAUSED, VoiceChatPhase.UNAVAILABLE ->
            Brush.radialGradient(listOf(Color(0xFF3A3C47), Color(0xFF1F2128)))
    }

    val statusTitle = when {
        state.isTranscribing -> "Understanding voice…"
        state.phase == VoiceChatPhase.LISTENING -> {
            val mins = liveDurationSec / 60
            val secs = liveDurationSec % 60
            if (liveDurationSec > 0) String.format("Listening… %d:%02d", mins, secs) else "Listening…"
        }
        state.phase == VoiceChatPhase.THINKING -> "Zerion is thinking…"
        state.phase == VoiceChatPhase.SPEAKING -> "Zerion is speaking…"
        state.phase == VoiceChatPhase.PAUSED -> "Tap orb to speak"
        else -> "Mic unavailable"
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(
                        ZerionPrimaryBg,
                        Color(0xFF141322),
                        ZerionPrimaryBg
                    )
                )
            )
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 24.dp, vertical = 20.dp)
            .testTag("voice_chat_overlay")
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    text = stringResource(R.string.voice_chat_title),
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White
                )
                Text(
                    text = "Hands-free conversation with Gemini",
                    style = MaterialTheme.typography.labelSmall,
                    color = ZerionTextMuted
                )
            }
            IconButton(
                onClick = onClose,
                modifier = Modifier.testTag("voice_overlay_close_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Close voice chat",
                    tint = Color.White
                )
            }
        }

        // Center animated orb + live captions
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier.size(210.dp),
                contentAlignment = Alignment.Center
            ) {
                if (isActive) {
                    Box(
                        modifier = Modifier
                            .size(164.dp)
                            .scale(outerPulse)
                            .clip(CircleShape)
                            .background(ZerionAccent.copy(alpha = 0.16f))
                    )
                }
                val dynamicScale = when {
                    state.phase == VoiceChatPhase.LISTENING -> 0.94f + (liveAudioAmplitude * 0.24f)
                    isActive -> pulse
                    else -> 1f
                }
                Surface(
                    onClick = onInterruptOrSpeak,
                    shape = CircleShape,
                    color = Color.Transparent,
                    modifier = Modifier
                        .size(148.dp)
                        .scale(dynamicScale)
                        .testTag("voice_orb_button")
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(orbGradient),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = when (state.phase) {
                                VoiceChatPhase.LISTENING -> Icons.Rounded.Mic
                                VoiceChatPhase.SPEAKING -> Icons.Rounded.VolumeUp
                                VoiceChatPhase.THINKING -> Icons.Rounded.GraphicEq
                                VoiceChatPhase.PAUSED, VoiceChatPhase.UNAVAILABLE -> Icons.Rounded.MicOff
                            },
                            contentDescription = statusTitle,
                            tint = Color.White,
                            modifier = Modifier.size(54.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(28.dp))

            Text(
                text = statusTitle,
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White,
                textAlign = TextAlign.Center
            )

            Spacer(Modifier.height(12.dp))

            if (state.phase == VoiceChatPhase.LISTENING) {
                Row(
                    modifier = Modifier.padding(bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val factors = listOf(0.35f, 0.65f, 0.9f, 1.0f, 0.9f, 0.65f, 0.35f)
                    factors.forEach { factor ->
                        val h = (8f + (26f * liveAudioAmplitude * factor)).dp
                        Box(
                            modifier = Modifier
                                .width(4.dp)
                                .height(h)
                                .clip(CircleShape)
                                .background(ZerionCyanSpark)
                        )
                    }
                }
            }

            val mainCaption = when {
                state.statusNote != null -> state.statusNote
                state.phase == VoiceChatPhase.LISTENING && state.liveTranscript.isNotBlank() ->
                    "“${state.liveTranscript}”"
                state.phase == VoiceChatPhase.LISTENING ->
                    "Speak naturally — tap the orb when you're done!"
                state.phase == VoiceChatPhase.THINKING && state.lastUserText.isNotBlank() ->
                    "“${state.lastUserText}”"
                state.phase == VoiceChatPhase.SPEAKING && state.lastAssistantText.isNotBlank() ->
                    state.lastAssistantText
                state.phase == VoiceChatPhase.PAUSED ->
                    "Tap the orb or use Voice Dialog below to speak."
                else -> "Use the system Voice Dialog below or type in chat."
            }

            Surface(
                shape = RoundedCornerShape(18.dp),
                color = Color(0xFF191B20).copy(alpha = 0.86f),
                border = BorderStroke(1.dp, Color(0xFF2A2B32)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = mainCaption,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (state.phase == VoiceChatPhase.LISTENING && state.liveTranscript.isNotBlank()) {
                        ZerionCyanSpark
                    } else {
                        Color.White.copy(alpha = 0.9f)
                    },
                    textAlign = TextAlign.Center,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp)
                )
            }

            Spacer(Modifier.height(14.dp))
            TextButton(
                onClick = onLaunchVoiceDialog,
                modifier = Modifier.testTag("voice_system_dialog_button")
            ) {
                Icon(Icons.Rounded.Mic, contentDescription = null, tint = ZerionAccentBright, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Use System Voice Dialog", color = ZerionAccentBright)
            }
        }

        // Bottom controls
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .padding(bottom = 12.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (state.phase != VoiceChatPhase.UNAVAILABLE) {
                Surface(
                    onClick = onTogglePause,
                    shape = CircleShape,
                    color = Color(0xFF24262E),
                    border = BorderStroke(1.dp, Color(0xFF3A3C47)),
                    modifier = Modifier
                        .size(64.dp)
                        .testTag("voice_pause_resume_button")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (state.phase == VoiceChatPhase.PAUSED) Icons.Rounded.Mic else Icons.Rounded.MicOff,
                            contentDescription = if (state.phase == VoiceChatPhase.PAUSED) "Resume listening" else "Pause mic",
                            tint = Color.White,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                }
                Spacer(Modifier.width(24.dp))
            }

            Surface(
                onClick = onClose,
                shape = CircleShape,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .size(64.dp)
                    .testTag("voice_end_button")
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Stop,
                        contentDescription = "End live voice chat",
                        tint = Color.White,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }
        }
    }
}
