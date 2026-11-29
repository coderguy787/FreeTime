package com.freetime.app.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import com.freetime.app.services.ServerStatusManager
import com.freetime.app.ui.composables.StickerMakerScreen
import com.freetime.app.ui.screens.*

// all app routes are defined here
sealed class Route(val path: String) {
    object Login : Route("login")
    object Forgot : Route("forgot/{mode}") {
        fun createRoute(mode: String) = "forgot/$mode"
    }
    object Home : Route("home")
    object Chat : Route("chat/{chatId}?acceptCall={acceptCall}&callId={callId}") {
        fun createRoute(
            chatId: String,
            acceptCall: Boolean = false,
            callId: String = ""
        ) = "chat/$chatId?acceptCall=$acceptCall&callId=$callId"
    }
    object Profile : Route("profile")
    object Settings : Route("settings")
    object FriendRequests : Route("friendRequests")
    object SearchFriends : Route("searchFriends")
    object GroupVoting : Route("groupVoting/{groupId}") {
        fun createRoute(groupId: String) = "groupVoting/$groupId"
    }
    object GroupSettings : Route("groupSettings/{groupId}") {
        fun createRoute(groupId: String) = "groupSettings/$groupId"
    }
    object RoomAdmin : Route("channelAdmin/{channelId}") {
        fun createRoute(roomId: String) = "channelAdmin/$roomId"
    }

    @Deprecated("Use RoomAdmin")
    object ChannelAdmin : Route("channelAdmin/{channelId}") {
        fun createRoute(channelId: String) = "channelAdmin/$channelId"
    }

    object MediaList : Route("mediaList/{type}") {
        fun createRoute(type: String) = "mediaList/$type"
    }
    object RoomMessages : Route("channelMessages/{channelId}") {
        fun createRoute(roomId: String) = "channelMessages/$roomId"
    }

    @Deprecated("Use RoomMessages")
    object ChannelMessages : Route("channelMessages/{channelId}") {
        fun createRoute(channelId: String) = "channelMessages/$channelId"
    }
    object UserProfile : Route("userProfile/{userId}") {
        fun createRoute(userId: String) = "userProfile/$userId"
    }
    object CreateGroup : Route("createGroup")
    object CreateRoom : Route("createChannel")

    @Deprecated("Use CreateRoom")
    object CreateChannel : Route("createChannel")
    object GroupChat : Route("groupChat/{groupId}") {
        fun createRoute(groupId: String) = "groupChat/$groupId"
    }
    object GroupInvite : Route("groupInvite/{groupId}") {
        fun createRoute(groupId: String) = "groupInvite/$groupId"
    }
    object JoinGroup : Route("join_group/{idOrCode}") {
        fun createRoute(idOrCode: String) = "join_group/$idOrCode"
    }
    object JoinGroupByCode : Route("joinGroupByCode")
    object StickerMaker : Route("sticker_maker?packId={packId}") {
        fun createRoute(packId: String?): String = if (packId.isNullOrBlank()) {
            "sticker_maker"
        } else {
            "sticker_maker?packId=${android.net.Uri.encode(packId)}"
        }
    }
}

