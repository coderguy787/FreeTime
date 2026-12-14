package com.freetime.app.viewmodel

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.freetime.app.data.models.RoomMember
import com.freetime.app.data.models.Room
import com.freetime.app.data.models.GroupVote
import com.freetime.app.data.models.VoteOption
import com.freetime.app.data.models.MediaEntity
import com.freetime.app.data.repository.WebSocketEventRepository
import com.freetime.app.data.repository.FriendSystemRepository
import com.freetime.app.data.repository.GroupVotingRepository
import com.freetime.app.data.repository.RoomRepository
import com.freetime.app.data.repository.FriendRequest
import com.freetime.app.data.repository.Friend
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

class FriendViewModel(
    private val friendRepository: FriendSystemRepository,
    private val webSocketRepository: WebSocketEventRepository
) : ViewModel() {
    private val _incomingFriendRequests = MutableLiveData<List<FriendRequest>>(emptyList())
    val incomingFriendRequests: LiveData<List<FriendRequest>> = _incomingFriendRequests

    private val _outgoingFriendRequests = MutableLiveData<List<FriendRequest>>(emptyList())
    val outgoingFriendRequests: LiveData<List<FriendRequest>> = _outgoingFriendRequests

    private val _friends = MutableLiveData<List<Friend>>(emptyList())
    val friends: LiveData<List<Friend>> = _friends

    private val _isLoading = MutableLiveData(false)
    val isLoading: LiveData<Boolean> = _isLoading

    private val _errorMessage = MutableLiveData<String?>(null)
    val errorMessage: LiveData<String?> = _errorMessage

    init {
        setupWebSocketListeners()
    }

    fun loadFriendRequests() {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val incoming = friendRepository.getIncomingRequests()
                val outgoing = friendRepository.getOutgoingRequests()
                val friendsList = friendRepository.getFriends()

                _incomingFriendRequests.value = incoming
                _outgoingFriendRequests.value = outgoing
                _friends.value = friendsList
            } catch (e: Exception) {
                _errorMessage.value = "Failed to load requests: ${e.message}"
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun acceptFriendRequest(requestId: String) {
        viewModelScope.launch {
            try {
                friendRepository.acceptFriendRequest(requestId)
                loadFriendRequests()
            } catch (e: Exception) {
                _errorMessage.value = "Failed to accept request: ${e.message}"
            }
        }
    }

    fun rejectFriendRequest(requestId: String) {
        viewModelScope.launch {
            try {
                friendRepository.rejectFriendRequest(requestId)
                loadFriendRequests()
            } catch (e: Exception) {
                _errorMessage.value = "Failed to reject request: ${e.message}"
            }
        }
    }

    fun cancelFriendRequest(requestId: String) {
        viewModelScope.launch {
            try {
                friendRepository.cancelFriendRequest(requestId)
                loadFriendRequests()
            } catch (e: Exception) {
                _errorMessage.value = "Failed to cancel request: ${e.message}"
            }
        }
    }

    private fun setupWebSocketListeners() {
        viewModelScope.launch {
            // reload lists on websocket events
            webSocketRepository.friendRequestReceived.observeForever { _event ->
                loadFriendRequests()
            }

            webSocketRepository.friendRequestAccepted.observeForever { _event ->
                loadFriendRequests()
            }

            webSocketRepository.friendRequestRejected.observeForever { _event ->
                loadFriendRequests()
            }
        }
    }

    fun clearError() {
        _errorMessage.value = null
    }
}

class GroupVotingViewModel(
    private val votingRepository: GroupVotingRepository,
    private val webSocketRepository: WebSocketEventRepository
) : ViewModel() {
    private val _activeVotes = MutableLiveData<List<GroupVote>>(emptyList())
    val activeVotes: LiveData<List<GroupVote>> = _activeVotes

    private val _completedVotes = MutableLiveData<List<GroupVote>>(emptyList())
    val completedVotes: LiveData<List<GroupVote>> = _completedVotes

    private val _isLoading = MutableLiveData(false)
    val isLoading: LiveData<Boolean> = _isLoading

    private val _errorMessage = MutableLiveData<String?>(null)
    val errorMessage: LiveData<String?> = _errorMessage

    init {
        setupWebSocketListeners()
    }

    fun loadGroupVotes(groupId: String) {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val active = votingRepository.getActiveVotes(groupId)
                val completed = votingRepository.getCompletedVotes(groupId)

                _activeVotes.value = active
                _completedVotes.value = completed
            } catch (e: Exception) {
                _errorMessage.value = "Failed to load votes: ${e.message}"
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun castVote(voteId: String, optionId: String) {
        viewModelScope.launch {
            try {
                votingRepository.castVote(voteId, optionId)
                // group id comes from the loaded votes
                val groupId = _activeVotes.value?.firstOrNull()?.groupId ?: return@launch
                loadGroupVotes(groupId)
            } catch (e: Exception) {
                _errorMessage.value = "Failed to cast vote: ${e.message}"
            }
        }
    }

    private fun setupWebSocketListeners() {
        viewModelScope.launch {
            webSocketRepository.groupVoteInitiated.observeForever { _event ->
                val groupId = _activeVotes.value?.firstOrNull()?.groupId
                if (groupId != null) {
                    loadGroupVotes(groupId)
                }
            }

            webSocketRepository.voteCast.observeForever { _event ->
                val groupId = _activeVotes.value?.firstOrNull()?.groupId
                if (groupId != null) {
                    loadGroupVotes(groupId)
                }
            }
        }
    }

    fun clearError() {
        _errorMessage.value = null
    }
}

class RoomViewModel(
    private val roomRepository: RoomRepository,
    private val webSocketRepository: WebSocketEventRepository
) : ViewModel() {
    private val _currentRoom = MutableLiveData<Room?>()
    val currentRoom: LiveData<Room?> = _currentRoom

    private val _roomMembers = MutableLiveData<List<RoomMember>>(emptyList())
    val roomMembers: LiveData<List<RoomMember>> = _roomMembers

    private val _isLoading = MutableLiveData(false)
    val isLoading: LiveData<Boolean> = _isLoading

    private val _errorMessage = MutableLiveData<String?>(null)
    val errorMessage: LiveData<String?> = _errorMessage

    init {
        setupWebSocketListeners()
    }

    fun loadRoom(roomId: String) {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val room = roomRepository.getRoom(roomId)
                _currentRoom.value = room
            } catch (e: Exception) {
                _errorMessage.value = "Failed to load room: ${e.message}"
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun loadRoomMembers(roomId: String) {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val members = roomRepository.getRoomMembers(roomId)
                _roomMembers.value = members
            } catch (e: Exception) {
                _errorMessage.value = "Failed to load members: ${e.message}"
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun promoteMember(roomId: String, userId: String) {
        viewModelScope.launch {
            try {
                roomRepository.promoteMember(roomId, userId)
                loadRoomMembers(roomId)
            } catch (e: Exception) {
                _errorMessage.value = "Failed to promote member: ${e.message}"
            }
        }
    }

    fun demoteMember(roomId: String, userId: String) {
        viewModelScope.launch {
            try {
                roomRepository.demoteMember(roomId, userId)
                loadRoomMembers(roomId)
            } catch (e: Exception) {
                _errorMessage.value = "Failed to demote member: ${e.message}"
            }
        }
    }

    fun muteMember(roomId: String, userId: String) {
        viewModelScope.launch {
            try {
                roomRepository.muteMember(roomId, userId)
                loadRoomMembers(roomId)
            } catch (e: Exception) {
                _errorMessage.value = "Failed to mute member: ${e.message}"
            }
        }
    }

    fun unmuteMember(roomId: String, userId: String) {
        viewModelScope.launch {
            try {
                roomRepository.unmuteMember(roomId, userId)
                loadRoomMembers(roomId)
            } catch (e: Exception) {
                _errorMessage.value = "Failed to unmute member: ${e.message}"
            }
        }
    }

    fun removeMember(roomId: String, userId: String) {
        viewModelScope.launch {
            try {
                roomRepository.removeMember(roomId, userId)
                loadRoomMembers(roomId)
            } catch (e: Exception) {
                _errorMessage.value = "Failed to remove member: ${e.message}"
            }
        }
    }

    fun updateRoomPrivacy(roomId: String, isPrivate: Boolean) {
        viewModelScope.launch {
            try {
                roomRepository.updateRoomPrivacy(roomId, isPrivate)
                loadRoom(roomId)
            } catch (e: Exception) {
                _errorMessage.value = "Failed to update privacy: ${e.message}"
            }
        }
    }

    private fun setupWebSocketListeners() {
        viewModelScope.launch {
            webSocketRepository.memberPromoted.observeForever { _event ->
                val roomId = _currentRoom.value?.id ?: return@observeForever
                loadRoomMembers(roomId)
            }

            webSocketRepository.memberDemoted.observeForever { _event ->
                val roomId = _currentRoom.value?.id ?: return@observeForever
                loadRoomMembers(roomId)
            }
        }
    }

    fun clearError() {
        _errorMessage.value = null
    }

    // --- legacy names kept as deprecated aliases ---

    @Deprecated("Use currentRoom")
    val currentChannel: LiveData<Room?> get() = currentRoom

    @Deprecated("Use roomMembers")
    val channelMembers: LiveData<List<RoomMember>> get() = roomMembers

    @Deprecated("Use loadRoom()")
    fun loadChannel(roomId: String) = loadRoom(roomId)

    @Deprecated("Use loadRoomMembers()")
    fun loadChannelMembers(roomId: String) = loadRoomMembers(roomId)

    @Deprecated("Use updateRoomPrivacy()")
    fun updateChannelPrivacy(roomId: String, isPrivate: Boolean) = updateRoomPrivacy(roomId, isPrivate)
}
