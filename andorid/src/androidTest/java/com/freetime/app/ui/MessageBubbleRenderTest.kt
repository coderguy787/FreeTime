package com.freetime.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.freetime.app.ui.screens.Message
import com.freetime.app.ui.screens.components.MessageBubble
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Guards the sent-message rendering regression: own messages are drawn on the
 * near-black chat background with black text, so the coloured bubble behind
 * the text is the only thing that makes them readable. If that background is
 * dropped again the sent text becomes invisible and this test fails.
 */
@RunWith(AndroidJUnit4::class)
class MessageBubbleRenderTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val ownMessage = Message(
        id = "msg-test-1",
        content = "hello bubble",
        senderName = "coder",
        isSender = true,
        timestamp = "12:00",
        senderId = "user-001"
    )

    @Test
    fun ownMessageHasVisibleBubbleBehindText() {
        composeRule.setContent {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black)
                    .padding(8.dp)
            ) {
                MessageBubble(
                    message = ownMessage,
                    isLast = true,
                    currentUserId = "user-001",
                    isOwnSender = true,
                    recipientId = "peer-001",
                    recipientName = "peer",
                    showAvatar = false
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("hello bubble").assertExists()

        val pixels = composeRule.onRoot().captureToImage().toPixelMap()

        // Sender bubbles use CyberpunkTheme.CyberCyan (0xFF00FFFF).
        var bubblePixels = 0
        var minX = pixels.width
        var minY = pixels.height
        var maxX = -1
        var maxY = -1
        for (y in 0 until pixels.height) {
            for (x in 0 until pixels.width) {
                val c = pixels[x, y]
                if (c.red < 0.4f && c.green > 0.7f && c.blue > 0.7f) {
                    bubblePixels++
                    if (x < minX) minX = x
                    if (y < minY) minY = y
                    if (x > maxX) maxX = x
                    if (y > maxY) maxY = y
                }
            }
        }
        assertTrue(
            "expected a coloured bubble behind the sent message, found $bubblePixels px",
            bubblePixels > 1000
        )

        // The message text itself is drawn in black on top of the bubble.
        var darkTextPixels = 0
        for (y in minY..maxY) {
            for (x in minX..maxX) {
                val c = pixels[x, y]
                if (c.red < 0.25f && c.green < 0.25f && c.blue < 0.25f) darkTextPixels++
            }
        }
        assertTrue(
            "expected dark message text inside the bubble, found $darkTextPixels px",
            darkTextPixels > 100
        )
    }
}
