package com.freetime.app.ui.composables

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Flip
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.freetime.app.api.FreeTimeApiService
import com.freetime.app.api.StickerPackImage
import com.freetime.app.data.local.SharedPreferencesHelper
import com.freetime.app.data.network.Sticker
import com.freetime.app.data.network.StickerPack
import com.freetime.app.ui.components.CyberpunkTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream
import kotlin.math.max
import kotlin.math.min

private const val MAX_MAKER_STICKERS = 32
private const val MAX_MAKER_STICKER_BYTES = 5 * 1024 * 1024
private val MAKER_IMAGE_EXTENSIONS = setOf("png", "webp", "jpg", "jpeg", "gif")

private val MakerPrimary = CyberpunkTheme.PrimaryPurple
private val MakerAccent = CyberpunkTheme.CyberCyan
private val MakerBackground = CyberpunkTheme.Black
private val MakerCard = CyberpunkTheme.CyberBlack
private val MakerText = CyberpunkTheme.LightGray
private val MakerMuted = CyberpunkTheme.GhostGray

private val MAKER_TEXT_CHARACTERS = listOf(
    "★", "☆", "♥", "♦", "♣", "♠", "✓", "✗", "➤", "✦", "✧", "✿",
    "❄", "☀", "☁", "⚡", "☕", "⭐", "❤", "™", "©"
)

private enum class CropShape { SQUARE, CIRCLE }

/** Normalised crop bounds inside the source image (0f..1f on both axes). */
private data class CropRect(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f
)

private data class CropPoint(val x: Float, val y: Float)

private data class ImagePlacement(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float
)

/** A bordered text layer drawn onto the final sticker. */
private data class StickerText(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val x: Float = 0.5f,
    val y: Float = 0.5f,
    val size: Int = 48,
    val color: Int = android.graphics.Color.WHITE,
    val outlineColor: Int = android.graphics.Color.BLACK,
    val outlineWidth: Int = 3
)

/** An editable image in the in-app sticker maker. */
private data class DraftSticker(
    val id: String = UUID.randomUUID().toString(),
    val sourceBytes: ByteArray,
    val sourceName: String,
    val sourceMime: String,
    val emoji: String = "",
    val keywords: String = "",
    val rotation: Int = 0,
    val flipHorizontal: Boolean = false,
    val cropRect: CropRect = CropRect(),
    val cropShape: CropShape = CropShape.SQUARE,
    val outputSize: Int = 256,
    val textLayers: List<StickerText> = emptyList(),
    /** Canvas-exported sticker bytes (PNG/WEBP) from the redesigned editor. */
    val editedBytes: ByteArray? = null,
    val editedMime: String? = null,
    val version: Int = 0
)

private fun makerMimeForName(name: String, declared: String?): String {
    val lower = declared?.lowercase(Locale.ROOT).orEmpty()
    if (lower.startsWith("image/")) return lower
    val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    return when (extension) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        else -> ""
    }
}

private fun makerDisplayName(context: android.content.Context, uri: Uri): String {
    val resolver = context.contentResolver
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0) {
                val value = cursor.getString(index)
                if (!value.isNullOrBlank()) return value
            }
        }
    }
    val extension = MimeTypeMap.getFileExtensionFromUrl(uri.toString()).ifBlank { "png" }
    return "sticker.$extension"
}

private fun makerImagePlacement(container: IntSize, source: Pair<Int, Int>): ImagePlacement {
    val width = container.width.toFloat().coerceAtLeast(1f)
    val height = container.height.toFloat().coerceAtLeast(1f)
    val scale = min(width / source.first, height / source.second)
    val drawnWidth = source.first * scale
    val drawnHeight = source.second * scale
    return ImagePlacement(
        left = (width - drawnWidth) / 2f,
        top = (height - drawnHeight) / 2f,
        width = drawnWidth,
        height = drawnHeight
    )
}

private fun clampedCrop(left: Float, top: Float, right: Float, bottom: Float, minSize: Float = 0.08f): CropRect {
    val l = left.coerceIn(0f, 1f - minSize)
    val t = top.coerceIn(0f, 1f - minSize)
    val r = right.coerceIn(l + minSize, 1f)
    val b = bottom.coerceIn(t + minSize, 1f)
    return CropRect(l, t, r, b)
}

private fun freeCrop(a: CropPoint, b: CropPoint): CropRect {
    return clampedCrop(min(a.x, b.x), min(a.y, b.y), max(a.x, b.x), max(a.y, b.y))
}

private fun centeredCrop(rect: CropRect, scale: Float): CropRect {
    val currentW = (rect.right - rect.left).coerceAtLeast(0.08f)
    val currentH = (rect.bottom - rect.top).coerceAtLeast(0.08f)
    val centerX = (rect.left + rect.right) / 2f
    val centerY = (rect.top + rect.bottom) / 2f
    val target = scale.coerceIn(0.08f, 1f)
    val factor = target / max(currentW, currentH)
    val w = (currentW * factor).coerceIn(0.08f, 1f)
    val h = (currentH * factor).coerceIn(0.08f, 1f)
    return clampedCrop(centerX - w / 2f, centerY - h / 2f, centerX + w / 2f, centerY + h / 2f)
}

private fun shiftedCrop(rect: CropRect, dx: Float, dy: Float): CropRect {
    val w = rect.right - rect.left
    val h = rect.bottom - rect.top
    val left = (rect.left + dx).coerceIn(0f, 1f - w)
    val top = (rect.top + dy).coerceIn(0f, 1f - h)
    return CropRect(left, top, left + w, top + h)
}

private fun drawMakerTextLayer(bitmap: Bitmap, layer: StickerText) {
    if (layer.text.isEmpty()) return
    val scale = bitmap.width / 256f
    val canvas = android.graphics.Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = layer.color
        textSize = (layer.size * scale).coerceAtLeast(8f)
        textAlign = Paint.Align.CENTER
        style = Paint.Style.FILL
    }
    val x = layer.x.coerceIn(0f, 1f) * bitmap.width
    val y = layer.y.coerceIn(0f, 1f) * bitmap.height - (paint.descent() + paint.ascent()) / 2f
    if (layer.outlineWidth > 0) {
        val outline = Paint(paint).apply {
            style = Paint.Style.STROKE
            color = layer.outlineColor
            strokeWidth = layer.outlineWidth * scale
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawText(layer.text, x, y, outline)
    }
    canvas.drawText(layer.text, x, y, paint)
}

