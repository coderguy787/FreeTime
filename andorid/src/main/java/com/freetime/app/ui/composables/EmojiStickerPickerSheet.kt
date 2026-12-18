package com.freetime.app.ui.composables

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import com.freetime.app.api.FreeTimeApiService
import com.freetime.app.data.local.HiddenStickerStore
import com.freetime.app.data.local.SavedStickerStore
import com.freetime.app.data.local.SharedPreferencesHelper
import com.freetime.app.data.network.Sticker
import com.freetime.app.data.network.StickerPack
import androidx.compose.ui.res.stringResource
import com.freetime.app.ui.components.CyberpunkTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext


/** Saved favourites, minus anything hidden on this device. */
private fun filteredSavedPack(context: android.content.Context): StickerPack {
    val pack = localSavedStickerPack(context)
    return pack.copy(
        stickers = pack.stickers.filterNot { HiddenStickerStore.isStickerHidden(context, it.id) }
    )
}

/**
 * Telegram-style attachment sheet shared by private and group chats.
 * Selecting an emoji keeps the sheet open (the caller appends to the draft).
 */
@Composable
fun EmojiStickerPickerSheet(
    visible: Boolean,
    authToken: String,
    initialTab: Int = 0,
    onDismiss: () -> Unit,
    onEmojiSelected: (String) -> Unit,
    onStickerSelected: (Sticker) -> Unit,
    onOpenGifPicker: () -> Unit,
    onBackspace: () -> Unit = {},
    onOpenStickerMaker: (String?) -> Unit = {}
) {
    if (!visible) return

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { SharedPreferencesHelper(context) }
    val currentUserId = prefs.getUserId() ?: ""
    val youFallbackText = stringResource(com.freetime.app.R.string.chat_you)
    val currentUsername = prefs.getUsername() ?: youFallbackText

    var selectedTab by remember { mutableIntStateOf(initialTab) }
    LaunchedEffect(initialTab) { selectedTab = initialTab }
    var searchQuery by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf(EMOJI_CATEGORIES.first().name) }
    var recentEmoji by remember { mutableStateOf(RecentEmojiStore.load(context)) }

    var packs by remember { mutableStateOf<List<StickerPack>>(emptyList()) }
    var savedPack by remember { mutableStateOf<StickerPack?>(null) }
    var showManageSaved by remember { mutableStateOf(false) }
    var selectedPackIndex by remember { mutableIntStateOf(0) }
    var isLoadingPacks by remember { mutableStateOf(false) }
    var packsError by remember { mutableStateOf<String?>(null) }

    suspend fun reloadPacks(selectPackId: String? = null) {
        if (authToken.isBlank()) return
        isLoadingPacks = true
        packsError = null
        val result = withContext(Dispatchers.IO) {
            FreeTimeApiService(context).getStickerPacks(authToken)
        }
        result.onSuccess { loaded ->
            packs = loaded
                .filter { pack ->
                    pack.id != "__saved__" && !HiddenStickerStore.isPackHidden(context, pack.id) &&
                        pack.isPersonal &&
                        (pack.ownerId == currentUserId ||
                            (pack.ownerId.isBlank() &&
                                (pack.publisher == currentUsername || pack.id.startsWith("personal_${currentUserId}_"))))
                }
                .map { pack ->
                    pack.copy(
                        stickers = pack.stickers.filterNot {
                            HiddenStickerStore.isStickerHidden(context, it.id)
                        }
                    )
                }
            val ids = packs.map { it.id }
            val requested = selectPackId?.let { ids.indexOf(it) }
            selectedPackIndex = when {
                requested != null && requested >= 0 -> requested
                ids.isEmpty() -> 0
                else -> selectedPackIndex.coerceIn(0, ids.lastIndex)
            }
        }.onFailure { error ->
            packsError = error.message?.takeIf { it.isNotBlank() }
                ?: context.getString(com.freetime.app.R.string.chat_could_not_load_sticker_packs)
        }
        isLoadingPacks = false
    }

    fun refreshPicker() {
        scope.launch {
            reloadPacks()
            savedPack = withContext(Dispatchers.IO) { filteredSavedPack(context) }
        }
    }

    fun hideStickerOnDevice(stickerId: String) {
        HiddenStickerStore.hideSticker(context, stickerId)
        refreshPicker()
    }

    LaunchedEffect(authToken, visible) {
        if (!visible || authToken.isBlank()) return@LaunchedEffect
        reloadPacks()
    }

    LaunchedEffect(visible) {
        if (!visible) return@LaunchedEffect
        savedPack = withContext(Dispatchers.IO) { filteredSavedPack(context) }
    }

    val query = searchQuery.trim()
    val searchResultsLabel = stringResource(com.freetime.app.R.string.chat_search_results_for, query)
    val displayPacks = packs.filter { it.id != "__saved__" }
    val searchablePacks = displayPacks + listOfNotNull(savedPack)

    val emojiItems = when {
        query.isNotEmpty() -> ALL_EMOJI.filter {
            it.name.contains(query, ignoreCase = true) || it.value == query
        }
        selectedCategory == RECENT_EMOJI_CATEGORY_NAME -> recentEmoji
        else -> EMOJI_CATEGORIES.firstOrNull { it.name == selectedCategory }?.emojis ?: ALL_EMOJI
    }

    val filteredStickers = (if (query.isEmpty()) {
        displayPacks.getOrNull(selectedPackIndex)?.stickers ?: emptyList()
    } else {
        searchablePacks.flatMap { it.stickers }.filter { sticker ->
            sticker.emoji.contains(query, ignoreCase = true) ||
                sticker.keywords.any { it.contains(query, ignoreCase = true) } ||
                searchablePacks.firstOrNull { it.id == sticker.packId }?.name?.contains(query, ignoreCase = true) == true
        }
    }).filterNot { HiddenStickerStore.isStickerHidden(context, it.id) }

    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.18f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                )
        )

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                // A large attachment panel, but still docked at the bottom so
                // part of the conversation remains visible above it. Stickers
                // need room for large tiles and their emoji captions.
                .fillMaxHeight(0.94f)
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.ime),
            color = Color(0xFF0F0F1F),
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(com.freetime.app.R.string.chat_stickers_and_emoji_title),
                        color = CyberpunkTheme.CyberCyan,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(com.freetime.app.R.string.chat_close_picker_cd), tint = CyberpunkTheme.GhostGray)
                    }
                }

                val pickerTabLabels = listOf(
                    stringResource(com.freetime.app.R.string.chat_tab_emoji),
                    stringResource(com.freetime.app.R.string.chat_tab_stickers),
                    stringResource(com.freetime.app.R.string.chat_gif_label)
                )
                TabRow(
                    selectedTabIndex = selectedTab,
                    containerColor = Color(0xFF0F0F1F),
                    contentColor = CyberpunkTheme.CyberCyan,
                    indicator = { tabPositions ->
                        if (selectedTab < tabPositions.size) {
                            TabRowDefaults.SecondaryIndicator(
                                Modifier.tabIndicatorOffset(tabPositions[selectedTab]),
                                color = CyberpunkTheme.CyberCyan
                            )
                        }
                    }
                ) {
                    pickerTabLabels.forEachIndexed { index, label ->
                        Tab(
                            selected = selectedTab == index,
                            onClick = { selectedTab = index },
                            text = { Text(label, fontSize = 14.sp) },
                            selectedContentColor = CyberpunkTheme.CyberCyan,
                            unselectedContentColor = CyberpunkTheme.GhostGray
                        )
                    }
                }

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    color = Color(0xFF1A1A2E),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, CyberpunkTheme.PrimaryPurple.copy(alpha = 0.3f))
                ) {
                    TextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                        singleLine = true,
                        maxLines = 1,
                        textStyle = TextStyle(fontSize = 14.sp, color = Color.White),
                        placeholder = {
                            Text(
                                if (selectedTab == 0) stringResource(com.freetime.app.R.string.chat_search_emoji_placeholder) else stringResource(com.freetime.app.R.string.chat_search_stickers_placeholder),
                                color = CyberpunkTheme.GhostGray,
                                fontSize = 14.sp
                            )
                        },
                        leadingIcon = {
                            Icon(Icons.Default.Search, contentDescription = null, tint = CyberpunkTheme.PrimaryPurple)
                        },
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = stringResource(com.freetime.app.R.string.chat_clear_search), tint = CyberpunkTheme.GhostGray)
                                }
                            }
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = {}),
                        colors = TextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            cursorColor = CyberpunkTheme.CyberCyan,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent
                        )
                    )
                }

                when (selectedTab) {
                    0 -> {
                        LazyRow(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val chips = buildList {
                                if (recentEmoji.isNotEmpty()) add(RECENT_EMOJI_CATEGORY_NAME)
                                addAll(EMOJI_CATEGORIES.map { it.name })
                            }
                            items(chips, key = { it }) { name ->
                                val isSelected = name == selectedCategory
                                Surface(
                                    onClick = { selectedCategory = name },
                                    color = if (isSelected) CyberpunkTheme.PrimaryPurple.copy(alpha = 0.3f) else Color(0xFF1A1A2E),
                                    shape = RoundedCornerShape(18.dp),
                                    border = BorderStroke(
                                        1.dp,
                                        if (isSelected) CyberpunkTheme.PrimaryPurple else CyberpunkTheme.GhostGray.copy(alpha = 0.3f)
                                    )
                                ) {
                                    Text(
                                        text = name,
                                        color = if (isSelected) Color.White else CyberpunkTheme.GhostGray,
                                        fontSize = 12.sp,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = if (query.isNotEmpty()) searchResultsLabel else selectedCategory,
                            color = CyberpunkTheme.GhostGray,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )

                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(64.dp),
                            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
                            contentPadding = PaddingValues(vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            items(emojiItems, key = { "emoji:${it.value}" }) { emoji ->
                                Surface(
                                    onClick = {
                                        onEmojiSelected(emoji.value)
                                        recentEmoji = RecentEmojiStore.record(context, emoji.value)
                                    },
                                    color = Color.Transparent,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.size(64.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(emoji.value, fontSize = 38.sp)
                                    }
                                }
                            }
                        }
                    }
                    1 -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(onClick = { showManageSaved = true }) {
                                Text(stringResource(com.freetime.app.R.string.chat_manage_saved), color = CyberpunkTheme.GhostGray, fontSize = 13.sp)
                            }
                            Spacer(Modifier.width(6.dp))
                            TextButton(onClick = { onOpenStickerMaker(null) }) {
                                Text(stringResource(com.freetime.app.R.string.chat_sticker_editor), color = CyberpunkTheme.CyberCyan, fontSize = 13.sp)
                            }
                        }

                        val favourites = savedPack?.stickers.orEmpty().filter {
                            !HiddenStickerStore.isStickerHidden(context, it.id)
                        }
                        if (query.isEmpty() && favourites.isNotEmpty()) {
                            Text(
                                text = stringResource(com.freetime.app.R.string.chat_favourites),
                                color = CyberpunkTheme.CyberCyan,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
                            )
                            LazyRow(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                items(favourites, key = { "fav:${it.id}" }) { sticker ->
                                    StickerTile(
                                        sticker = sticker,
                                        authToken = authToken,
                                        onSelected = onStickerSelected,
                                        size = 96.dp
                                    )
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                        }

                        if (displayPacks.isNotEmpty()) {
                            Text(
                                text = stringResource(com.freetime.app.R.string.chat_my_packs),
                                color = CyberpunkTheme.CyberCyan,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
                            )
                            LazyRow(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                items(displayPacks, key = { "pack:${it.id}" }) { pack ->
                                    StickerPackCard(
                                        pack = pack,
                                        isSelected = displayPacks.getOrNull(selectedPackIndex)?.id == pack.id,
                                        authToken = authToken,
                                        onClick = {
                                            selectedPackIndex = displayPacks.indexOf(pack).coerceAtLeast(0)
                                        }
                                    )
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                        }

                        when {
                            isLoadingPacks -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    CircularProgressIndicator(color = CyberpunkTheme.CyberCyan)
                                    Spacer(Modifier.height(10.dp))
                                    Text(stringResource(com.freetime.app.R.string.chat_loading_sticker_packs), color = CyberpunkTheme.GhostGray, fontSize = 13.sp)
                                }
                            }
                            displayPacks.all { it.stickers.isEmpty() } && favourites.isEmpty() -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                                    Text(
                                        text = "\uD83C\uDF81",
                                        fontSize = 36.sp
                                    )
                                    Spacer(Modifier.height(8.dp))
                                    Text(stringResource(com.freetime.app.R.string.chat_no_sticker_packs_yet), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                    Spacer(Modifier.height(4.dp))
                                    packsError?.let { error ->
                                        Text(error, color = CyberpunkTheme.GhostGray, fontSize = 13.sp)
                                    }
                                    Spacer(Modifier.height(12.dp))
                                    Button(
                                        onClick = { onOpenStickerMaker(null) },
                                        colors = ButtonDefaults.buttonColors(containerColor = CyberpunkTheme.PrimaryPurple)
                                    ) {
                                        Text(stringResource(com.freetime.app.R.string.chat_open_sticker_editor), color = Color.White, fontSize = 13.sp)
                                    }
                                }
                            }
                            filteredStickers.isEmpty() -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Text(stringResource(com.freetime.app.R.string.chat_no_stickers_match_search), color = CyberpunkTheme.GhostGray, fontSize = 13.sp)
                            }
                            else -> LazyVerticalGrid(
                                // Telegram-style: large, easy-to-tap tiles with
                                // the emoji shown as a caption under each one.
                                columns = GridCells.Adaptive(132.dp),
                                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
                                contentPadding = PaddingValues(vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                items(filteredStickers, key = { "sticker:${it.id}" }) { sticker ->
                                    StickerTile(
                                        sticker = sticker,
                                        authToken = authToken,
                                        onSelected = onStickerSelected,
                                        onHide = { hideStickerOnDevice(sticker.id) }
                                    )
                                }
                            }
                        }
                    }
                    else -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(32.dp)
                        ) {
                            Text(
                                text = stringResource(com.freetime.app.R.string.chat_gifs_title),
                                color = Color.White,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = stringResource(com.freetime.app.R.string.chat_browse_trending_gifs),
                                color = CyberpunkTheme.GhostGray,
                                fontSize = 13.sp
                            )
                            Spacer(Modifier.height(20.dp))
                            Button(
                                onClick = {
                                    onDismiss()
                                    onOpenGifPicker()
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = CyberpunkTheme.PrimaryPurple)
                            ) {
                                Text(stringResource(com.freetime.app.R.string.chat_open_gif_picker), color = Color.White)
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF15152A))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    IconButton(onClick = onBackspace) {
                        Icon(Icons.AutoMirrored.Filled.Backspace, contentDescription = stringResource(com.freetime.app.R.string.chat_delete_last_char_cd), tint = CyberpunkTheme.GhostGray)
                    }
                    Text(
                        text = stringResource(com.freetime.app.R.string.chat_tap_to_add_message),
                        color = CyberpunkTheme.GhostGray,
                        fontSize = 12.sp
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(com.freetime.app.R.string.chat_close), tint = CyberpunkTheme.GhostGray)
                    }
                }
            }
        }

        if (showManageSaved) {
            ManageSavedStickersDialog(
                authToken = authToken,
                onDismiss = { showManageSaved = false },
                onChanged = {
                    scope.launch {
                        savedPack = withContext(Dispatchers.IO) { filteredSavedPack(context) }
                    }
                }
            )
        }
    }
}

