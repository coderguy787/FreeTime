package com.freetime.app.ui.animations

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.zIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ============================================================================
// Telegram-style spring physics constants
// ============================================================================

// Fast, snappy spring for buttons and taps
val springFast = spring<Float>(dampingRatio = 0.7f, stiffness = 1000f)
// Gentle spring for message entrances
val springMessage = spring<Float>(dampingRatio = 0.8f, stiffness = 700f)
// Bouncy spring for pull-to-refresh and playful effects
val springBouncy = spring<Float>(dampingRatio = 0.6f, stiffness = 900f)
// Smooth easing for fades and slides
val easeFast = FastOutSlowInEasing
val easeSmooth = LinearOutSlowInEasing

// ============================================================================
// Existing animations (preserved)
// ============================================================================

// ============================================================================
// NEW Telegram-style animations
// ============================================================================

/**
 * Telegram-style message bubble entrance animation.
 * Uses spring physics with a slight bounce, staggered by message index.
 */
@Composable
fun TelegramMessageEntrance(
    messageId: String,
    index: Int,
    staggerDelayMs: Int = 40,
    content: @Composable () -> Unit
) {
    val delay = index * staggerDelayMs
    val alpha = remember { Animatable(0f) }
    val scale = remember { Animatable(0.8f) }
    val offsetY = remember { Animatable(12f) }

    LaunchedEffect(messageId) {
        launch {
            alpha.animateTo(
                1f,
                tween(300, delayMillis = delay, easing = easeSmooth)
            )
        }
        launch {
            scale.animateTo(
                1f,
                spring(dampingRatio = 0.8f, stiffness = 600f)
            )
        }
        launch {
            offsetY.animateTo(
                0f,
                tween(350, delayMillis = delay, easing = FastOutSlowInEasing)
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                this.alpha = alpha.value
                scaleX = scale.value
                scaleY = scale.value
                translationY = offsetY.value
            }
    ) {
        content()
    }
}

/**
 * Telegram-style message bubble exit animation (for message deletion/swipe).
 */
@Composable
fun TelegramMessageExit(
    visible: Boolean,
    content: @Composable () -> Unit
) {
    val alpha = remember { Animatable(if (visible) 1f else 0f) }
    val scale = remember { Animatable(if (visible) 1f else 0.5f) }
    val offsetX = remember { Animatable(if (visible) 0f else 200f) }

    LaunchedEffect(visible) {
        if (!visible) {
            launch {
                alpha.animateTo(0f, tween(200, easing = easeSmooth))
            }
            launch {
                scale.animateTo(0.5f, spring(dampingRatio = 0.6f, stiffness = 800f))
            }
            launch {
                offsetX.animateTo(200f, tween(200, easing = easeSmooth))
            }
        } else {
            launch {
                alpha.animateTo(1f, tween(300, easing = easeSmooth))
            }
            launch {
                scale.animateTo(1f, spring(dampingRatio = 0.7f, stiffness = 900f))
            }
            launch {
                offsetX.animateTo(0f, tween(300, easing = easeSmooth))
            }
        }
    }

    AnimatedVisibility(
        visible = visible,
        modifier = Modifier
            .graphicsLayer {
                this.alpha = alpha.value
                scaleX = scale.value
                scaleY = scale.value
                translationX = offsetX.value
            }
    ) {
        content()
    }
}

/**
 * Telegram-style animated typing indicator with three bouncing dots.
 */
@Composable
fun TelegramTypingIndicator(
    color: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color(0xFF9D4EDD),
    size: Dp = 8.dp,
    spacing: Dp = 4.dp
) {
    val infiniteTransition = rememberInfiniteTransition(label = "typing")

    // Three dots with staggered animations
    val dot1 = infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = -6f,
        animationSpec = infiniteRepeatable(
            animation = tween(600, easing = EaseInOutCubic),
            repeatMode = RepeatMode.Reverse
        ),
        label = "typingDot1"
    )
    val dot2 = infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = -6f,
        animationSpec = infiniteRepeatable(
            animation = tween(600, delayMillis = 200, easing = EaseInOutCubic),
            repeatMode = RepeatMode.Reverse
        ),
        label = "typingDot2"
    )
    val dot3 = infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = -6f,
        animationSpec = infiniteRepeatable(
            animation = tween(600, delayMillis = 400, easing = EaseInOutCubic),
            repeatMode = RepeatMode.Reverse
        ),
        label = "typingDot3"
    )

    Row(
        modifier = Modifier
            .padding(vertical = 4.dp)
            .wrapContentSize(),
        horizontalArrangement = Arrangement.spacedBy(spacing),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(size)
                .graphicsLayer { translationY = dot1.value }
                .background(color, CircleShape)
        )
        Box(
            modifier = Modifier
                .size(size)
                .graphicsLayer { translationY = dot2.value }
                .background(color, CircleShape)
        )
        Box(
            modifier = Modifier
                .size(size)
                .graphicsLayer { translationY = dot3.value }
                .background(color, CircleShape)
        )
    }
}

