package com.freetime.app.ui.animations

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Indication
import androidx.compose.foundation.IndicationInstance
import com.freetime.app.ui.theme.LocalDisplaySettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ============================================================================
// Telegram-style motion primitives
//
// These are intentionally small and reusable so every screen can share the
// same "snappy but soft" feel: a quick spring on press, a gentle fade/slide
// when content appears, and a global press-scale indication for every plain
// clickable (cards, rows, icon buttons, text links) without touching each one.
// ============================================================================

/** Extra-fast spring used for taps and small controls. */
val telegramTapSpring = spring<Float>(dampingRatio = 0.55f, stiffness = 1300f)

/** Softer spring used when content settles into place. */
val telegramSettleSpring = spring<Float>(dampingRatio = 0.78f, stiffness = 650f)

/**
 * Global indication that keeps the normal Material ripple but also gently
 * scales the pressed component. Installed once in [com.freetime.app.ui.theme.FreeTimeTheme]
 * through LocalIndication, so plain `Modifier.clickable { }` rows, cards,
 * icon buttons and text links all get the Telegram-style press feedback.
 */
@Suppress("DEPRECATION")
class TelegramScaleIndication(
    private val delegate: Indication,
    private val scaleDown: Float = 0.965f
) : Indication {

    @Composable
    override fun rememberUpdatedInstance(interactionSource: InteractionSource): IndicationInstance {
        val delegateInstance = delegate.rememberUpdatedInstance(interactionSource)
        val pressed by interactionSource.collectIsPressedAsState()
        val scale = animateFloatAsState(
            targetValue = if (pressed) scaleDown else 1f,
            animationSpec = telegramTapSpring,
            label = "telegramGlobalPressScale"
        )

        return remember(delegateInstance) {
            object : IndicationInstance {
                override fun ContentDrawScope.drawIndication() {
                    // Scale around the centre, keeping the ripple in sync.
                    drawContext.canvas.save()
                    drawContext.transform.scale(scale.value, scale.value, center)
                    with(delegateInstance) { drawIndication() }
                    drawContext.canvas.restore()
                }
            }
        }
    }
}

/**
 * Telegram-style spring press feedback for Material surfaces and buttons.
 *
 * Material3's `Button`/`OutlinedButton`/`TextButton` draw their own ripple
 * instead of using LocalIndication, so this modifier is used explicitly on
 * those. It never consumes pointer input, so the click handler still fires.
 */
fun Modifier.telegramPress(
    enabled: Boolean = true,
    scaleDown: Float = 0.95f
): Modifier = composed {
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) scaleDown else 1f,
        animationSpec = telegramTapSpring,
        label = "telegramPressScale"
    )
    val alpha by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.9f else 1f,
        animationSpec = tween(120, easing = FastOutSlowInEasing),
        label = "telegramPressAlpha"
    )

    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
            this.alpha = alpha
        }
        .pointerInput(enabled) {
            if (!enabled) return@pointerInput
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                pressed = true
                try {
                    waitForUpOrCancellation()
                } finally {
                    pressed = false
                }
            }
        }
}

/**
 * Clickable + spring press feedback in one modifier. Use this for custom
 * rows that are not Material surfaces. A light haptic tick can be enabled
 * for high-importance actions.
 */
fun Modifier.telegramClickable(
    enabled: Boolean = true,
    onClickLabel: String? = null,
    role: Role? = null,
    haptic: Boolean = false,
    scaleDown: Float = 0.95f,
    onClick: () -> Unit
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) scaleDown else 1f,
        animationSpec = telegramTapSpring,
        label = "telegramClickableScale"
    )
    val haptics = LocalHapticFeedback.current

    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clickable(
            interactionSource = interactionSource,
            indication = LocalIndication.current,
            enabled = enabled,
            onClickLabel = onClickLabel,
            role = role
        ) {
            if (haptic) {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            }
            onClick()
        }
}

/**
 * Fade + slide + slight scale entrance for screen sections and list rows.
 * Honours the user's animation-speed setting.
 *
 * @param index used to stagger a list of items
 * @param staggerMs delay between items
 */
@Composable
fun Modifier.telegramReveal(
    index: Int = 0,
    staggerMs: Int = 32,
    offsetY: Float = 18f,
    durationMs: Int = 280
): Modifier {
    val settings = LocalDisplaySettings.current
    val multiplier = settings.getAnimationSpeedMultiplier()
    val alpha = remember { Animatable(0f) }
    val translationY = remember { Animatable(offsetY) }
    val scale = remember { Animatable(0.985f) }

    LaunchedEffect(Unit) {
        if (index > 0) {
            delay((index.coerceAtMost(12) * staggerMs).toLong())
        }
        launch {
            alpha.animateTo(
                1f,
                tween((durationMs * multiplier).toInt(), easing = FastOutSlowInEasing)
            )
        }
        launch {
            translationY.animateTo(0f, telegramSettleSpring)
        }
        launch {
            scale.animateTo(1f, telegramSettleSpring)
        }
    }

    return this.graphicsLayer {
        this.alpha = alpha.value
        this.translationY = translationY.value
        scaleX = scale.value
        scaleY = scale.value
    }
}

/**
 * A named alias that reads well at call sites which are not lists.
 */
@Composable
fun Modifier.telegramScreenEnter(): Modifier = telegramReveal(index = 0)

/** Small helper for spring-animated state changes used across screens. */
@Composable
fun telegramAnimatedFloat(target: () -> Float, label: String = "telegramFloat"): Float {
    val value by animateFloatAsState(
        targetValue = target(),
        animationSpec = telegramSettleSpring,
        label = label
    )
    return value
}