/** Sticker tile used by favourites and by the selected pack grid. */
@Composable
private fun StickerTile(
    sticker: Sticker,
    authToken: String,
    onSelected: (Sticker) -> Unit,
    onHide: (() -> Unit)? = null,
    size: Dp = 112.dp
) {
    Column(
        modifier = Modifier.fillMaxWidth().clickable { onSelected(sticker) },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier.size(size).align(Alignment.Center),
                contentAlignment = Alignment.Center
            ) {
                StickerThumbnail(sticker = sticker, authToken = authToken, size = size - 4.dp)
            }
            if (onHide != null) {
                IconButton(
                    onClick = onHide,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(26.dp)
                        .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = stringResource(com.freetime.app.R.string.chat_delete_sticker_device_cd),
                        tint = Color.White,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }
        if (sticker.emoji.isNotBlank()) {
            Text(
                text = sticker.emoji,
                color = CyberpunkTheme.GhostGray,
                fontSize = 16.sp,
                maxLines = 1
            )
        }
    }
}

/** Pack card with a live preview, shown directly in the sticker tab. */
@Composable
private fun StickerPackCard(
    pack: StickerPack,
    isSelected: Boolean,
    authToken: String,
    onClick: () -> Unit
) {
    val packFallbackText = stringResource(com.freetime.app.R.string.chat_pack_fallback)
    Surface(
        onClick = onClick,
        color = if (isSelected) CyberpunkTheme.PrimaryPurple.copy(alpha = 0.3f) else Color(0xFF1A1A2E),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(
            1.dp,
            if (isSelected) CyberpunkTheme.PrimaryPurple else CyberpunkTheme.GhostGray.copy(alpha = 0.3f)
        ),
        modifier = Modifier.width(96.dp)
    ) {
        Column(
            modifier = Modifier.padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
                val preview = pack.stickers.firstOrNull()
                if (preview != null) {
                    StickerThumbnail(sticker = preview, authToken = authToken, size = 60.dp)
                } else {
                    Text("\uD83D\uDCE6", fontSize = 28.sp)
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = pack.name.ifBlank { packFallbackText },
                color = if (isSelected) Color.White else CyberpunkTheme.GhostGray,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = if (pack.stickers.size == 1) stringResource(com.freetime.app.R.string.chat_sticker_count_one, pack.stickers.size) else stringResource(com.freetime.app.R.string.chat_sticker_count_other, pack.stickers.size),
                color = CyberpunkTheme.GhostGray,
                fontSize = 10.sp
            )
        }
    }
}

