package com.mayraa.ui.components

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.mayraa.data.jarvis.JarvisController
import com.mayraa.data.jarvis.JarvisPreferences
import com.mayraa.i18n.L
import kotlin.math.roundToInt

private val MicCyan = Color(0xFF22D3EE)
private val MicBlue = Color(0xFF3B82F6)

/**
 * The voice mic button that sits where the floating pet (Gemmy) used to float: a small draggable circle at the screen
 * edge. It is the entry point to Mayra's voice mode before voice is turned on; once Mayra is on with its voice, the
 * Mayra orb itself is the mic and this button steps aside so there are never two voice buttons on screen.
 *
 * Tap = talk (Mayra on) or open Settings → Mayra (voice still off). Long-press = Mayra settings. Dragging snaps it to
 * the nearest edge and remembers the place as Mayra's own orb position, so turning Mayra on moves the orb right there.
 */
@Composable
fun FloatingVoiceMic(modifier: Modifier = Modifier) {
    if (!JarvisController.isAttached) return

    val enabled by JarvisPreferences.enabled.state.collectAsState()
    val voiceOn by JarvisPreferences.voiceAssistant.state.collectAsState()

    // With Mayra on and its voice on, JarvisOverlay draws the orb/mic already.
    if (enabled && voiceOn) return

    val density = LocalDensity.current

    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) JarvisController.onMicPressed()
    }

    val onTap: () -> Unit = {
        when {
            !enabled || !voiceOn -> {
                AppToastHelper.showToast(L.components.floatingVoiceMic.turnOnMayraVoice, ChatToastType.INFO)
                JarvisController.requestSettings("MAYRA")
            }
            !JarvisController.hasMic() -> micLauncher.launch(Manifest.permission.RECORD_AUDIO)
            else -> JarvisController.onMicPressed()
        }
    }

    val pulse by rememberInfiniteTransition(label = "mic-pulse").animateFloat(
        initialValue = 0.88f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1400), repeatMode = RepeatMode.Reverse),
        label = "mic-pulse-alpha"
    )

    val button = 56.dp
    val buttonPx = with(density) { button.toPx() }
    val marginPx = with(density) { 10.dp.toPx() }
    val topPx = with(density) { 72.dp.toPx() }
    val bottomPx = with(density) { 96.dp.toPx() }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val usable = (heightPx - topPx - bottomPx - buttonPx).coerceAtLeast(1f)
        val side = JarvisPreferences.orbSide.value
        val ratio = JarvisPreferences.orbY.value.coerceIn(0f, 1f)
        val startX = if (side == "left") marginPx else widthPx - marginPx - buttonPx
        val startY = topPx + ratio * usable

        var position by remember(widthPx, heightPx) { mutableStateOf(Offset(startX, startY)) }

        fun snap() {
            val newSide = if (position.x + buttonPx / 2 < widthPx / 2) "left" else "right"
            val newY = position.y.coerceIn(topPx, (heightPx - bottomPx - buttonPx).coerceAtLeast(topPx))
            position = Offset(if (newSide == "left") marginPx else widthPx - marginPx - buttonPx, newY)
            JarvisPreferences.orbSide.set(newSide)
            JarvisPreferences.orbY.set(((newY - topPx) / usable).coerceIn(0f, 1f))
        }

        Box(
            modifier = Modifier
                .offset { IntOffset(position.x.roundToInt(), position.y.roundToInt()) }
                .size(button)
                .clip(CircleShape)
                .background(Brush.linearGradient(listOf(MicCyan, MicBlue)))
                .alpha(pulse)
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragEnd = { snap() },
                        onDragCancel = { snap() },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            position = Offset(
                                (position.x + dragAmount.x).coerceIn(marginPx, (widthPx - marginPx - buttonPx).coerceAtLeast(marginPx)),
                                (position.y + dragAmount.y).coerceIn(topPx, (heightPx - bottomPx - buttonPx).coerceAtLeast(topPx))
                            )
                        }
                    )
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { onTap() },
                        onLongPress = { JarvisController.requestSettings("MAYRA") }
                    )
                }
                .semantics(mergeDescendants = true) {
                    contentDescription = L.components.floatingVoiceMic.talkToMayra
                    role = Role.Button
                    onClick(label = L.components.floatingVoiceMic.talkToMayra) { onTap(); true }
                    onLongClick(label = L.components.floatingVoiceMic.mayraSettings) {
                        JarvisController.requestSettings("MAYRA"); true
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Filled.Mic,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(26.dp)
            )
        }
    }
}
