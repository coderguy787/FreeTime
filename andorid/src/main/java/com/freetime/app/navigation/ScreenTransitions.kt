package com.freetime.app.navigation

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import com.freetime.app.ui.theme.DisplaySettings

// Screen transition animations.
//
// Telegram-style push/pop: the incoming screen slides in with a soft fade and
// a tiny scale-up while the outgoing screen drifts only a fraction of the
// distance (parallax), so navigation feels layered rather than like a hard
// page swap. Durations follow the user's animation-speed setting.

private fun speedDuration(settings: DisplaySettings): Int {
    return (280 * settings.getAnimationSpeedMultiplier()).toInt().coerceAtLeast(80)
}

private val telegramEase = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
private val telegramExitEase = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)

fun telegramPushEnter(settings: DisplaySettings): EnterTransition {
    val duration = speedDuration(settings)
    return slideInHorizontally(
        animationSpec = tween(durationMillis = duration, easing = telegramEase),
        initialOffsetX = { it }
    ) + fadeIn(
        animationSpec = tween(durationMillis = (duration * 0.7f).toInt(), easing = LinearOutSlowInEasing)
    ) + scaleIn(
        animationSpec = tween(durationMillis = duration, easing = telegramEase),
        initialScale = 0.96f
    )
}

fun telegramPushExit(settings: DisplaySettings): ExitTransition {
    val duration = speedDuration(settings)
    // Parallax: the old screen only moves a little before it disappears.
    return slideOutHorizontally(
        animationSpec = tween(durationMillis = duration, easing = telegramExitEase),
        targetOffsetX = { -it / 5 }
    ) + fadeOut(
        animationSpec = tween(durationMillis = (duration * 0.8f).toInt(), easing = LinearOutSlowInEasing)
    ) + scaleOut(
        animationSpec = tween(durationMillis = duration, easing = telegramExitEase),
        targetScale = 0.98f
    )
}

fun telegramPopEnter(settings: DisplaySettings): EnterTransition {
    val duration = speedDuration(settings)
    return slideInHorizontally(
        animationSpec = tween(durationMillis = duration, easing = telegramEase),
        initialOffsetX = { -it / 4 }
    ) + fadeIn(
        animationSpec = tween(durationMillis = (duration * 0.8f).toInt(), easing = LinearOutSlowInEasing)
    ) + scaleIn(
        animationSpec = tween(durationMillis = duration, easing = telegramEase),
        initialScale = 0.98f
    )
}

fun telegramPopExit(settings: DisplaySettings): ExitTransition {
    val duration = speedDuration(settings)
    return slideOutHorizontally(
        animationSpec = tween(durationMillis = duration, easing = telegramEase),
        targetOffsetX = { it }
    ) + fadeOut(
        animationSpec = tween(durationMillis = (duration * 0.7f).toInt(), easing = LinearOutSlowInEasing)
    ) + scaleOut(
        animationSpec = tween(durationMillis = duration, easing = telegramEase),
        targetScale = 0.97f
    )
}
