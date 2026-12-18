package com.freetime.app.ui.screens

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import com.freetime.app.ui.components.telegram.Button
import com.freetime.app.ui.components.telegram.OutlinedButton
import com.freetime.app.ui.components.telegram.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.freetime.app.BuildConfig
import com.freetime.app.ui.components.CyberpunkTheme
import com.freetime.app.ui.theme.LocalDisplaySettings
import com.freetime.app.api.FreeTimeApiService
import com.freetime.app.data.local.SharedPreferencesHelper
import kotlinx.coroutines.launch

private fun getBaseUrl(): String {
    return if (BuildConfig.DEBUG) {
        "http://10.0.2.2:8080"
    } else {
        "https://freetime.publicvm.com:8443"
    }
}

data class SelectableFriend(
    val userId: String,
    val name: String,
    val username: String,
    val isOnline: Boolean,
    val isSelected: Boolean = false
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateGroupScreen(
    onGroupCreated: (String) -> Unit,
    onCancel: () -> Unit
) {
    var groupName by remember { mutableStateOf("") }
    var groupDescription by remember { mutableStateOf("") }
    var isPrivate by remember { mutableStateOf(false) }
    var inviteLink by remember { mutableStateOf("") }
    var showInviteLink by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf("") }
    var friends by remember { mutableStateOf(listOf<SelectableFriend>()) }
    var isLoadingFriends by remember { mutableStateOf(true) }
    var currentStep by remember { mutableStateOf(1) }
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val apiService = remember { FreeTimeApiService(context) }
    val displaySettings = LocalDisplaySettings.current
    val accentColor = displaySettings.getAccentColor()

    // group creation, member picker starts from friends
    LaunchedEffect(Unit) {
        try {
            val result = apiService.getFriends()
            result.onSuccess { friendList ->
                friends = friendList.map { friend ->
                    SelectableFriend(
                        userId = friend.userId,
                        name = friend.name.ifEmpty { friend.username },
                        username = friend.username,
                        isOnline = friend.isOnline
                    )
                }
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            android.util.Log.e("CreateGroup", "Error loading friends: ${e.message}")
        } finally {
            isLoadingFriends = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CyberpunkTheme.Black)
            .systemBarsPadding()
            .imePadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            TopAppBar(
                title = {
                    Text(
                        if (currentStep == 1) stringResource(com.freetime.app.R.string.grp_create_new_group) else stringResource(com.freetime.app.R.string.grp_add_members),
                        color = Color.White
                    )
                },
                navigationIcon = {
                    IconButton(onClick = {
                        if (currentStep == 2) currentStep = 1 else onCancel()
                    }) {
                        Icon(Icons.Default.ArrowBack, stringResource(com.freetime.app.R.string.grp_back), tint = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFF1A1A2E)
                )
            )

            if (currentStep == 1) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Text(stringResource(com.freetime.app.R.string.grp_group_details), fontSize = 18.sp, color = accentColor, fontWeight = FontWeight.Bold)

                    OutlinedTextField(
                        value = groupName,
                        onValueChange = { groupName = it },
                        label = { Text(stringResource(com.freetime.app.R.string.grp_group_name)) },
                        modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = groupDescription,
                        onValueChange = { groupDescription = it },
                        label = { Text(stringResource(com.freetime.app.R.string.grp_description_optional)) },
                        modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done)
                    )

                    if (errorMessage.isNotBlank()) {
                        Text(errorMessage, color = MaterialTheme.colorScheme.error, fontSize = 14.sp)
                    }

                    Spacer(Modifier.height(16.dp))

                    Button(
                        onClick = { currentStep = 2 },
                        enabled = groupName.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = accentColor)
                    ) {
                        Text(stringResource(com.freetime.app.R.string.grp_next_select_members))
                    }

                    OutlinedButton(
                        onClick = onCancel,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(com.freetime.app.R.string.grp_cancel))
                    }
                }
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                    val selectedCount = friends.count { it.isSelected }
                    Text(
                        if (selectedCount != 1) stringResource(com.freetime.app.R.string.grp_members_selected, selectedCount) else stringResource(com.freetime.app.R.string.grp_member_selected, selectedCount),
                        color = CyberpunkTheme.LightGray,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
                    )

                    if (isLoadingFriends) {
                        Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = accentColor)
                        }
                    } else if (friends.isEmpty()) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(stringResource(com.freetime.app.R.string.grp_no_friends_yet), color = Color.Gray, fontSize = 16.sp)
                            Text(stringResource(com.freetime.app.R.string.grp_add_friends_first_create), color = Color.Gray, fontSize = 12.sp)
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 16.dp)
                        ) {
                            items(friends) { friend ->
                                FriendSelectionItem(
                                    friend = friend,
                                    onToggle = {
                                        friends = friends.map {
                                            if (it.userId == friend.userId) it.copy(isSelected = !it.isSelected) else it
                                        }
                                    }
                                )
                            }
                        }
                    }

                    if (errorMessage.isNotBlank()) {
                        Text(
                            errorMessage,
                            color = MaterialTheme.colorScheme.error,
                            fontSize = 14.sp,
                            modifier = Modifier.padding(horizontal = 24.dp)
                        )
                    }

                    Button(
                        onClick = {
                            isLoading = true
                            errorMessage = ""
                            coroutineScope.launch {
                                try {
                                    val selectedMemberIds = friends.filter { it.isSelected }.map { it.userId }
                                    val result = apiService.createGroup(groupName, groupDescription, selectedMemberIds)
                                    result.fold(
                                        onSuccess = { group ->
                                            onGroupCreated(group.groupId)
                                        },
                                        onFailure = { error ->
                                            errorMessage = context.getString(com.freetime.app.R.string.grp_failed_create_group, error.message ?: context.getString(com.freetime.app.R.string.grp_unknown_error))
                                        }
                                    )
                                } catch (e: Exception) {
                                    if (e is kotlinx.coroutines.CancellationException) throw e
                                    errorMessage = context.getString(com.freetime.app.R.string.grp_error_colon, e.message ?: context.getString(com.freetime.app.R.string.grp_unknown_error))
                                } finally {
                                    isLoading = false
                                }
                            }
                        },
                        enabled = groupName.isNotBlank() && !isLoading,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = accentColor)
                    ) {
                        if (isLoading) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(com.freetime.app.R.string.grp_creating))
                        } else {
                            Text(stringResource(com.freetime.app.R.string.grp_create_group))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FriendSelectionItem(
    friend: SelectableFriend,
    onToggle: () -> Unit
) {
    val accentColor = LocalDisplaySettings.current.getAccentColor()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onToggle() }
            .padding(vertical = 8.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(if (friend.isSelected) accentColor else Color(0xFF2A2A2A)),
            contentAlignment = Alignment.Center
        ) {
            if (friend.isSelected) {
                Icon(Icons.Default.Check, stringResource(com.freetime.app.R.string.grp_selected), tint = Color.White, modifier = Modifier.size(20.dp))
            } else {
                Text(
                    friend.name.firstOrNull()?.uppercaseChar()?.toString() ?: "?",
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(friend.name, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(
                "@${friend.username}",
                color = Color.Gray,
                fontSize = 12.sp
            )
        }

        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(if (friend.isOnline) Color(0xFF4CAF50) else Color.Gray)
        )
    }
}