private fun renderMakerBitmap(draft: DraftSticker): Bitmap? {
    val edited = draft.editedBytes
    if (edited != null) {
        val decoded = BitmapFactory.decodeByteArray(edited, 0, edited.size) ?: return null
        val size = draft.outputSize.coerceIn(64, 512)
        if (decoded.width == size && decoded.height == size) return decoded
        val scaled = Bitmap.createScaledBitmap(decoded, size, size, true)
        if (scaled != decoded) decoded.recycle()
        return scaled
    }

    var bitmap = BitmapFactory.decodeByteArray(draft.sourceBytes, 0, draft.sourceBytes.size) ?: return null
    if (draft.rotation != 0) {
        val matrix = Matrix().apply { postRotate(draft.rotation.toFloat()) }
        bitmap = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }
    if (draft.flipHorizontal) {
        val matrix = Matrix().apply {
            postScale(-1f, 1f)
            postTranslate(bitmap.width.toFloat(), 0f)
        }
        bitmap = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    val width = bitmap.width
    val height = bitmap.height
    val rect = draft.cropRect
    val left = (rect.left * width).toInt().coerceIn(0, width - 1)
    val top = (rect.top * height).toInt().coerceIn(0, height - 1)
    val right = ((rect.right * width).toInt()).coerceIn(left + 1, width)
    val bottom = ((rect.bottom * height).toInt()).coerceIn(top + 1, height)
    val cropped = Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
    if (cropped != bitmap) bitmap.recycle()
    bitmap = cropped

    val size = draft.outputSize.coerceIn(64, 512)
    val output = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(output)
    if (draft.cropShape == CropShape.CIRCLE) {
        val path = Path().apply { addCircle(size / 2f, size / 2f, size / 2f, Path.Direction.CW) }
        canvas.clipPath(path)
    }
    val scale = min(size.toFloat() / bitmap.width.toFloat(), size.toFloat() / bitmap.height.toFloat())
    val drawWidth = bitmap.width * scale
    val drawHeight = bitmap.height * scale
    val drawLeft = (size - drawWidth) / 2f
    val drawTop = (size - drawHeight) / 2f
    val dest = android.graphics.RectF(drawLeft, drawTop, drawLeft + drawWidth, drawTop + drawHeight)
    canvas.drawBitmap(bitmap, null, dest, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
    bitmap.recycle()
    bitmap = output
    for (layer in draft.textLayers) {
        drawMakerTextLayer(bitmap, layer)
    }
    return bitmap
}

private fun makerRenderedBytes(draft: DraftSticker): Pair<ByteArray, String> {
    val edited = draft.editedBytes
    if (edited != null) {
        return edited to (draft.editedMime ?: "image/webp")
    }
    if (draft.sourceMime == "image/gif") {
        // Keep GIF animation intact; crop/shape/text are for still images.
        return draft.sourceBytes to "image/gif"
    }
    val bitmap = renderMakerBitmap(draft) ?: return draft.sourceBytes to draft.sourceMime
    val stream = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
    bitmap.recycle()
    return stream.toByteArray() to "image/png"
}

/** Large crop editor used by the full-screen sticker maker. */
@Composable
private fun StickerCropEditor(
    modifier: Modifier,
    bitmap: Bitmap?,
    placement: ImagePlacement,
    crop: CropRect,
    textLayers: List<StickerText>,
    selectedTextId: String? = null,
    circle: Boolean,
    pointerModifier: Modifier,
    onSizeChanged: (IntSize) -> Unit
) {
    Box(
        modifier = modifier
            .background(MakerCard, RoundedCornerShape(20.dp))
            .border(1.dp, CyberpunkTheme.DarkGray, RoundedCornerShape(20.dp))
            .onSizeChanged(onSizeChanged)
            .then(pointerModifier),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = stringResource(com.freetime.app.R.string.prof_crop_source),
                modifier = Modifier.matchParentSize(),
                contentScale = ContentScale.Fit
            )
            Canvas(modifier = Modifier.matchParentSize()) {
                val stroke = Stroke(width = 3.dp.toPx())
                val shade = Color.Gray.copy(alpha = 0.62f)
                val imageRight = placement.left + placement.width
                val imageBottom = placement.top + placement.height
                fun box(
                    left: Float, top: Float, right: Float, bottom: Float,
                    color: Color, style: androidx.compose.ui.graphics.drawscope.DrawStyle? = null
                ) {
                    drawRect(
                        color = color,
                        topLeft = Offset(left, top),
                        size = Size(right - left, bottom - top),
                        style = style ?: androidx.compose.ui.graphics.drawscope.Fill
                    )
                }
                box(placement.left, placement.top, imageRight, crop.top, shade)
                box(placement.left, crop.bottom, imageRight, imageBottom, shade)
                box(placement.left, crop.top, crop.left, crop.bottom, shade)
                box(crop.right, crop.top, imageRight, crop.bottom, shade)
                val cropWidth = crop.right - crop.left
                val cropHeight = crop.bottom - crop.top
                if (textLayers.isNotEmpty() && cropWidth > 0f && cropHeight > 0f) {
                    drawIntoCanvas { canvas ->
                        val native = canvas.nativeCanvas
                        native.save()
                        if (circle) {
                            native.clipPath(
                                Path().apply {
                                    addOval(
                                        android.graphics.RectF(crop.left, crop.top, crop.right, crop.bottom),
                                        Path.Direction.CW
                                    )
                                }
                            )
                        } else {
                            native.clipRect(crop.left, crop.top, crop.right, crop.bottom)
                        }
                        val textScale = cropWidth / 256f
                        textLayers.forEach { layer ->
                            if (layer.text.isEmpty()) return@forEach
                            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                color = layer.color
                                textSize = (layer.size * textScale).coerceAtLeast(8f)
                                textAlign = Paint.Align.CENTER
                                style = Paint.Style.FILL
                            }
                            val textX = crop.left + layer.x.coerceIn(0f, 1f) * cropWidth
                            val textY = crop.top + layer.y.coerceIn(0f, 1f) * cropHeight -
                                (paint.descent() + paint.ascent()) / 2f
                            if (layer.outlineWidth > 0) {
                                val outline = Paint(paint).apply {
                                    style = Paint.Style.STROKE
                                    color = layer.outlineColor
                                    strokeWidth = layer.outlineWidth * textScale
                                    strokeJoin = Paint.Join.ROUND
                                    strokeCap = Paint.Cap.ROUND
                                }
                                native.drawText(layer.text, textX, textY, outline)
                            }
                            native.drawText(layer.text, textX, textY, paint)
                        }
                        native.restore()

                        val selectedLayer = textLayers.firstOrNull { it.id == selectedTextId }
                        if (selectedLayer != null && selectedLayer.text.isNotEmpty()) {
                            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                                textSize = (selectedLayer.size * textScale).coerceAtLeast(8f)
                                textAlign = android.graphics.Paint.Align.CENTER
                            }
                            val textW = paint.measureText(selectedLayer.text).coerceAtLeast(24f)
                            val textH = (paint.descent() - paint.ascent()).coerceAtLeast(24f)
                            val cx = crop.left + selectedLayer.x.coerceIn(0f, 1f) * cropWidth
                            val cy = crop.top + selectedLayer.y.coerceIn(0f, 1f) * cropHeight -
                                (paint.descent() + paint.ascent()) / 2f
                            val pad = 10f * textScale.coerceAtLeast(0.5f)
                            val rect = android.graphics.RectF(
                                cx - textW / 2f - pad, cy - textH / 2f - pad,
                                cx + textW / 2f + pad, cy + textH / 2f + pad
                            )
                            val border = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                                style = android.graphics.Paint.Style.STROKE
                                strokeWidth = 2.dp.toPx()
                                color = MakerAccent.toArgb()
                            }
                            native.drawRect(rect, border)
                            val handleR = 8.dp.toPx()
                            val handlePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                                style = android.graphics.Paint.Style.FILL
                                color = MakerAccent.toArgb()
                            }
                            native.drawCircle(rect.right, rect.bottom, handleR, handlePaint)
                            val handleBorder = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                                style = android.graphics.Paint.Style.STROKE
                                strokeWidth = 2.dp.toPx()
                                color = android.graphics.Color.WHITE
                            }
                            native.drawCircle(rect.right, rect.bottom, handleR, handleBorder)
                        }
                    }
                }
                if (circle) {
                    drawCircle(
                        color = MakerAccent,
                        center = Offset((crop.left + crop.right) / 2f, (crop.top + crop.bottom) / 2f),
                        radius = minOf(crop.right - crop.left, crop.bottom - crop.top) / 2f,
                        style = stroke
                    )
                } else {
                    box(crop.left, crop.top, crop.right, crop.bottom, MakerAccent, stroke)
                }
                val corners = listOf(
                    Offset(crop.left, crop.top), Offset(crop.right, crop.top),
                    Offset(crop.left, crop.bottom), Offset(crop.right, crop.bottom)
                )
                val edgeMids = listOf(
                    Offset((crop.left + crop.right) / 2f, crop.top),
                    Offset((crop.left + crop.right) / 2f, crop.bottom),
                    Offset(crop.left, (crop.top + crop.bottom) / 2f),
                    Offset(crop.right, (crop.top + crop.bottom) / 2f)
                )
                for (point in edgeMids) {
                    val handle = 10.dp.toPx()
                    box(
                        point.x - handle, point.y - handle,
                        point.x + handle, point.y + handle,
                        MakerCard
                    )
                    box(
                        point.x - handle / 2f, point.y - handle / 2f,
                        point.x + handle / 2f, point.y + handle / 2f,
                        MakerAccent.copy(alpha = 0.85f)
                    )
                }
                for (corner in corners) {
                    val handle = 14.dp.toPx()
                    box(
                        corner.x - handle, corner.y - handle,
                        corner.x + handle, corner.y + handle,
                        MakerCard
                    )
                    box(
                        corner.x - handle / 2f, corner.y - handle / 2f,
                        corner.x + handle / 2f, corner.y + handle / 2f,
                        MakerAccent
                    )
                }
            }
        } else {
            Text(
                stringResource(com.freetime.app.R.string.prof_crop_empty_hint),
                color = MakerMuted,
                fontSize = 15.sp,
                modifier = Modifier.padding(32.dp)
            )
        }
    }
}

private enum class MakerStep { PACKS, PACK, CROP }