/** Lets the user unpin stickers they previously saved from chats. */
@Composable
private fun ManageSavedStickersDialog(
    authToken: String,
    onDismiss: () -> Unit,
    onChanged: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var saved by remember { mutableStateOf(emptyList<Sticker>()) }

    LaunchedEffect(Unit) {
        saved = withContext(Dispatchers.IO) { SavedStickerStore.load(context) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(com.freetime.app.R.string.chat_saved_stickers_title), color = Color.White) },
        text = {
            if (saved.isEmpty()) {
                Text(
                    stringResource(com.freetime.app.R.string.chat_no_saved_stickers_body),
                    color = CyberpunkTheme.GhostGray,
                    fontSize = 13.sp
                )
            } else {
                LazyColumn(modifier = Modifier.heightIn(max = 340.dp)) {
                    items(saved, key = { it.id }) { sticker ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            StickerThumbnail(sticker = sticker, authToken = authToken, size = 44.dp)
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    sticker.emoji.ifBlank { "\uD83D\uDE00" },
                                    color = Color.White,
                                    fontSize = 15.sp
                                )
                                Text(
                                    sticker.id,
                                    color = CyberpunkTheme.GhostGray,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            TextButton(onClick = {
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        SavedStickerStore.remove(context, sticker.id)
                                    }
                                    saved = withContext(Dispatchers.IO) {
                                        SavedStickerStore.load(context)
                                    }
                                    onChanged()
                                }
                            }) {
                                Text(stringResource(com.freetime.app.R.string.chat_remove), color = Color(0xFFFF6B6B), fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(com.freetime.app.R.string.chat_done), color = CyberpunkTheme.CyberCyan)
            }
        },
        containerColor = Color(0xFF1A1A2E),
        titleContentColor = Color.White,
        textContentColor = Color.White
    )
}