/**
 * Telegram-style animated message status checkmarks.
 * Sends -> Delivered -> Read with spring animation.
 */
@Composable
fun TelegramStatusCheckmarks(
    status: String,
    color: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.White,
    size: Dp = 14.dp
) {
    val isRead = status == "READ"
    val isDelivered = status == "DELIVERED" || isRead

    // Checkmark draw animation
    val checkAlpha = animateFloatAsState(
        targetValue = if (isDelivered) 1f else 0f,
        animationSpec = tween(200, easing = easeSmooth),
        label = "statusCheckAlpha"
    )
    val checkScale = animateFloatAsState(
        targetValue = if (isDelivered) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 800f),
        label = "statusCheckScale"
    )
    val readAlpha = animateFloatAsState(
        targetValue = if (isRead) 1f else 0f,
        animationSpec = tween(200, easing = easeSmooth),
        label = "statusReadAlpha"
    )
    val readScale = animateFloatAsState(
        targetValue = if (isRead) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 800f),
        label = "statusReadScale"
    )

    Row(
        modifier = Modifier
            .padding(horizontal = 4.dp)
            .wrapContentSize(),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // First checkmark
        Box(
            modifier = Modifier
                .size(size)
                .graphicsLayer {
                    scaleX = checkScale.value
                    scaleY = checkScale.value
                }
                .alpha(checkAlpha.value)
                .background(if (isRead) Color(0xFF00FF88) else color, CircleShape)
            ,
            contentAlignment = Alignment.Center
        ) {
            androidx.compose.material3.Icon(
                imageVector = androidx.compose.material.icons.Icons.Default.Check,
                contentDescription = null,
                modifier = Modifier.size(size * 0.6f),
                tint = if (isRead) Color.Black else Color.White
            )
        }

        // Second checkmark (only when delivered/read)
        Box(
            modifier = Modifier
                .size(size)
                .graphicsLayer {
                    scaleX = readScale.value
                    scaleY = readScale.value
                }
                .alpha(readAlpha.value)
                .background(Color(0xFF00FF88), CircleShape)
            ,
            contentAlignment = Alignment.Center
        ) {
            androidx.compose.material3.Icon(
                imageVector = androidx.compose.material.icons.Icons.Default.Check,
                contentDescription = null,
                modifier = Modifier.size(size * 0.6f),
                tint = Color.Black
            )
        }
    }
}

/**
 * Telegram-style pull-to-refresh with spring animation.
 */
