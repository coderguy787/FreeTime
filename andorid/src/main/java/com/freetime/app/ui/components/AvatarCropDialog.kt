package com.freetime.app.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import com.freetime.app.ui.components.telegram.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import com.freetime.app.ui.components.telegram.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Size of the square avatar that is uploaded after framing. */
private const val AVATAR_OUTPUT_SIZE = 512

/** Largest zoom, relative to the "image covers the circle" fit. */
private const val MAX_AVATAR_ZOOM = 5f

/** Decoded bitmaps are downscaled to this before framing, to save memory. */
private const val AVATAR_DECODE_LIMIT = 2048

/**
 * Frame a photo inside a circle before it is uploaded as a profile or group
 * picture - the WhatsApp/Discord behaviour.
 *
 * The user drags to move the photo and pinches (or uses the slider) to zoom.
 * [onCropped] receives a local file [Uri] holding the square result, already
 * rotated according to the photo's EXIF orientation and resized to 512 px, so
 * every client draws the same framing inside a circle.
 */
@Composable
fun AvatarCropDialog(
    imageUri: Uri,
    onDismiss: () -> Unit,
    onCropped: (Uri) -> Unit,
    title: String = "Position photo",
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var bitmap by remember(imageUri) { mutableStateOf<Bitmap?>(null) }
    var loadFailed by remember(imageUri) { mutableStateOf(false) }
    var saving by remember(imageUri) { mutableStateOf(false) }

    // Zoom relative to cover-fit (1 = photo exactly covers the circle).
    var zoom by remember(imageUri) { mutableStateOf(1f) }
    var offset by remember(imageUri) { mutableStateOf(Offset.Zero) }
    var viewportPx by remember { mutableStateOf(0) }

    LaunchedEffect(imageUri) {
        bitmap = withContext(Dispatchers.IO) { decodeAvatar(context, imageUri) }
        loadFailed = bitmap == null
    }

    fun baseScale(bmp: Bitmap, viewport: Int): Float =
        if (viewport <= 0) 1f
        else max(viewport / bmp.width.toFloat(), viewport / bmp.height.toFloat())

    fun clampOffset(value: Offset, zoomValue: Float): Offset {
        val bmp = bitmap ?: return Offset.Zero
        if (viewportPx <= 0) return Offset.Zero
        val k = baseScale(bmp, viewportPx) * zoomValue
        val maxX = max(0f, (bmp.width * k - viewportPx) / 2f)
        val maxY = max(0f, (bmp.height * k - viewportPx) / 2f)
        return Offset(
            value.x.coerceIn(-maxX, maxX),
            value.y.coerceIn(-maxY, maxY),
        )
    }

    Dialog(
        onDismissRequest = { if (!saving) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .clip(RoundedCornerShape(18.dp))
                .border(1.dp, CyberpunkTheme.PrimaryPurple, RoundedCornerShape(18.dp)),
            color = CyberpunkTheme.DarkGray,
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    title.uppercase(),
                    color = CyberpunkTheme.PrimaryPurple,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    fontSize = 15.sp,
                )
                Text(
                    "Drag to move the photo and pinch or use the slider to zoom. " +
                        "Everything inside the circle becomes your picture.",
                    color = CyberpunkTheme.LightGray,
                    fontSize = 12.sp,
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(CircleShape)
                        .background(Color.Black)
                        .onSizeChanged { viewportPx = it.width },
                    contentAlignment = Alignment.Center,
                ) {
                    val bmp = bitmap
                    if (bmp == null) {
                        if (loadFailed) {
                            Text("Could not open this image", color = CyberpunkTheme.GhostGray)
                        } else {
                            CircularProgressIndicator(color = CyberpunkTheme.PrimaryPurple)
                        }
                    } else {
                        val image = remember(bmp) { bmp.asImageBitmap() }
                        Canvas(
                            modifier = Modifier
                                .fillMaxSize()
                                .pointerInput(bmp) {
                                    detectTransformGestures { _, pan, gestureZoom, _ ->
                                        val nextZoom = (zoom * gestureZoom)
                                            .coerceIn(1f, MAX_AVATAR_ZOOM)
                                        zoom = nextZoom
                                        offset = clampOffset(offset + pan, nextZoom)
                                    }
                                },
                        ) {
                            val k = baseScale(bmp, size.width.toInt()) * zoom
                            val drawW = bmp.width * k
                            val drawH = bmp.height * k
                            drawImage(
                                image = image,
                                srcOffset = IntOffset.Zero,
                                srcSize = IntSize(bmp.width, bmp.height),
                                dstOffset = IntOffset(
                                    ((size.width - drawW) / 2f + offset.x).roundToInt(),
                                    ((size.height - drawH) / 2f + offset.y).roundToInt(),
                                ),
                                dstSize = IntSize(drawW.roundToInt(), drawH.roundToInt()),
                                filterQuality = FilterQuality.High,
                            )
                        }
                        // Ring drawn on top of the clipped preview so the
                        // circle edge is visible against light photos.
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .border(2.dp, CyberpunkTheme.PrimaryPurple, CircleShape)
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Zoom", color = CyberpunkTheme.LightGray, fontSize = 12.sp)
                    Spacer(Modifier.width(10.dp))
                    Slider(
                        value = zoom,
                        onValueChange = { value ->
                            zoom = value
                            offset = clampOffset(offset, value)
                        },
                        valueRange = 1f..MAX_AVATAR_ZOOM,
                        modifier = Modifier.weight(1f),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = {
                            zoom = 1f
                            offset = Offset.Zero
                        },
                        enabled = bitmap != null && !saving,
                    ) {
                        Text("Center", color = CyberpunkTheme.LightGray)
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss, enabled = !saving) {
                        Text("Cancel", color = CyberpunkTheme.LightGray)
                    }
                    Button(
                        onClick = {
                            val bmp = bitmap ?: return@Button
                            if (viewportPx <= 0) return@Button
                            saving = true
                            val snapshotZoom = zoom
                            val snapshotOffset = offset
                            val viewport = viewportPx
                            scope.launch {
                                val cropped = withContext(Dispatchers.IO) {
                                    cropToAvatarFile(
                                        context = context,
                                        bitmap = bmp,
                                        viewport = viewport,
                                        baseScale = baseScale(bmp, viewport),
                                        zoom = snapshotZoom,
                                        offset = snapshotOffset,
                                    )
                                }
                                saving = false
                                if (cropped == null) {
                                    loadFailed = true
                                } else {
                                    onCropped(cropped)
                                }
                            }
                        },
                        enabled = bitmap != null && !saving && viewportPx > 0,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CyberpunkTheme.PrimaryPurple,
                            contentColor = CyberpunkTheme.CyberBlack,
                        ),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        if (saving) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                color = CyberpunkTheme.CyberBlack,
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        Text("Use this", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

/**
 * Crop [bitmap] to the square shown inside the circular viewport and write it
 * to a JPEG in the app cache.
 *
 * Mirrors the drawing math in the dialog: the bitmap is scaled by
 * `baseScale * zoom` with its centre at the viewport centre plus [offset], so
 * the visible square maps back to `viewport / (baseScale * zoom)` source
 * pixels around that point.
 */
private fun cropToAvatarFile(
    context: Context,
    bitmap: Bitmap,
    viewport: Int,
    baseScale: Float,
    zoom: Float,
    offset: Offset,
): Uri? {
    val k = baseScale * zoom
    if (k <= 0f) return null
    val sourceSide = viewport / k
    val left = bitmap.width / 2f - sourceSide / 2f - offset.x / k
    val top = bitmap.height / 2f - sourceSide / 2f - offset.y / k

    val x = left.roundToInt().coerceIn(0, max(0, bitmap.width - 1))
    val y = top.roundToInt().coerceIn(0, max(0, bitmap.height - 1))
    val side = sourceSide.roundToInt().coerceIn(
        1,
        min(bitmap.width - x, bitmap.height - y).coerceAtLeast(1),
    )

    val square = Bitmap.createBitmap(bitmap, x, y, side, side)
    val output = Bitmap.createScaledBitmap(
        square,
        AVATAR_OUTPUT_SIZE,
        AVATAR_OUTPUT_SIZE,
        true,
    )
    if (output !== square) {
        square.recycle()
    }

    return try {
        val file = File(context.cacheDir, "avatar_crop_${System.currentTimeMillis()}.jpg")
        FileOutputStream(file).use { stream ->
            output.compress(Bitmap.CompressFormat.JPEG, 92, stream)
        }
        output.recycle()
        Uri.fromFile(file)
    } catch (_: Exception) {
        output.recycle()
        null
    }
}

/**
 * Decode a picked image, downscaled and rotated to match its EXIF orientation.
 *
 * [BitmapFactory] ignores EXIF, so a portrait phone photo would otherwise be
 * framed sideways after re-encoding (the original bytes kept the tag, a bitmap
 * does not).
 */
private fun decodeAvatar(context: Context, uri: Uri): Bitmap? {
    val resolver = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

    var sampleSize = 1
    while (max(bounds.outWidth, bounds.outHeight) / sampleSize > AVATAR_DECODE_LIMIT) {
        sampleSize *= 2
    }

    val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    var bitmap = resolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, options)
    } ?: return null

    val rotation = runCatching {
        resolver.openInputStream(uri)?.use { stream ->
            when (
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            ) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } ?: 0f
    }.getOrDefault(0f)

    if (rotation != 0f) {
        val matrix = Matrix().apply { postRotate(rotation) }
        val rotated = Bitmap.createBitmap(
            bitmap,
            0,
            0,
            bitmap.width,
            bitmap.height,
            matrix,
            true,
        )
        if (rotated !== bitmap) {
            bitmap.recycle()
            bitmap = rotated
        }
    }
    return bitmap
}