/**
 * Sticker maker styled after the familiar pack-based sticker editors: a My
 * Packs home, a pack detail page with large sticker slots, and a dedicated
 * finger-driven crop screen. The same screen creates a new pack or edits one
 * the signed-in user already owns.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StickerMakerScreen(
    authToken: String,
    packId: String? = null,
    onNavigateBack: () -> Unit,
    onSaved: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val resolver = context.contentResolver
    val prefs = remember { SharedPreferencesHelper(context) }
    val currentUid = prefs.getUserId().orEmpty()
    val currentUsername = prefs.getUsername().orEmpty()

    var step by remember {
        mutableStateOf(if (packId.isNullOrBlank()) MakerStep.PACKS else MakerStep.PACK)
    }
    var activePackId by remember { mutableStateOf(packId?.takeIf { it.isNotBlank() }) }
    var returnToPacks by remember { mutableStateOf(false) }
    var ownedPacks by remember { mutableStateOf<List<StickerPack>>(emptyList()) }
    var loadingPacks by remember { mutableStateOf(false) }

    var drafts by remember { mutableStateOf<List<DraftSticker>>(emptyList()) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var packName by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<ImageBitmap?>(null) }
    var sourceBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var editorSize by remember { mutableStateOf(IntSize.Zero) }
    var textDraft by remember { mutableStateOf("") }
    var selectedTextId by remember { mutableStateOf<String?>(null) }
    var showSourceSheet by remember { mutableStateOf(false) }
    var showDetails by remember { mutableStateOf(true) }

    var existingPack by remember { mutableStateOf<StickerPack?>(null) }
    var removedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var loadingExisting by remember { mutableStateOf(packId != null) }

    val isEditMode = activePackId != null
    val existingStickers = existingPack?.stickers?.filterNot { it.id in removedIds } ?: emptyList()
    val totalCount = existingStickers.size + drafts.size
    val canAddMore = totalCount < MAX_MAKER_STICKERS

    val selected = drafts.firstOrNull { it.id == selectedId }
    val selectedText = selected?.textLayers?.firstOrNull { it.id == selectedTextId }
        ?: selected?.textLayers?.lastOrNull()
    val selectedIndex = drafts.indexOfFirst { it.id == selectedId }
    val canSave = !busy && !loadingExisting && when {
        isEditMode -> existingPack != null && (drafts.isNotEmpty() || removedIds.isNotEmpty())
        else -> packName.isNotBlank() && drafts.size >= 2
    }

    fun isOwnPack(pack: StickerPack): Boolean {
        if (!pack.isPersonal) return false
        if (currentUid.isBlank()) return false
        if (pack.ownerId.isNotBlank()) return pack.ownerId == currentUid
        if (currentUsername.isNotBlank() && pack.publisher == currentUsername) return true
        return pack.id.startsWith("personal_${currentUid}_")
    }

    fun updateSelected(bumpVersion: Boolean = true, transform: (DraftSticker) -> DraftSticker) {
        val id = selectedId ?: return
        drafts = drafts.map { draft ->
            if (draft.id == id) {
                val next = transform(draft)
                if (bumpVersion) next.copy(version = draft.version + 1) else next
            } else draft
        }
    }

    fun updateSelectedText(bumpVersion: Boolean = true, transform: (StickerText) -> StickerText) {
        val textId = selectedText?.id ?: return
        updateSelected(bumpVersion) { draft ->
            draft.copy(
                textLayers = draft.textLayers.map { layer ->
                    if (layer.id == textId) transform(layer).copy() else layer
                }
            )
        }
    }

    fun bumpSelectedPreview() {
        updateSelected(bumpVersion = true) { it }
    }

    fun addStickerText() {
        val value = textDraft.trim()
        if (value.isEmpty()) {
            error = context.getString(com.freetime.app.R.string.prof_sticker_type_text_first)
            showDetails = true
            return
        }
        val layer = StickerText(text = value)
        updateSelected { it.copy(textLayers = it.textLayers + layer) }
        selectedTextId = layer.id
        textDraft = ""
        error = null
    }

    fun startNewPack() {
        error = null
        activePackId = null
        existingPack = null
        removedIds = emptySet()
        drafts = emptyList()
        selectedId = null
        packName = ""
        description = ""
        loadingExisting = false
        returnToPacks = false
        step = MakerStep.PACK
    }

    fun openPack(pack: StickerPack) {
        error = null
        activePackId = pack.id
        existingPack = null
        removedIds = emptySet()
        drafts = emptyList()
        selectedId = null
        packName = pack.name
        description = pack.description
        loadingExisting = true
        returnToPacks = true
        step = MakerStep.PACK
    }

    fun openCrop(draftId: String) {
        if (busy) return
        selectedId = draftId
        selectedTextId = null
        showDetails = false
        step = MakerStep.CROP
    }

    fun closeCrop() {
        showDetails = false
        step = MakerStep.PACK
    }

    fun backFromPack() {
        if (returnToPacks) {
            step = MakerStep.PACKS
        } else {
            onNavigateBack()
        }
    }

    fun appendDrafts(newDrafts: List<DraftSticker>) {
        if (newDrafts.isEmpty()) return
        val room = MAX_MAKER_STICKERS - totalCount
        if (room <= 0) {
            error = context.getString(com.freetime.app.R.string.prof_sticker_pack_max, MAX_MAKER_STICKERS)
            return
        }
        val accepted = newDrafts.take(room)
        drafts = drafts + accepted
        selectedId = accepted.last().id
        if (newDrafts.size > accepted.size) error = context.getString(com.freetime.app.R.string.prof_sticker_pack_only_fit, MAX_MAKER_STICKERS)
    }

    fun addImages(uris: List<Uri>) {
        error = null
        showSourceSheet = false
        if (uris.isEmpty()) return
        val found = mutableListOf<DraftSticker>()
        for (uri in uris.take(MAX_MAKER_STICKERS)) {
            val name = makerDisplayName(context, uri)
            val mime = makerMimeForName(name, resolver.getType(uri))
            if (mime.isEmpty()) continue
            val bytes: ByteArray? = try {
                resolver.openInputStream(uri)?.use { it.readBytes() }
            } catch (_: Exception) {
                null
            }
            if (bytes == null || bytes.isEmpty()) continue
            if (bytes.size > MAX_MAKER_STICKER_BYTES) {
                error = context.getString(com.freetime.app.R.string.prof_sticker_file_too_large, name)
                continue
            }
            found.add(DraftSticker(sourceBytes = bytes, sourceName = name, sourceMime = mime))
        }
        if (found.isEmpty() && error == null) error = context.getString(com.freetime.app.R.string.prof_sticker_choose_formats)
        appendDrafts(found)
        if (found.size == 1) step = MakerStep.CROP
    }

    val imageLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris: List<Uri> -> addImages(uris) }

    val zipLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        showSourceSheet = false
        if (uri == null) return@rememberLauncherForActivityResult
        error = null
        try {
            val newDrafts = mutableListOf<DraftSticker>()
            resolver.openInputStream(uri)?.use { input ->
                ZipInputStream(input).use { zip ->
                    var entry = zip.nextEntry
                    while (entry != null && newDrafts.size < MAX_MAKER_STICKERS) {
                        if (!entry.isDirectory) {
                            val name = entry.name.substringAfterLast('/')
                            val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                            val mime = makerMimeForName(name, null)
                            if (extension in MAKER_IMAGE_EXTENSIONS && mime.isNotEmpty()) {
                                val bytes = zip.readBytes()
                                if (bytes.isNotEmpty() && bytes.size <= MAX_MAKER_STICKER_BYTES) {
                                    newDrafts.add(
                                        DraftSticker(sourceBytes = bytes, sourceName = name, sourceMime = mime)
                                    )
                                }
                            }
                        }
                        zip.closeEntry()
                        entry = zip.nextEntry
                    }
                }
            }
            if (newDrafts.isEmpty()) error = context.getString(com.freetime.app.R.string.prof_sticker_zip_empty)
            else appendDrafts(newDrafts)
        } catch (e: Exception) {
            error = context.getString(com.freetime.app.R.string.prof_sticker_zip_read_error, e.message ?: "")
        }
    }

    val folderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri: Uri? ->
        showSourceSheet = false
        if (treeUri == null) return@rememberLauncherForActivityResult
        error = null
        val found = mutableListOf<DraftSticker>()

        fun walk(folderUri: Uri, documentId: String, depth: Int) {
            if (depth > 3 || found.size >= MAX_MAKER_STICKERS) return
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(folderUri, documentId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            )
            val children = mutableListOf<Triple<String, String, String>>()
            resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getString(cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID))
                    val name = cursor.getString(cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME))
                    val mime = cursor.getString(cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE))
                    children.add(Triple(id, name, mime))
                }
            }
            children.sortBy { it.second.lowercase(Locale.ROOT) }
            for ((id, name, mime) in children) {
                if (found.size >= MAX_MAKER_STICKERS) break
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    walk(folderUri, id, depth + 1)
                    continue
                }
                val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                val imageMime = makerMimeForName(name, mime)
                if (extension !in MAKER_IMAGE_EXTENSIONS || imageMime.isEmpty()) continue
                val documentUri = DocumentsContract.buildDocumentUriUsingTree(folderUri, id)
                val bytes = resolver.openInputStream(documentUri)?.use { it.readBytes() } ?: continue
                if (bytes.isEmpty() || bytes.size > MAX_MAKER_STICKER_BYTES) continue
                found.add(DraftSticker(sourceBytes = bytes, sourceName = name, sourceMime = imageMime))
            }
        }

        try {
            walk(treeUri, DocumentsContract.getTreeDocumentId(treeUri), 0)
            if (found.isEmpty()) error = context.getString(com.freetime.app.R.string.prof_sticker_folder_empty)
            else appendDrafts(found)
        } catch (e: Exception) {
            error = context.getString(com.freetime.app.R.string.prof_sticker_folder_read_error, e.message ?: "")
        }
    }

    fun removeDraft(id: String) {
        drafts = drafts.filterNot { it.id == id }
        if (selectedId == id) {
            selectedId = drafts.firstOrNull()?.id
            selectedTextId = null
            if (step == MakerStep.CROP) {
                if (selectedId == null) step = MakerStep.PACK else showDetails = false
            }
        }
    }

    fun moveDraft(id: String, delta: Int) {
        val index = drafts.indexOfFirst { it.id == id }
        val target = index + delta
        if (index < 0 || target !in drafts.indices) return
        val mutable = drafts.toMutableList()
        val item = mutable.removeAt(index)
        mutable.add(target, item)
        drafts = mutable
    }

    fun removeExistingSticker(stickerId: String) {
        val targetPackId = activePackId ?: return
        if (busy) return
        error = null
        busy = true
        progress = context.getString(com.freetime.app.R.string.prof_sticker_removing)
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    FreeTimeApiService(context).deleteSticker(stickerId, authToken)
                }
                result.onSuccess {
                    removedIds = removedIds + stickerId
                    val refreshed = withContext(Dispatchers.IO) {
                        FreeTimeApiService(context).getStickerPack(targetPackId, authToken)
                    }
                    refreshed.onSuccess { existingPack = it }
                    Toast.makeText(context, context.getString(com.freetime.app.R.string.prof_sticker_removed), Toast.LENGTH_SHORT).show()
                }.onFailure { failure ->
                    error = failure.message ?: context.getString(com.freetime.app.R.string.prof_sticker_remove_failed)
                }
            } finally {
                busy = false
                progress = ""
            }
        }
    }

    fun preparedDrafts(): List<StickerPackImage> {
        val prepared = drafts.map { draft ->
            val (bytes, mime) = makerRenderedBytes(draft)
            StickerPackImage(
                data = bytes,
                fileName = "sticker_${draft.id.take(8)}.${if (mime == "image/gif") "gif" else "png"}",
                mimeType = mime,
                emoji = draft.emoji.trim(),
                keywords = draft.keywords.split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
            )
        }
        val tooLarge = prepared.firstOrNull { it.data.size > MAX_MAKER_STICKER_BYTES }
        if (tooLarge != null) {
            error = context.getString(com.freetime.app.R.string.prof_sticker_too_large_after_edit)
            return emptyList()
        }
        return prepared
    }

    fun save() {
        error = null
        if (busy) return
        if (authToken.isBlank()) {
            error = context.getString(com.freetime.app.R.string.prof_sticker_sign_in_save)
            return
        }
        if (isEditMode) {
            val targetPackId = activePackId ?: return
            scope.launch {
                busy = true
                var failed = false
                try {
                    if (drafts.isNotEmpty()) {
                        val prepared = preparedDrafts()
                        if (prepared.isEmpty()) {
                            failed = true
                        } else {
                            for ((index, image) in prepared.withIndex()) {
                                progress = context.getString(com.freetime.app.R.string.prof_sticker_adding_progress, index + 1, prepared.size)
                                val result = withContext(Dispatchers.IO) {
                                    FreeTimeApiService(context).uploadSticker(
                                        stickerData = image.data,
                                        fileName = image.fileName,
                                        mimeType = image.mimeType,
                                        token = authToken,
                                        packId = targetPackId,
                                        emoji = image.emoji,
                                        keywords = image.keywords.joinToString(",")
                                    )
                                }
                                if (result.isFailure) {
                                    error = result.exceptionOrNull()?.message
                                        ?: context.getString(com.freetime.app.R.string.prof_sticker_upload_failed_one, index + 1)
                                    failed = true
                                    break
                                }
                            }
                        }
                    }
                    if (failed) return@launch
                    progress = context.getString(com.freetime.app.R.string.prof_sticker_updating_pack)
                    withContext(Dispatchers.IO) {
                        FreeTimeApiService(context).getStickerPack(targetPackId, authToken)
                    }.onSuccess { loaded ->
                        existingPack = loaded
                        removedIds = emptySet()
                    }
                    Toast.makeText(context, context.getString(com.freetime.app.R.string.prof_pack_updated), Toast.LENGTH_SHORT).show()
                    onSaved(targetPackId)
                } catch (e: Exception) {
                    error = e.message ?: context.getString(com.freetime.app.R.string.prof_sticker_pack_save_failed)
                } finally {
                    busy = false
                    progress = ""
                }
            }
        } else {
            when {
                drafts.size < 2 -> error = context.getString(com.freetime.app.R.string.prof_sticker_add_at_least_two)
                packName.isBlank() -> error = context.getString(com.freetime.app.R.string.prof_sticker_give_name)
                else -> {
                    val prepared = preparedDrafts()
                    if (prepared.isEmpty()) return
                    scope.launch {
                        busy = true
                        progress = context.getString(com.freetime.app.R.string.prof_sticker_creating_pack)
                        try {
                            val result = withContext(Dispatchers.IO) {
                                FreeTimeApiService(context).uploadStickerPack(
                                    images = prepared,
                                    token = authToken,
                                    packName = packName.trim(),
                                    description = description.takeIf { it.isNotBlank() }
                                )
                            }
                            result.onSuccess { created ->
                                Toast.makeText(context, context.getString(com.freetime.app.R.string.prof_sticker_pack_created), Toast.LENGTH_SHORT).show()
                                onSaved(created.id)
                            }.onFailure { failure ->
                                error = failure.message ?: context.getString(com.freetime.app.R.string.prof_sticker_pack_create_failed)
                            }
                        } catch (e: Exception) {
                            error = e.message ?: context.getString(com.freetime.app.R.string.prof_sticker_pack_create_failed)
                        } finally {
                            busy = false
                            progress = ""
                        }
                    }
                }
            }
        }
    }

    BackHandler(enabled = step == MakerStep.CROP) { closeCrop() }
    BackHandler(enabled = step == MakerStep.PACK) { backFromPack() }

    LaunchedEffect(step, authToken) {
        if (step != MakerStep.PACKS) return@LaunchedEffect
        if (authToken.isBlank()) {
            error = context.getString(com.freetime.app.R.string.prof_sticker_sign_in_packs)
            return@LaunchedEffect
        }
        loadingPacks = true
        val result = withContext(Dispatchers.IO) {
            FreeTimeApiService(context).getStickerPacks(authToken)
        }
        result.onSuccess { packs ->
            ownedPacks = packs.filter(::isOwnPack)
        }.onFailure { failure ->
            error = failure.message ?: context.getString(com.freetime.app.R.string.prof_sticker_packs_load_failed)
        }
        loadingPacks = false
    }

    LaunchedEffect(activePackId, authToken) {
        val target = activePackId
        if (target == null || authToken.isBlank()) {
            loadingExisting = false
            return@LaunchedEffect
        }
        loadingExisting = true
        val result = withContext(Dispatchers.IO) {
            FreeTimeApiService(context).getStickerPack(target, authToken)
        }
        result.onSuccess { loaded ->
            existingPack = loaded
            packName = loaded.name
            description = loaded.description
            removedIds = emptySet()
        }.onFailure { failure ->
            error = failure.message ?: context.getString(com.freetime.app.R.string.prof_sticker_pack_load_failed)
        }
        loadingExisting = false
    }

    LaunchedEffect(selected?.id) {
        val bytes = selected?.sourceBytes
        sourceBitmap = withContext(Dispatchers.Default) {
            bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        }
    }

    LaunchedEffect(selected?.id, selected?.version) {
        val draft = selected
        preview = if (draft == null) null else withContext(Dispatchers.Default) {
            renderMakerBitmap(draft)?.asImageBitmap()
        }
    }

    val sourceSize = sourceBitmap?.let { it.width to it.height } ?: (1 to 1)
    val placement = makerImagePlacement(editorSize, sourceSize)
    val crop = selected?.cropRect ?: CropRect()

    val latestCrop = rememberUpdatedState(crop)
    val latestPlacement = rememberUpdatedState(placement)
    val latestTextLayers = rememberUpdatedState(selected?.textLayers.orEmpty())
    val latestSelectedTextId = rememberUpdatedState(selectedTextId)
    val pointerModifier = Modifier.pointerInput(selected?.id) {
        var dragMode = ""
        var dragCorner = -1
        var dragRect = CropRect()
        var dragStart = CropPoint(0f, 0f)
        val handleRadius = 28.dp.toPx()
        fun cropPx(activePlacement: ImagePlacement, activeCrop: CropRect): FloatArray {
            val left = activePlacement.left + activeCrop.left * activePlacement.width
            val top = activePlacement.top + activeCrop.top * activePlacement.height
            val right = activePlacement.left + activeCrop.right * activePlacement.width
            val bottom = activePlacement.top + activeCrop.bottom * activePlacement.height
            return floatArrayOf(left, top, right, bottom)
        }
        var dragEdge = -1
        var dragTextId: String? = null
        var dragTextOrigX = 0.5f
        var dragTextOrigY = 0.5f
        var dragTextOrigSize = 42
        fun textBounds(layer: StickerText, cp: FloatArray): android.graphics.RectF {
            val cl = cp[0]; val ct = cp[1]; val cr = cp[2]; val cb = cp[3]
            val cw = (cr - cl).coerceAtLeast(1f)
            val ch = (cb - ct).coerceAtLeast(1f)
            val textScale = cw / 256f
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                textSize = (layer.size * textScale).coerceAtLeast(8f)
                textAlign = android.graphics.Paint.Align.CENTER
            }
            val textW = paint.measureText(layer.text.ifEmpty { "Text" }).coerceAtLeast(24f)
            val textH = (paint.descent() - paint.ascent()).coerceAtLeast(24f)
            val cx = cl + layer.x.coerceIn(0f, 1f) * cw
            val cy = ct + layer.y.coerceIn(0f, 1f) * ch - (paint.descent() + paint.ascent()) / 2f
            val pad = 10f * textScale.coerceAtLeast(0.5f)
            return android.graphics.RectF(cx - textW / 2f - pad, cy - textH / 2f - pad, cx + textW / 2f + pad, cy + textH / 2f + pad)
        }
        detectDragGestures(
            onDragStart = { start ->
                val activePlacement = latestPlacement.value
                val activeCrop = latestCrop.value
                val cp = cropPx(activePlacement, activeCrop)
                val (left, top, right, bottom) = cp
                val textLayers = latestTextLayers.value
                val activeTextSelectedId = latestSelectedTextId.value
                val textHandleRadius = 24.dp.toPx()

                var hitTextId: String? = null
                var hitTextHandle = ""
                val selectedLayer = textLayers.firstOrNull { it.id == activeTextSelectedId }
                if (selectedLayer != null) {
                    val bounds = textBounds(selectedLayer, cp)
                    val handle = Offset(bounds.right, bounds.bottom)
                    if (kotlin.math.abs(start.x - handle.x) <= textHandleRadius &&
                        kotlin.math.abs(start.y - handle.y) <= textHandleRadius
                    ) {
                        hitTextId = selectedLayer.id
                        hitTextHandle = "resize"
                    }
                }
                if (hitTextId == null) {
                    for (layer in textLayers.asReversed()) {
                        val bounds = textBounds(layer, cp)
                        if (start.x in bounds.left..bounds.right && start.y in bounds.top..bounds.bottom) {
                            hitTextId = layer.id
                            hitTextHandle = "move"
                            break
                        }
                    }
                }

                val corners = listOf(
                    Offset(left, top), Offset(right, top),
                    Offset(left, bottom), Offset(right, bottom)
                )
                val corner = corners.indexOfFirst {
                    kotlin.math.abs(start.x - it.x) <= handleRadius &&
                        kotlin.math.abs(start.y - it.y) <= handleRadius
                }
                val nearEdge = when {
                    start.x in (left - handleRadius)..(right + handleRadius) &&
                        kotlin.math.abs(start.y - top) <= handleRadius -> 0
                    start.x in (left - handleRadius)..(right + handleRadius) &&
                        kotlin.math.abs(start.y - bottom) <= handleRadius -> 2
                    start.y in (top - handleRadius)..(bottom + handleRadius) &&
                        kotlin.math.abs(start.x - left) <= handleRadius -> 1
                    start.y in (top - handleRadius)..(bottom + handleRadius) &&
                        kotlin.math.abs(start.x - right) <= handleRadius -> 3
                    else -> -1
                }
                val insideCrop = start.x in left..right && start.y in top..bottom

                when {
                    hitTextId != null -> {
                        dragMode = if (hitTextHandle == "resize") "text-resize" else "text-move"
                        dragTextId = hitTextId
                        selectedTextId = hitTextId
                        val layer = textLayers.firstOrNull { it.id == hitTextId }
                        dragTextOrigX = layer?.x ?: 0.5f
                        dragTextOrigY = layer?.y ?: 0.5f
                        dragTextOrigSize = layer?.size ?: 42
                    }
                    corner >= 0 -> {
                        dragMode = "corner"; dragCorner = corner; dragEdge = -1
                    }
                    nearEdge >= 0 -> {
                        dragMode = "edge"; dragEdge = nearEdge; dragCorner = -1
                    }
                    insideCrop -> {
                        dragMode = "move"; dragCorner = -1; dragEdge = -1
                    }
                    else -> {
                        dragMode = "new"; dragCorner = -1; dragEdge = -1
                    }
                }
                dragRect = activeCrop
                dragStart = CropPoint(
                    ((start.x - activePlacement.left) / activePlacement.width).coerceIn(0f, 1f),
                    ((start.y - activePlacement.top) / activePlacement.height).coerceIn(0f, 1f)
                )
            },
            onDrag = { change, _ ->
                val activePlacement = latestPlacement.value
                val point = change.position
                val normalised = CropPoint(
                    ((point.x - activePlacement.left) / activePlacement.width).coerceIn(0f, 1f),
                    ((point.y - activePlacement.top) / activePlacement.height).coerceIn(0f, 1f)
                )
                val cp = cropPx(activePlacement, latestCrop.value)
                val cropWidthPx = (cp[2] - cp[0]).coerceAtLeast(1f)
                val cropHeightPx = (cp[3] - cp[1]).coerceAtLeast(1f)
                when (dragMode) {
                    "text-move" -> {
                        val id = dragTextId ?: return@detectDragGestures
                        val dx = (point.x - (activePlacement.left + dragStart.x * activePlacement.width)) / cropWidthPx
                        val dy = (point.y - (activePlacement.top + dragStart.y * activePlacement.height)) / cropHeightPx
                        updateSelected(bumpVersion = false) { draft ->
                            draft.copy(textLayers = draft.textLayers.map { layer ->
                                if (layer.id == id) layer.copy(
                                    x = (dragTextOrigX + dx).coerceIn(0f, 1f),
                                    y = (dragTextOrigY + dy).coerceIn(0f, 1f)
                                ) else layer
                            })
                        }
                    }
                    "text-resize" -> {
                        val id = dragTextId ?: return@detectDragGestures
                        val startPxY = activePlacement.top + dragStart.y * activePlacement.height
                        val deltaY = point.y - startPxY
                        val scaleFactor = 1f + (deltaY / 220f)
                        val newSize = (dragTextOrigSize * scaleFactor).toInt().coerceIn(12, 140)
                        updateSelected(bumpVersion = false) { draft ->
                            draft.copy(textLayers = draft.textLayers.map { layer ->
                                if (layer.id == id) layer.copy(size = newSize) else layer
                            })
                        }
                    }
                    "new" -> updateSelected(bumpVersion = false) {
                        it.copy(cropRect = freeCrop(dragStart, normalised))
                    }
                    "move" -> updateSelected(bumpVersion = false) {
                        it.copy(
                            cropRect = shiftedCrop(
                                dragRect,
                                normalised.x - dragStart.x,
                                normalised.y - dragStart.y
                            )
                        )
                    }
                    "corner" -> {
                        val next = when (dragCorner) {
                            0 -> clampedCrop(normalised.x, normalised.y, dragRect.right, dragRect.bottom)
                            1 -> clampedCrop(dragRect.left, normalised.y, normalised.x, dragRect.bottom)
                            2 -> clampedCrop(normalised.x, dragRect.top, dragRect.right, normalised.y)
                            else -> clampedCrop(dragRect.left, dragRect.top, normalised.x, normalised.y)
                        }
                        updateSelected(bumpVersion = false) { it.copy(cropRect = next) }
                    }
                    "edge" -> {
                        val next = when (dragEdge) {
                            0 -> clampedCrop(dragRect.left, normalised.y, dragRect.right, dragRect.bottom)
                            2 -> clampedCrop(dragRect.left, dragRect.top, dragRect.right, normalised.y)
                            1 -> clampedCrop(normalised.x, dragRect.top, dragRect.right, dragRect.bottom)
                            else -> clampedCrop(dragRect.left, dragRect.top, normalised.x, dragRect.bottom)
                        }
                        updateSelected(bumpVersion = false) { it.copy(cropRect = next) }
                    }
                }
            },
            onDragEnd = {
                if (dragMode.isNotEmpty()) bumpSelectedPreview()
                dragMode = ""
            },
            onDragCancel = {
                if (dragMode.isNotEmpty()) bumpSelectedPreview()
                dragMode = ""
            }
        )
    }

    @Composable
    fun MakerButton(
        text: String,
        onClick: () -> Unit,
        modifier: Modifier = Modifier,
        enabled: Boolean = true,
        containerColor: Color = MakerPrimary
    ) {
        Button(
            onClick = onClick,
            enabled = enabled,
            modifier = modifier.heightIn(min = 52.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = containerColor,
                contentColor = CyberpunkTheme.LightGray,
                disabledContainerColor = CyberpunkTheme.DarkGray,
                disabledContentColor = CyberpunkTheme.LightGray
            )
        ) { Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold) }
    }

    @Composable
    fun MakerSourceRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .background(MakerPrimary.copy(alpha = 0.12f), RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center
            ) { Icon(icon, contentDescription = null, tint = MakerPrimary, modifier = Modifier.size(24.dp)) }
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, color = MakerText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(subtitle, color = MakerMuted, fontSize = 12.sp)
            }
            Icon(
                Icons.Filled.Crop,
                contentDescription = null,
                tint = CyberpunkTheme.GhostGray,
                modifier = Modifier.size(18.dp)
            )
        }
    }

    @Composable
    fun PackHome() {
        val untitledPack = stringResource(com.freetime.app.R.string.prof_sticker_untitled_pack)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MakerBackground)
                .padding(16.dp)
        ) {
            Card(
                onClick = { if (!busy) startNewPack() },
                modifier = Modifier.fillMaxWidth().height(156.dp),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MakerPrimary)
            ) {
                Row(
                    modifier = Modifier.fillMaxSize().padding(22.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(76.dp)
                            .background(CyberpunkTheme.LightGray.copy(alpha = 0.18f), RoundedCornerShape(24.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, tint = CyberpunkTheme.LightGray, modifier = Modifier.size(40.dp))
                    }
                    Spacer(Modifier.width(18.dp))
                    Column {
                        Text(stringResource(com.freetime.app.R.string.prof_sticker_create_new_pack), color = CyberpunkTheme.LightGray, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(6.dp))
                        Text(stringResource(com.freetime.app.R.string.prof_sticker_create_subtitle), color = CyberpunkTheme.LightGray.copy(alpha = 0.9f), fontSize = 13.sp)
                        Spacer(Modifier.height(14.dp))
                        Text(stringResource(com.freetime.app.R.string.prof_sticker_get_started), color = MakerAccent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            Spacer(Modifier.height(22.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(com.freetime.app.R.string.prof_sticker_my_packs), color = MakerText, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(8.dp))
                Text("${ownedPacks.size}", color = MakerMuted, fontSize = 13.sp)
            }
            Spacer(Modifier.height(10.dp))

            error?.let { message ->
                Text(message, color = CyberpunkTheme.ErrorRed, fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
            }

            when {
                loadingPacks -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = MakerPrimary)
                }
                ownedPacks.isEmpty() -> Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MakerCard)
                ) {
                    Column(
                        modifier = Modifier.padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(Icons.Filled.PhotoLibrary, contentDescription = null, tint = MakerPrimary, modifier = Modifier.size(38.dp))
                        Spacer(Modifier.height(10.dp))
                        Text(stringResource(com.freetime.app.R.string.prof_sticker_no_packs), color = MakerText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            stringResource(com.freetime.app.R.string.prof_sticker_no_packs_hint),
                            color = MakerMuted,
                            fontSize = 13.sp
                        )
                    }
                }
                else -> LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(ownedPacks, key = { it.id }) { pack ->
                        Card(
                            onClick = { if (!busy) openPack(pack) },
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(containerColor = MakerCard)
                        ) {
                            Column {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(104.dp)
                                        .background(CyberpunkTheme.DarkGray),
                                    contentAlignment = Alignment.Center
                                ) {
                                    val cover = pack.stickers.firstOrNull()
                                    if (cover != null) {
                                        StickerThumbnail(
                                            sticker = cover,
                                            authToken = authToken,
                                            modifier = Modifier,
                                            size = 88.dp
                                        )
                                    } else {
                                        Icon(Icons.Filled.PhotoLibrary, contentDescription = null, tint = MakerPrimary, modifier = Modifier.size(34.dp))
                                    }
                                }
                                Column(Modifier.padding(12.dp)) {
                                    Text(
                                        pack.name.ifBlank { untitledPack },
                                        color = MakerText,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(Modifier.height(3.dp))
                                    Text(
                                        stringResource(com.freetime.app.R.string.prof_sticker_count_label, pack.stickers.size),
                                        color = MakerMuted,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    fun DraftThumb(draft: DraftSticker, size: androidx.compose.ui.unit.Dp) {
        val thumb by remember(draft.id, draft.version) {
            mutableStateOf(renderMakerBitmap(draft)?.asImageBitmap())
        }
        Box(modifier = Modifier.size(size), contentAlignment = Alignment.Center) {
            if (thumb != null) {
                Image(
                    bitmap = thumb!!,
                    contentDescription = draft.sourceName,
                    modifier = Modifier.size(size),
                    contentScale = ContentScale.Fit
                )
            } else {
                Text("GIF", color = MakerPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }
    }

    @Composable
    fun PackDetail() {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MakerBackground)
                .windowInsetsPadding(WindowInsets.ime)
        ) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MakerCard)
            ) {
                Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(78.dp)
                            .background(CyberpunkTheme.DarkGray, RoundedCornerShape(20.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        val coverDraft = drafts.firstOrNull()
                        val coverExisting = existingStickers.firstOrNull()
                        when {
                            coverDraft != null -> DraftThumb(coverDraft, 70.dp)
                            coverExisting != null -> StickerThumbnail(coverExisting, authToken, Modifier, 70.dp)
                            else -> Icon(Icons.Filled.PhotoLibrary, contentDescription = null, tint = MakerPrimary, modifier = Modifier.size(34.dp))
                        }
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        OutlinedTextField(
                            value = packName,
                            onValueChange = { packName = it.take(40) },
                            label = { Text(stringResource(com.freetime.app.R.string.prof_sticker_pack_name_label)) },
                            singleLine = true,
                            enabled = !busy && !isEditMode,
                            readOnly = isEditMode,
                            textStyle = TextStyle(fontSize = 16.sp, color = MakerText, fontWeight = FontWeight.SemiBold),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = description,
                            onValueChange = { description = it.take(80) },
                            label = { Text(stringResource(com.freetime.app.R.string.prof_sticker_description_label)) },
                            singleLine = true,
                            enabled = !busy,
                            textStyle = TextStyle(fontSize = 13.sp, color = MakerText),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(com.freetime.app.R.string.prof_sticker_count_total, totalCount, MAX_MAKER_STICKERS),
                    color = MakerText,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = { showSourceSheet = true },
                    enabled = !busy && canAddMore
                ) { Text(stringResource(com.freetime.app.R.string.prof_add_more), color = MakerPrimary, fontSize = 14.sp) }
            }

            if (loadingExisting) {
                Row(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(color = MakerPrimary, modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(com.freetime.app.R.string.prof_sticker_loading_pack), color = MakerMuted, fontSize = 12.sp)
                }
            }

            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                val existingCount = existingStickers.size
                val draftCount = drafts.size
                items(existingCount + draftCount + if (canAddMore) 1 else 0) { index ->
                    when {
                        index < existingCount -> {
                            val sticker = existingStickers[index]
                            Box(
                                modifier = Modifier
                                    .aspectRatio(1f)
                                    .background(MakerCard, RoundedCornerShape(18.dp))
                                    .border(1.dp, CyberpunkTheme.DarkGray, RoundedCornerShape(18.dp))
                            ) {
                                StickerThumbnail(sticker, authToken, Modifier.padding(8.dp), 80.dp)
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(6.dp)
                                        .size(30.dp)
                                        .background(MakerCard, RoundedCornerShape(50)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    IconButton(
                                        onClick = { removeExistingSticker(sticker.id) },
                                        enabled = !busy,
                                        modifier = Modifier.size(30.dp)
                                    ) {
                                        Icon(Icons.Filled.Delete, contentDescription = stringResource(com.freetime.app.R.string.prof_sticker_remove_sticker_cd), tint = CyberpunkTheme.ErrorRed, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                        index < existingCount + draftCount -> {
                            val draft = drafts[index - existingCount]
                            Box(
                                modifier = Modifier
                                    .aspectRatio(1f)
                                    .clickable { openCrop(draft.id) }
                                    .background(MakerCard, RoundedCornerShape(18.dp))
                                    .border(1.dp, MakerPrimary, RoundedCornerShape(18.dp))
                            ) {
                                DraftThumb(draft, 80.dp)
                                Row(
                                    modifier = Modifier.align(Alignment.BottomCenter).padding(4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    IconButton(
                                        onClick = { moveDraft(draft.id, -1) },
                                        enabled = !busy,
                                        modifier = Modifier.size(28.dp)
                                    ) { Text("↑", color = MakerMuted, fontSize = 14.sp) }
                                    IconButton(
                                        onClick = { openCrop(draft.id) },
                                        enabled = !busy,
                                        modifier = Modifier.size(28.dp)
                                    ) { Icon(Icons.Filled.Crop, contentDescription = stringResource(com.freetime.app.R.string.prof_edit_crop), tint = MakerPrimary, modifier = Modifier.size(15.dp)) }
                                    IconButton(
                                        onClick = { removeDraft(draft.id) },
                                        enabled = !busy,
                                        modifier = Modifier.size(28.dp)
                                    ) { Icon(Icons.Filled.Delete, contentDescription = stringResource(com.freetime.app.R.string.prof_remove_draft), tint = CyberpunkTheme.ErrorRed, modifier = Modifier.size(15.dp)) }
                                }
                            }
                        }
                        else -> {
                            Box(
                                modifier = Modifier
                                    .aspectRatio(1f)
                                    .clickable(enabled = !busy) { showSourceSheet = true }
                                    .drawBehind {
                                        drawRoundRect(
                                            color = MakerPrimary,
                                            cornerRadius = CornerRadius(18.dp.toPx()),
                                            style = Stroke(
                                                width = 2.dp.toPx(),
                                                pathEffect = PathEffect.dashPathEffect(
                                                    floatArrayOf(10.dp.toPx(), 8.dp.toPx()),
                                                    0f
                                                )
                                            )
                                        )
                                    }
                                    .background(CyberpunkTheme.DarkGray, RoundedCornerShape(18.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(Icons.Filled.Add, contentDescription = stringResource(com.freetime.app.R.string.prof_add_sticker_cd), tint = MakerPrimary, modifier = Modifier.size(34.dp))
                                    Text(stringResource(com.freetime.app.R.string.prof_add), color = MakerPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
            }

            Surface(color = MakerCard, shadowElevation = 8.dp) {
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                    if (progress.isNotBlank()) {
                        Text(progress, color = MakerPrimary, fontSize = 12.sp)
                        Spacer(Modifier.height(4.dp))
                    }
                    error?.let { message ->
                        Text(message, color = CyberpunkTheme.ErrorRed, fontSize = 12.sp)
                        Spacer(Modifier.height(4.dp))
                    }
                    MakerButton(
                        text = if (busy) stringResource(com.freetime.app.R.string.prof_please_wait) else if (isEditMode) stringResource(com.freetime.app.R.string.prof_save_changes) else stringResource(com.freetime.app.R.string.prof_publish_pack),
                        onClick = { save() },
                        enabled = canSave,
                        modifier = Modifier.fillMaxWidth(),
                        containerColor = MakerAccent
                    )
                }
            }
        }
    }

    @Composable
    fun StickerTextOverlay(
        initialText: String,
        initialColor: Int,
        initialMode: StickerCanvasView.TextStyleMode,
        colors: List<Int>,
        onDismiss: () -> Unit,
        onDone: (String, Int, StickerCanvasView.TextStyleMode) -> Unit
    ) {
        var text by remember { mutableStateOf(initialText) }
        var selectedColor by remember { mutableStateOf(initialColor) }
        var mode by remember { mutableStateOf(initialMode) }
        val focusRequester = remember { androidx.compose.ui.focus.FocusRequester() }

        LaunchedEffect(Unit) {
            kotlinx.coroutines.delay(100)
            try { focusRequester.requestFocus() } catch (_: Exception) {}
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0x80000000))
                .clickable(onClick = onDismiss)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.ime)
                    .clickable(
                        interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                        indication = null
                    ) {},
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                // Top bar: style toggle + Done
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = {
                            mode = when (mode) {
                                StickerCanvasView.TextStyleMode.OUTLINE -> StickerCanvasView.TextStyleMode.SOLID_PILL
                                StickerCanvasView.TextStyleMode.SOLID_PILL -> StickerCanvasView.TextStyleMode.TRANSLUCENT_PILL
                                StickerCanvasView.TextStyleMode.TRANSLUCENT_PILL -> StickerCanvasView.TextStyleMode.OUTLINE
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = MakerCard, contentColor = MakerText)
                    ) {
                        Text("A", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            when (mode) {
                                StickerCanvasView.TextStyleMode.OUTLINE -> stringResource(com.freetime.app.R.string.prof_text_style_outline)
                                StickerCanvasView.TextStyleMode.SOLID_PILL -> stringResource(com.freetime.app.R.string.prof_text_style_solid)
                                StickerCanvasView.TextStyleMode.TRANSLUCENT_PILL -> stringResource(com.freetime.app.R.string.prof_text_style_translucent)
                            },
                            fontSize = 12.sp
                        )
                    }
                    Button(
                        onClick = { if (text.isNotBlank()) onDone(text, selectedColor, mode) else onDismiss() },
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = MakerPrimary)
                    ) { Text(stringResource(com.freetime.app.R.string.prof_done), fontWeight = FontWeight.Bold) }
                }

                // Centered text input with live preview
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    val previewBg = when (mode) {
                        StickerCanvasView.TextStyleMode.OUTLINE -> Color.Transparent
                        StickerCanvasView.TextStyleMode.SOLID_PILL -> Color(selectedColor)
                        StickerCanvasView.TextStyleMode.TRANSLUCENT_PILL -> Color(selectedColor).copy(alpha = 0.63f)
                    }
                    val previewTextColor = when (mode) {
                        StickerCanvasView.TextStyleMode.OUTLINE -> Color(selectedColor)
                        else -> {
                            val r = android.graphics.Color.red(selectedColor)
                            val g = android.graphics.Color.green(selectedColor)
                            val b = android.graphics.Color.blue(selectedColor)
                            val lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
                            if (lum > 0.55) Color.Black else Color.White
                        }
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier = Modifier
                                .background(previewBg, RoundedCornerShape(16.dp))
                                .padding(horizontal = 18.dp, vertical = 10.dp)
                        ) {
                            androidx.compose.foundation.text.BasicTextField(
                                value = text,
                                onValueChange = { text = it },
                                textStyle = TextStyle(
                                    color = previewTextColor,
                                    fontSize = 34.sp,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                ),
                                cursorBrush = androidx.compose.ui.graphics.SolidColor(MakerAccent),
                                modifier = Modifier
                                    .widthIn(min = 80.dp, max = 320.dp)
                                    .focusRequester(focusRequester),
                                decorationBox = { inner ->
                                    if (text.isEmpty()) {
                                        Text(
                                            stringResource(com.freetime.app.R.string.prof_sticker_type_text),
                                            color = previewTextColor.copy(alpha = 0.6f),
                                            fontSize = 34.sp,
                                            fontWeight = FontWeight.Bold,
                                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                        )
                                    }
                                    inner()
                                }
                            )
                        }
                    }
                }

                // Color picker row above keyboard
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(horizontal = 4.dp)
                ) {
                    items(colors.size) { i ->
                        val c = colors[i]
                        val isSelected = c == selectedColor
                        Box(
                            modifier = Modifier
                                .size(if (isSelected) 38.dp else 32.dp)
                                .background(Color(c), RoundedCornerShape(50))
                                .border(
                                    width = if (isSelected) 3.dp else 1.dp,
                                    color = if (isSelected) Color.White else Color(0x66FFFFFF),
                                    shape = RoundedCornerShape(50)
                                )
                                .clickable { selectedColor = c }
                        )
                    }
                }
            }
        }
    }

    @Composable
    fun CropScreen() {
        val draft = selected ?: return
        val canvasRef = remember { mutableStateOf<StickerCanvasView?>(null) }
        var showTextOverlay by remember { mutableStateOf(false) }
        var overlayInitialText by remember { mutableStateOf("") }
        var overlayEditingLayer by remember { mutableStateOf<StickerCanvasView.TextLayer?>(null) }
        var overlayColor by remember { mutableStateOf(android.graphics.Color.WHITE) }
        var overlayMode by remember { mutableStateOf(StickerCanvasView.TextStyleMode.OUTLINE) }

        val textColors = remember {
            listOf(
                android.graphics.Color.WHITE,
                android.graphics.Color.BLACK,
                android.graphics.Color.rgb(170, 170, 170),
                CyberpunkTheme.PrimaryPurple.toArgb(),
                CyberpunkTheme.CyberCyan.toArgb(),
                android.graphics.Color.rgb(255, 80, 80),
                android.graphics.Color.rgb(255, 200, 0),
                android.graphics.Color.rgb(80, 220, 120)
            )
        }

        val addImageLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            if (uri == null) return@rememberLauncherForActivityResult
            try {
                val bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: return@rememberLauncherForActivityResult
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@rememberLauncherForActivityResult
                canvasRef.value?.addImageLayer(bmp)
            } catch (_: Exception) {
                error = context.getString(com.freetime.app.R.string.prof_sticker_image_load_failed)
            }
        }

        fun exportAndClose(next: DraftSticker? = null) {
            val cv = canvasRef.value ?: return
            val bmp = cv.exportStickerBitmap(512)
            val stream = ByteArrayOutputStream()
            @Suppress("DEPRECATION")
            bmp.compress(Bitmap.CompressFormat.WEBP, 95, stream)
            bmp.recycle()
            val bytes = stream.toByteArray()
            val id = draft.id
            drafts = drafts.map { d ->
                if (d.id == id) d.copy(editedBytes = bytes, editedMime = "image/webp", version = d.version + 1) else d
            }
            if (next != null) {
                selectedId = next.id
                selectedTextId = null
            } else {
                closeCrop()
            }
        }

        Box(modifier = Modifier.fillMaxSize().background(MakerBackground)) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Canvas
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .background(MakerCard, RoundedCornerShape(16.dp))
                        .border(1.dp, CyberpunkTheme.DarkGray, RoundedCornerShape(16.dp))
                ) {
                    androidx.compose.runtime.key(draft.id) {
                        androidx.compose.ui.viewinterop.AndroidView(
                            factory = { ctx ->
                                StickerCanvasView(ctx).apply {
                                    listener = object : StickerCanvasView.Listener {
                                        override fun onTextLayerDoubleTap(layer: StickerCanvasView.TextLayer) {
                                            overlayEditingLayer = layer
                                            overlayInitialText = layer.text
                                            overlayColor = layer.textColor
                                            overlayMode = layer.styleMode
                                            showTextOverlay = true
                                        }
                                    }
                                    val bytes = draft.editedBytes ?: draft.sourceBytes
                                    val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                                    if (src != null) addImageLayer(src, locked = true)
                                    post { invalidate() }
                                }.also { canvasRef.value = it }
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }

                Text(
                    stringResource(com.freetime.app.R.string.prof_sticker_crop_hint),
                    color = MakerMuted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp)
                )

                // Bottom controls - no flip/rotate/preview
                Surface(color = MakerCard, shadowElevation = 8.dp) {
                    Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Button(
                                onClick = {
                                    overlayEditingLayer = null
                                    overlayInitialText = ""
                                    overlayColor = android.graphics.Color.WHITE
                                    overlayMode = StickerCanvasView.TextStyleMode.OUTLINE
                                    showTextOverlay = true
                                },
                                enabled = !busy,
                                modifier = Modifier.heightIn(min = 48.dp).weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = MakerPrimary)
                            ) {
                                Icon(Icons.Filled.TextFields, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(com.freetime.app.R.string.prof_add_text), fontSize = 13.sp)
                            }
                            Button(
                                onClick = { addImageLauncher.launch("image/*") },
                                enabled = !busy,
                                modifier = Modifier.heightIn(min = 48.dp),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = CyberpunkTheme.DarkGray, contentColor = MakerText)
                            ) {
                                Icon(Icons.Filled.PhotoLibrary, contentDescription = stringResource(com.freetime.app.R.string.prof_add_image_cd), modifier = Modifier.size(18.dp))
                            }
                            Button(
                                onClick = { canvasRef.value?.deleteActiveLayer() },
                                enabled = !busy,
                                modifier = Modifier.heightIn(min = 48.dp),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = CyberpunkTheme.DarkGray, contentColor = MakerText)
                            ) {
                                Icon(Icons.Filled.Delete, contentDescription = stringResource(com.freetime.app.R.string.prof_delete_selected_cd), modifier = Modifier.size(18.dp))
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Button(
                                onClick = { closeCrop() },
                                modifier = Modifier.heightIn(min = 52.dp).weight(1f),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = CyberpunkTheme.DarkGray, contentColor = MakerText)
                            ) { Text(stringResource(com.freetime.app.R.string.prof_cancel), fontSize = 14.sp) }
                            MakerButton(
                                text = if (selectedIndex >= 0 && selectedIndex < drafts.size - 1) stringResource(com.freetime.app.R.string.prof_done_next) else stringResource(com.freetime.app.R.string.prof_done),
                                onClick = {
                                    val next = drafts.getOrNull(selectedIndex + 1)
                                    if (next != null && selectedIndex < drafts.size - 1) exportAndClose(next) else exportAndClose(null)
                                },
                                modifier = Modifier.weight(1f),
                                containerColor = MakerAccent
                            )
                        }
                        error?.let { message ->
                            Text(message, color = CyberpunkTheme.ErrorRed, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                        }
                    }
                }
            }

            if (showTextOverlay) {
                StickerTextOverlay(
                    initialText = overlayInitialText,
                    initialColor = overlayColor,
                    initialMode = overlayMode,
                    colors = textColors,
                    onDismiss = { showTextOverlay = false; overlayEditingLayer = null },
                    onDone = { text, color, mode ->
                        val cv = canvasRef.value
                        if (cv != null) {
                            val editing = overlayEditingLayer
                            if (editing != null) {
                                cv.updateTextLayer(editing, text, color, mode)
                            } else {
                                cv.addTextLayer(text, color, mode)
                            }
                        }
                        showTextOverlay = false
                        overlayEditingLayer = null
                    }
                )
            }
        }
    }

    Scaffold(
        containerColor = MakerBackground,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when (step) {
                            MakerStep.PACKS -> stringResource(com.freetime.app.R.string.prof_sticker_maker_title)
                            MakerStep.PACK -> if (isEditMode) stringResource(com.freetime.app.R.string.prof_sticker_edit_pack) else stringResource(com.freetime.app.R.string.prof_sticker_new_pack)
                            MakerStep.CROP -> stringResource(com.freetime.app.R.string.prof_sticker_cut_sticker)
                        },
                        color = CyberpunkTheme.LightGray,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = {
                            when (step) {
                                MakerStep.PACKS -> onNavigateBack()
                                MakerStep.PACK -> backFromPack()
                                MakerStep.CROP -> closeCrop()
                            }
                        },
                        enabled = !busy
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(com.freetime.app.R.string.prof_back), tint = CyberpunkTheme.LightGray)
                    }
                },
                actions = {
                    if (step == MakerStep.PACK && !returnToPacks) {
                        TextButton(onClick = { returnToPacks = true; step = MakerStep.PACKS }) {
                            Text(stringResource(com.freetime.app.R.string.prof_sticker_my_packs), color = CyberpunkTheme.LightGray, fontSize = 13.sp)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MakerPrimary,
                    titleContentColor = CyberpunkTheme.LightGray,
                    navigationIconContentColor = CyberpunkTheme.LightGray,
                    actionIconContentColor = CyberpunkTheme.LightGray
                )
            )
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when (step) {
                MakerStep.PACKS -> PackHome()
                MakerStep.PACK -> PackDetail()
                MakerStep.CROP -> if (selected != null) CropScreen() else PackDetail()
            }
        }
    }

    if (showSourceSheet && !busy && canAddMore) {
        ModalBottomSheet(onDismissRequest = { showSourceSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
            ) {
                Text(stringResource(com.freetime.app.R.string.prof_add_stickers_sheet_title), color = MakerText, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Text(
                    stringResource(com.freetime.app.R.string.prof_add_stickers_sheet_subtitle),
                    color = MakerMuted,
                    fontSize = 12.sp
                )
                Spacer(Modifier.height(10.dp))
                MakerSourceRow(
                    icon = Icons.Filled.PhotoLibrary,
                    title = stringResource(com.freetime.app.R.string.prof_source_gallery),
                    subtitle = stringResource(com.freetime.app.R.string.prof_source_gallery_subtitle)
                ) { imageLauncher.launch("image/*") }
                HorizontalDivider(color = CyberpunkTheme.DarkGray)
                MakerSourceRow(
                    icon = Icons.Filled.Folder,
                    title = stringResource(com.freetime.app.R.string.prof_source_zip),
                    subtitle = stringResource(com.freetime.app.R.string.prof_source_zip_subtitle)
                ) { zipLauncher.launch("application/zip") }
                HorizontalDivider(color = CyberpunkTheme.DarkGray)
                MakerSourceRow(
                    icon = Icons.Filled.FolderOpen,
                    title = stringResource(com.freetime.app.R.string.prof_source_folder),
                    subtitle = stringResource(com.freetime.app.R.string.prof_source_folder_subtitle)
                ) { folderLauncher.launch(null) }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}