@Composable
fun TelegramPullToRefresh(
    refreshing: Boolean,
    onRefresh: () -> Unit,
    content: @Composable () -> Unit
) {
    val offset = remember { Animatable(0f) }
    val isPulling = remember { mutableStateOf(false) }
    val progress = remember { Animatable(0f) }

    LaunchedEffect(refreshing) {
        if (refreshing) {
            launch {
                offset.animateTo(-60f, springBouncy)
            }
            launch {
                progress.animateTo(1f, tween(800, easing = easeSmooth))
            }
        } else {
            launch {
                offset.animateTo(0f, springBouncy)
            }
            launch {
                progress.animateTo(0f, tween(400, easing = easeSmooth))
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { translationY = offset.value }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    isPulling.value = true
                    waitForUpOrCancellation()
                    isPulling.value = false
                }
            }
    ) {
        content()

        // Refresh indicator
        if (refreshing || isPulling.value) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 8.dp)
                    .graphicsLayer { scaleX = progress.value; scaleY = progress.value }
                    .alpha(progress.value)
            ) {
                RotatingAnimation(duration = 1000) { modifier ->
                    Box(
                        modifier = modifier.size(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        androidx.compose.material3.CircularProgressIndicator(
                            strokeWidth = 3.dp,
                            color = androidx.compose.ui.graphics.Color(0xFF00FF88)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Telegram-style header collapse animation with parallax.
 */
@Composable
fun TelegramHeaderCollapse(
    scrollOffset: Float,
    maxHeight: Dp = 80.dp,
    minHeight: Dp = 56.dp,
    content: @Composable () -> Unit
) {
    val progress = remember { Animatable(0f) }

    LaunchedEffect(scrollOffset) {
        val targetProgress = (scrollOffset / 100f).coerceIn(0f, 1f)
        launch {
            progress.animateTo(targetProgress, tween(200, easing = easeSmooth))
        }
    }

    val density = LocalDensity.current
    val currentHeight = with(density) {
        interpolate(maxHeight.toPx(), minHeight.toPx(), progress.value)
    }.dp

    Box(
        modifier = Modifier
            .height(currentHeight)
            .graphicsLayer {
                alpha = 1f - progress.value * 0.3f
            }
    ) {
        content()
    }
}

/**
 * Helper for linear interpolation between two values.
 */
private fun interpolate(start: Float, end: Float, fraction: Float): Float =
    start + (end - start) * fraction

/**
 * Telegram-style swipe-to-reveal action buttons.
 */
@Composable
fun TelegramSwipeActions(
    swipeOffset: Float,
    actions: List<@Composable () -> Unit>,
    containerModifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .zIndex(-1f)
            .graphicsLayer {
                translationX = -swipeOffset
            },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        actions.forEach { action ->
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .graphicsLayer {
                        scaleX = if (swipeOffset > 0) 1f else 0f
                        scaleY = if (swipeOffset > 0) 1f else 0f
                        alpha = if (swipeOffset > 0) 1f else 0f
                    }
            ) {
                action()
            }
        }
    }

    Box(
        modifier = containerModifier
            .graphicsLayer {
                translationX = swipeOffset
            }
    ) {
        content()
    }
}

/**
 * Telegram-style animated floating action button with spring press.
 */
@Composable
fun TelegramFab(
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
    color: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color(0xFF9D4EDD),
    size: Dp = 56.dp
) {
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.9f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 1000f),
        label = "telegramFabScale"
    )

    Box(
        modifier = Modifier
            .size(size)
            .background(color, CircleShape)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clickable(onClick = onClick)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    pressed = true
                    waitForUpOrCancellation()
                    pressed = false
                }
            }
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            icon()
        }
    }
}

/**
 * Telegram-style animated input bar expansion.
 */
@Composable
fun TelegramInputBar(
    isExpanded: Boolean,
    content: @Composable () -> Unit
) {
    val height = animateDpAsState(
        targetValue = if (isExpanded) 120.dp else 56.dp,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 800f),
        label = "inputBarHeight"
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(height.value)
            .animateContentSize(
                animationSpec = spring(dampingRatio = 0.7f, stiffness = 800f)
            )
    ) {
        content()
    }
}

/**
 * Staggered list item with item placement animation (Telegram-style list reordering).
 */
@Composable
fun TelegramListItem(
    key: Any,
    index: Int,
    staggerDelayMs: Int = 30,
    content: @Composable () -> Unit
) {
    val delay = index * staggerDelayMs
    val alpha = remember { Animatable(0f) }
    val offsetY = remember { Animatable(16f) }

    LaunchedEffect(key) {
        launch {
            alpha.animateTo(
                1f,
                tween(250, delayMillis = delay, easing = easeSmooth)
            )
        }
        launch {
            offsetY.animateTo(
                0f,
                tween(350, delayMillis = delay, easing = FastOutSlowInEasing)
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                this.alpha = alpha.value
                translationY = offsetY.value
            }
    ) {
        content()
    }
}

/**
 * Animated badge counter (for unread messages).
 */
@Composable
fun TelegramBadge(
    count: Int,
    color: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Red,
    size: Dp = 20.dp
) {
    val scale = animateFloatAsState(
        targetValue = if (count > 0) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 800f),
        label = "badgeScale"
    )

    if (count > 0) {
        Box(
            modifier = Modifier
                .size(size)
                .background(color, CircleShape)
                .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
                .padding(2.dp)
        ) {
            androidx.compose.material3.Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                    fontSize = 10.sp
                ),
                color = Color.White,
                modifier = Modifier
                    .wrapContentSize()
                    .align(Alignment.Center)
            )
        }
    }
}
