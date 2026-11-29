package com.freetime.app.ui.animations

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun FadeInAnimation(
    content: @Composable () -> Unit,
    duration: Int = 500
) {
    AnimatedVisibility(
        visible = true,
        enter = fadeIn(animationSpec = tween(duration))
    ) {
        content()
    }
}

@Composable
fun SlideInFromBottomAnimation(
    content: @Composable () -> Unit,
    duration: Int = 600
) {
    AnimatedVisibility(
        visible = true,
        enter = slideInVertically(
            initialOffsetY = { it },
            animationSpec = tween(
                durationMillis = duration,
                easing = EaseOut
            )
        ) + fadeIn(animationSpec = tween(duration))
    ) {
        content()
    }
}

fun Modifier.scaleOnPressEffect(
    scaleDown: Float = 0.92f,
    onPress: (() -> Unit)? = null
): Modifier = this.composed {
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (pressed) scaleDown else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 800f),
        label = "scaleOnPressEffect"
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }.pointerInput(Unit) {
        // track presses so the scale can kick in
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            pressed = true
            onPress?.invoke()
            waitForUpOrCancellation()
            pressed = false
        }
    }
}

@Composable
fun AnimatedButtonPress(
    isPressed: Boolean,
    duration: Int = 200,
    scaleStart: Float = 1f,
    scaleEnd: Float = 0.95f,
    content: @Composable () -> Unit
) {
    val scale = animateFloatAsState(
        targetValue = if (isPressed) scaleEnd else scaleStart,
        animationSpec = tween(duration, easing = EaseInOutCubic)
    )

    Box(
        modifier = Modifier.graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
        }
    ) {
        content()
    }
}

@Composable
fun RotatingAnimation(
    duration: Int = 1000,
    content: @Composable (Modifier) -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "rotation")
    val rotation = infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(duration, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "rotation"
    )

    content(Modifier.graphicsLayer { rotationZ = rotation.value })
}

@Composable
fun PulseAnimation(
    duration: Int = 1500,
    scaleStart: Float = 1f,
    scaleEnd: Float = 1.1f,
    content: @Composable (Modifier) -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val scale = infiniteTransition.animateFloat(
        initialValue = scaleStart,
        targetValue = scaleEnd,
        animationSpec = infiniteRepeatable(
            animation = tween(duration / 2, easing = EaseInOutCubic),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse"
    )

    content(Modifier.graphicsLayer { scaleX = scale.value; scaleY = scale.value })
}

@Composable
fun ShakeAnimation(
    duration: Int = 500,
    intensity: Float = 10f,
    content: @Composable (Modifier) -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "shake")
    val offsetX = infiniteTransition.animateFloat(
        initialValue = -intensity,
        targetValue = intensity,
        animationSpec = infiniteRepeatable(
            animation = tween(duration / 4, easing = EaseInOutCubic),
            repeatMode = RepeatMode.Reverse
        ),
        label = "shake"
    )

    content(Modifier.graphicsLayer { translationX = offsetX.value })
}

@Composable
fun ExpandableAnimation(
    isExpanded: Boolean,
    duration: Int = 400,
    content: @Composable () -> Unit
) {
    AnimatedVisibility(
        visible = isExpanded,
        enter = expandVertically(
            expandFrom = Alignment.Top,
            animationSpec = tween(duration, easing = EaseOut)
        ) + fadeIn(animationSpec = tween(duration)),
        exit = shrinkVertically(
            shrinkTowards = Alignment.Top,
            animationSpec = tween(duration, easing = EaseIn)
        ) + fadeOut(animationSpec = tween(duration))
    ) {
        content()
    }
}

@Composable
fun ColorTransitionAnimation(
    targetColor: androidx.compose.ui.graphics.Color,
    duration: Int = 500,
    label: String = "colorTransition"
): androidx.compose.ui.graphics.Color {
    return animateColorAsState(
        targetValue = targetColor,
        animationSpec = tween(duration, easing = EaseInOutCubic),
        label = label
    ).value
}

@Composable
fun SlideInAnimation(
    content: @Composable () -> Unit,
    duration: Int = 400,
    delay: Int = 0
) {
    AnimatedVisibility(
        visible = true,
        enter = slideInHorizontally(
            initialOffsetX = { -it },
            animationSpec = tween(
                durationMillis = duration,
                delayMillis = delay,
                easing = EaseOut
            )
        ) + fadeIn(animationSpec = tween(duration, delay))
    ) {
        content()
    }
}

@Composable
fun BounceAnimation(
    duration: Int = 600,
    content: @Composable (Modifier) -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "bounce")
    val offsetY = infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = -20f,
        animationSpec = infiniteRepeatable(
            animation = tween(duration / 2, easing = EaseInOutCubic),
            repeatMode = RepeatMode.Reverse
        ),
        label = "bounce"
    )

    content(Modifier.graphicsLayer { translationY = offsetY.value })
}

