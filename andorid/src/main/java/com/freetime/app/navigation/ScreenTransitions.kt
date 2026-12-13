package com.freetime.app.navigation

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import com.freetime.app.ui.theme.DisplaySettings

// Screen transition animations.
//
// Push and pop are a plain slide with a soft fade. The earlier version also
// scaled both screens, which makes Compose render every frame into an
// offscreen layer; on mid-range phones that was the main reason navigation
// stuttered. Translation and alpha are handled by the GPU and stay cheap.
// Durations still follow the user's animation-speed setting.

private fun speedDuration(settings: DisplaySettings): Int {
    return (200 * settings.getAnimationSpeedMultiplier()).toInt().coerceAtLeast(70)
}

private val ease = FastOutSlowInEasing

fun telegramPushEnter(settings: DisplaySettings): EnterTransition {
    val duration = speedDuration(settings)
    return slideInHorizontally(
        animationSpec = tween(durationMillis = duration, easing = ease),
        initialOffsetX = { it }
    ) + fadeIn(
        animationSpec = tween(durationMillis = (duration * 0.8f).toInt(), easing = ease)
    )
}

fun telegramPushExit(settings: DisplaySettings): ExitTransition {
    val duration = speedDuration(settings)
    // Parallax: the old screen only moves a little before it disappears.
    return slideOutHorizontally(
        animationSpec = tween(durationMillis = duration, easing = ease),
        targetOffsetX = { -it / 5 }
    ) + fadeOut(
        animationSpec = tween(durationMillis = (duration * 0.8f).toInt(), easing = ease)
    )
}

fun telegramPopEnter(settings: DisplaySettings): EnterTransition {
    val duration = speedDuration(settings)
    return slideInHorizontally(
        animationSpec = tween(durationMillis = duration, easing = ease),
        initialOffsetX = { -it / 4 }
    ) + fadeIn(
        animationSpec = tween(durationMillis = (duration * 0.8f).toInt(), easing = ease)
    )
}

fun telegramPopExit(settings: DisplaySettings): ExitTransition {
    val duration = speedDuration(settings)
    return slideOutHorizontally(
        animationSpec = tween(durationMillis = duration, easing = ease),
        targetOffsetX = { it }
    ) + fadeOut(
        animationSpec = tween(durationMillis = (duration * 0.8f).toInt(), easing = ease)
    )
}