@Composable
fun AppNavGraph(
    navController: NavHostController,
    isLoggedIn: Boolean,
    onLoginSuccess: (() -> Unit)? = null,
    startDestination: String = if (isLoggedIn) Route.Home.path else Route.Login.path
) {
    val navContext = LocalContext.current

    fun blockGroupAction(): Boolean {
        if (!ServerStatusManager.isDown()) return false
        android.widget.Toast.makeText(
            navContext,
            "Group chats and rooms are unavailable while servers are offline",
            android.widget.Toast.LENGTH_SHORT
        ).show()
        return true
    }
    val displaySettings = com.freetime.app.ui.theme.rememberDisplaySettings()
    NavHost(
        navController = navController,
        startDestination = startDestination,
        enterTransition = { telegramPushEnter(displaySettings) },
        exitTransition = { telegramPushExit(displaySettings) },
        popEnterTransition = { telegramPopEnter(displaySettings) },
        popExitTransition = { telegramPopExit(displaySettings) }
    ) {
        composable(Route.Login.path) {
            ModernLoginScreen(
                onLoginSuccess = {
                    onLoginSuccess?.invoke()
                    navController.navigate(Route.Home.path) {
                        popUpTo(Route.Login.path) { inclusive = true }
                    }
                },
                onForgotPassword = { navController.navigate(Route.Forgot.createRoute("password")) },
                onForgotUsername = { navController.navigate(Route.Forgot.createRoute("username")) }
            )
        }

        composable(Route.Forgot.path, arguments = listOf(
            androidx.navigation.navArgument("mode") { type = androidx.navigation.NavType.StringType }
        )) { backStackEntry ->
            val mode = backStackEntry.arguments?.getString("mode") ?: "password"

            ForgotPasswordScreen(
                mode = mode,
                onBack = { navController.popBackStack() },
                onDone = { navController.popBackStack(Route.Login.path, inclusive = false) }
            )
        }

        composable(Route.Home.path) {
            ModernHomeScreen(
                onNavigateToChat = { chatId ->
                    if (chatId.startsWith("group:")) {
                        if (!blockGroupAction()) {
                            val groupId = chatId.removePrefix("group:")
                            navController.navigate(Route.GroupChat.createRoute(groupId))
                        }
                    } else {
                        navController.navigate(Route.Chat.createRoute(chatId))
                    }
                },
                onNavigateToSettings = { navController.navigate(Route.Settings.path) },
                onNavigateToSearchFriends = { navController.navigate(Route.SearchFriends.path) },
                onNavigateToFriendRequests = { navController.navigate(Route.FriendRequests.path) },
                onNavigateToCreateGroup = {
                    if (!blockGroupAction()) navController.navigate(Route.CreateGroup.path)
                },
                onNavigateToCreateRoom = {
                    if (!blockGroupAction()) navController.navigate(Route.CreateRoom.path)
                },
                onNavigateToProfile = { navController.navigate(Route.Profile.path) },
                onNavigateToJoinGroup = {
                    if (!blockGroupAction()) navController.navigate(Route.JoinGroupByCode.path)
                }
            )
        }

        composable(Route.Chat.path, arguments = listOf(
            androidx.navigation.navArgument("chatId") { type = androidx.navigation.NavType.StringType },
            androidx.navigation.navArgument("acceptCall") {
                type = androidx.navigation.NavType.BoolType
                defaultValue = false
            },
            androidx.navigation.navArgument("callId") {
                type = androidx.navigation.NavType.StringType
                defaultValue = ""
            }
        )) { backStackEntry ->
            val chatId = backStackEntry.arguments?.getString("chatId") ?: ""
            val acceptCall = backStackEntry.arguments?.getBoolean("acceptCall") ?: false
            val callIdArg = backStackEntry.arguments?.getString("callId") ?: ""

            ModernChatScreen(
                recipientId = chatId,
                chatName = "",
                acceptCallOnOpen = acceptCall,
                pendingCallId = callIdArg,
                onNavigateBack = { navController.popBackStack() },
                onNavigateToHome = {
                    navController.navigate(Route.Home.path) {
                        popUpTo(Route.Home.path) { inclusive = false }
                    }
                },
                onViewProfile = { userId -> navController.navigateToUserProfile(userId) },
                onNavigateToStickerMaker = { id -> navController.navigate(Route.StickerMaker.createRoute(id)) }
            )
        }

        composable(Route.StickerMaker.path, arguments = listOf(
            androidx.navigation.navArgument("packId") {
                type = androidx.navigation.NavType.StringType
                nullable = true
                defaultValue = null
            }
        )) { backStackEntry ->
            val packId = backStackEntry.arguments?.getString("packId")?.takeIf { it.isNotBlank() }
            val makerContext = LocalContext.current
            val makerToken = com.freetime.app.data.local.SharedPreferencesHelper(makerContext).getToken() ?: ""
            StickerMakerScreen(
                authToken = makerToken,
                packId = packId,
                onNavigateBack = { navController.popBackStack() },
                onSaved = { navController.popBackStack() }
            )
        }

        composable(Route.Profile.path) {
            ProfileScreen(
                onLogoutClick = {
                    val prefs = com.freetime.app.data.local.SharedPreferencesHelper(navController.context)
                    prefs.clearAuthData()
                    navController.navigate(Route.Login.path) { popUpTo(0) { inclusive = true } }
                },
                onNavigateToSettings = { navController.navigate(Route.Settings.path) }
            )
        }

        composable(Route.Settings.path) {
            SettingsScreenEnhanced(
                onLogoutClick = {
                    val prefs = com.freetime.app.data.local.SharedPreferencesHelper(navController.context)
                    prefs.clearAuthData()
                    navController.navigate(Route.Login.path) { popUpTo(0) { inclusive = true } }
                },
                onBackClick = { navController.popBackStack() }
            )
        }

        composable(Route.FriendRequests.path) {
            FriendRequestsScreen(onBackClick = { navController.popBackStack() })
        }

        composable(Route.SearchFriends.path) {
            SearchFriendsScreen(
                onNavigateBack = { navController.popBackStack() },
                onFriendAdded = {},
                onNavigateToFriendRequests = { navController.navigate(Route.FriendRequests.path) }
            )
        }

        composable(Route.CreateGroup.path) {
            CreateGroupScreen(
                onGroupCreated = { groupId ->
                    if (!blockGroupAction()) {
                        navController.popBackStack()
                        navController.navigate(Route.GroupChat.createRoute(groupId))
                    }
                },
                onCancel = { navController.popBackStack() }
            )
        }

        composable(Route.GroupChat.path, arguments = listOf(
            androidx.navigation.navArgument("groupId") { type = androidx.navigation.NavType.StringType }
        )) { backStackEntry ->
            val groupId = backStackEntry.arguments?.getString("groupId") ?: ""

            LaunchedEffect(Unit) {
                if (ServerStatusManager.isDown()) {
                    blockGroupAction()
                    navController.popBackStack(Route.Home.path, inclusive = false)
                }
            }

            GroupChatScreen(
                groupId = groupId,
                onNavigateBack = { navController.popBackStack() },
                onGroupLeft = { navController.popBackStack(Route.Home.path, inclusive = false) },
                onNavigateToSettings = { navController.navigateToGroupSettings(groupId) },
                onNavigateToInvite = { navController.navigateToGroupInvite(groupId) },
                onNavigateToStickerMaker = { id -> navController.navigate(Route.StickerMaker.createRoute(id)) }
            )
        }

        composable(Route.CreateRoom.path) {
            CreateRoomScreen(
                onRoomCreated = { navController.popBackStack() },
                onCancel = { navController.popBackStack() }
            )
        }

        composable(Route.GroupVoting.path) { backStackEntry ->
            val groupId = backStackEntry.arguments?.getString("groupId") ?: ""
            GroupVotingScreen(groupId = groupId, onBackClick = { navController.popBackStack() })
        }

        composable(Route.GroupSettings.path) { backStackEntry ->
            val groupId = backStackEntry.arguments?.getString("groupId") ?: ""
            GroupSettingsScreen(
                groupId = groupId,
                onBackClick = { navController.popBackStack() },
                onGroupUpdated = {  },
                onGroupDeleted = { navController.popBackStack(Route.Home.path, inclusive = false) },
                onGroupLeft = { navController.popBackStack(Route.Home.path, inclusive = false) },
                onNavigateToVoting = { navController.navigateToGroupVoting(groupId) }
            )
        }

        composable(Route.UserProfile.path, arguments = listOf(
            androidx.navigation.navArgument("userId") { type = androidx.navigation.NavType.StringType }
        )) { backStackEntry ->
            val userId = backStackEntry.arguments?.getString("userId") ?: ""
            PublicProfileScreen(
                userId = userId,
                onBackClick = { navController.popBackStack() },
                onSendFriendRequest = {}
            )
        }

        composable(Route.GroupInvite.path, arguments = listOf(
            androidx.navigation.navArgument("groupId") { type = androidx.navigation.NavType.StringType }
        )) { backStackEntry ->
            val groupId = backStackEntry.arguments?.getString("groupId") ?: ""
            val context = LocalContext.current
            val apiService = remember { com.freetime.app.api.FreeTimeApiService(context) }
            var groupName by remember { mutableStateOf("") }
            var isAdmin by remember { mutableStateOf(false) }

            LaunchedEffect(groupId) {
                apiService.getGroupDetails(groupId).onSuccess { g ->
                    groupName = g.name
                    val me = apiService.getCurrentUserId()
                    isAdmin = g.admins.contains(me) || g.adminIds.contains(me) || g.creatorId == me
                }
            }

            GroupMemberInviteScreen(
                groupId = groupId,
                groupName = groupName,
                isAdmin = isAdmin,
                onBackClick = { navController.popBackStack() },
                onInviteComplete = { navController.popBackStack() }
            )
        }

        composable(Route.RoomAdmin.path, arguments = listOf(
            androidx.navigation.navArgument("channelId") { type = androidx.navigation.NavType.StringType }
        )) { backStackEntry ->
            val roomId = backStackEntry.arguments?.getString("channelId") ?: ""
            RoomAdminPanelEnhanced(roomId = roomId, onBackClick = { navController.popBackStack() })
        }

        composable(Route.MediaList.path, arguments = listOf(
            androidx.navigation.navArgument("type") { type = androidx.navigation.NavType.StringType }
        )) {
            MediaGalleryScreen(onNavigateBack = { navController.popBackStack() })
        }

        composable(Route.RoomMessages.path, arguments = listOf(
            androidx.navigation.navArgument("channelId") { type = androidx.navigation.NavType.StringType }
        )) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Room messages coming soon", color = Color.White)
            }
        }

        composable(Route.JoinGroup.path, arguments = listOf(
            androidx.navigation.navArgument("idOrCode") { type = androidx.navigation.NavType.StringType }
        )) { backStackEntry ->
            val idOrCode = backStackEntry.arguments?.getString("idOrCode") ?: ""
            JoinGroupRedirectScreen(
                idOrCode = idOrCode,
                onNavigateToGroup = { groupId ->
                    if (blockGroupAction()) return@JoinGroupRedirectScreen
                    navController.navigate(Route.GroupChat.createRoute(groupId)) {
                        popUpTo(Route.JoinGroup.path) { inclusive = true }
                    }
                },
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable(Route.JoinGroupByCode.path) {
            JoinGroupByCodeScreen(
                onNavigateBack = { navController.popBackStack() },
                onGroupJoined = { groupId ->
                    if (blockGroupAction()) return@JoinGroupByCodeScreen
                    navController.navigate(Route.GroupChat.createRoute(groupId)) {
                        popUpTo(Route.JoinGroupByCode.path) { inclusive = true }
                    }
                }
            )
        }
    }
}

fun NavHostController.navigateToUserProfile(userId: String) {
    navigate(Route.UserProfile.createRoute(userId))
}

fun NavHostController.navigateToGroupVoting(groupId: String) {
    navigate(Route.GroupVoting.createRoute(groupId))
}

fun NavHostController.navigateToGroupSettings(groupId: String) {
    navigate(Route.GroupSettings.createRoute(groupId))
}

fun NavHostController.navigateToGroupInvite(groupId: String) {
    navigate(Route.GroupInvite.createRoute(groupId))
}