@Composable
fun StaggeredListItemAnimation(
    index: Int,
    staggerDelayMs: Int = 60,
    content: @Composable () -> Unit
) {
    val delay = index * staggerDelayMs
    AnimatedVisibility(
        visible = true,
        enter = slideInHorizontally(
            initialOffsetX = { it / 4 },
            animationSpec = tween(
                durationMillis = 400,
                delayMillis = delay,
                easing = EaseOutCubic
            )
        ) + fadeIn(animationSpec = tween(300, delayMillis = delay))
    ) {
        content()
    }
}

@Composable
fun StaggeredVerticalItemAnimation(
    index: Int,
    staggerDelayMs: Int = 50,
    content: @Composable () -> Unit
) {
    val delay = index * staggerDelayMs
    AnimatedVisibility(
        visible = true,
        enter = slideInVertically(
            initialOffsetY = { it },
            animationSpec = tween(
                durationMillis = 350,
                delayMillis = delay,
                easing = EaseOutCubic
            )
        ) + fadeIn(animationSpec = tween(250, delayMillis = delay))
    ) {
        content()
    }
}

@Composable
fun ScaleOnPressContent(
    isPressed: Boolean,
    scaleTarget: Float = 0.96f,
    content: @Composable () -> Unit
) {
    val scale by animateFloatAsState(
        targetValue = if (isPressed) scaleTarget else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 800f),
        label = "scaleOnPress"
    )
    Box(
        modifier = Modifier.graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
    ) {
        content()
    }
}

val fadeSlideIn: EnterTransition = slideInHorizontally(
    initialOffsetX = { it / 3 },
    animationSpec = tween(350, easing = EaseOutCubic)
) + fadeIn(animationSpec = tween(300))

val fadeSlideOut: ExitTransition = slideOutHorizontally(
    targetOffsetX = { -it / 4 },
    animationSpec = tween(250, easing = EaseInCubic)
) + fadeOut(animationSpec = tween(250))

val fadeSlideInFromBottom: EnterTransition = slideInVertically(
    initialOffsetY = { it },
    animationSpec = tween(350, easing = EaseOutCubic)
) + fadeIn(animationSpec = tween(300))

val fadeSlideOutToBottom: ExitTransition = slideOutVertically(
    targetOffsetY = { it },
    animationSpec = tween(250, easing = EaseInCubic)
) + fadeOut(animationSpec = tween(250))

/**
 * A list row that fades and slides into place when it first appears.
 *
 * Compose foundation 1.6 has no `animateItem`, so this drives a graphics layer
 * directly - the same approach the message list uses. Each row is offset by its
 * position so a freshly loaded list cascades instead of appearing in one jump.
 *
 * @param index position in the list, used to stagger the animation
 * @param visible when false the row stays hidden (used while it is being loaded)
 */
@Composable
fun StaggeredItem(
    index: Int,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    maxAnimated: Int = 12,
    durationMillis: Int = 220,
    slideDistance: Float = 18f,
    content: @Composable () -> Unit
) {
    val alpha = remember { Animatable(if (enabled) 1f else 0f) }
    val offsetY = remember { Animatable(if (enabled) 0f else slideDistance) }

    LaunchedEffect(enabled, index) {
        if (!enabled) return@LaunchedEffect
        // Rows past the limit skip the animation: staggering a very long list
        // would delay reading it for no visual gain.
        val delayMs = if (index < maxAnimated) (index * 22) else 0
        if (delayMs > 0) delay(delayMs.toLong())
        launch {
            alpha.animateTo(
                1f,
                tween(durationMillis, easing = FastOutSlowInEasing)
            )
        }
        launch {
            offsetY.animateTo(
                0f,
                tween(durationMillis, easing = FastOutSlowInEasing)
            )
        }
    }

    Box(
        modifier = modifier.graphicsLayer {
            this.alpha = alpha.value
            translationY = offsetY.value
        }
    ) {
        content()
    }
}

/**
 * Cross-fades between two states - used when a tab or a filter changes what is
 * on screen, so the swap reads as a transition rather than a redraw.
 */
@Composable
fun CrossFade(
    visible: Boolean,
    modifier: Modifier = Modifier,
    durationMillis: Int = 180,
    content: @Composable () -> Unit
) {
    val alpha = remember { Animatable(if (visible) 1f else 0f) }
    LaunchedEffect(visible) {
        alpha.animateTo(
            if (visible) 1f else 0f,
            tween(durationMillis, easing = LinearOutSlowInEasing)
        )
    }
    Box(modifier.graphicsLayer { this.alpha = alpha.value }) {
        content()
    }
}
