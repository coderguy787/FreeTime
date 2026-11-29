package com.freetime.app.viewmodel

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertFalse
import junit.framework.TestCase.assertNotNull
import junit.framework.TestCase.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import com.freetime.app.data.models.Room
import com.freetime.app.data.models.RoomMember
import com.freetime.app.data.repository.RoomRepository
import com.freetime.app.data.repository.WebSocketEventRepository

// room viewmodel tests
class RoomViewModelTest {
    @get:Rule
    val instantExecutorRule = InstantTaskExecutorRule()

    @Mock
    private lateinit var mockRoomRepository: RoomRepository

    @Mock
    private lateinit var mockWebSocketRepository: WebSocketEventRepository

    private lateinit var viewModel: RoomViewModel

    private val testRoom = Room(
        id = "room_123",
        name = "General Discussion",
        description = "General room for everyone",
        memberCount = 50,
        createdAt = System.currentTimeMillis(),
        isPrivate = false
    )

    private val testMember1 = RoomMember(
        userId = "user_1",
        username = "alice_smith",
        role = "member",
        isMuted = false,
        isActive = true
    )

    private val testMember2 = RoomMember(
        userId = "user_2",
        username = "bob_jones",
        role = "moderator",
        isMuted = false,
        isActive = true
    )

    private val testMember3 = RoomMember(
        userId = "user_3",
        username = "charlie_brown",
        role = "member",
        isMuted = false,
        isActive = false
    )

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)

        setupMockDefaults()

        viewModel = RoomViewModel(
            roomRepository = mockRoomRepository,
            webSocketRepository = mockWebSocketRepository
        )
    }

    private fun setupMockDefaults() {
        whenever(mockRoomRepository.getRoom("room_123"))
            .thenReturn(testRoom)
        whenever(mockRoomRepository.getRoomMembers("room_123"))
            .thenReturn(emptyList())
    }

    @Test
    fun testInitialLiveDataValues() {
        assertEquals(null, viewModel.currentRoom.value)
        assertEquals(emptyList<RoomMember>(), viewModel.roomMembers.value)
        assertFalse(viewModel.isLoading.value ?: false)
        assertEquals(null, viewModel.errorMessage.value)
    }

    @Test
    fun testLiveDataNotNull() {
        assertNotNull(viewModel.currentRoom)
        assertNotNull(viewModel.roomMembers)
        assertNotNull(viewModel.isLoading)
        assertNotNull(viewModel.errorMessage)
    }

    @Test
    fun testLoadRoomSuccess() {
        whenever(mockRoomRepository.getRoom("room_123"))
            .thenReturn(testRoom)

        viewModel.loadRoom("room_123")

        assertEquals(testRoom, viewModel.currentRoom.value)
        assertFalse(viewModel.isLoading.value ?: false)
        assertEquals(null, viewModel.errorMessage.value)
    }

    @Test
    fun testLoadRoomShowsLoadingState() {
        val loadingValues = mutableListOf<Boolean>()

        viewModel.isLoading.observeForever { value ->
            loadingValues.add(value)
        }

        whenever(mockRoomRepository.getRoom("room_123"))
            .thenReturn(testRoom)

        viewModel.loadRoom("room_123")

        assertTrue(loadingValues.contains(true))
        assertEquals(false, loadingValues.last())
    }

    @Test
    fun testLoadRoomHandlesException() {
        whenever(mockRoomRepository.getRoom("room_123"))
            .thenThrow(RuntimeException("API error"))

        viewModel.loadRoom("room_123")

        assertEquals(false, viewModel.isLoading.value)
        assertNotNull(viewModel.errorMessage.value)
        assertTrue(viewModel.errorMessage.value?.contains("Failed to load room") ?: false)
    }

    @Test
    fun testLoadRoomMembersSuccess() {
        val members = listOf(testMember1, testMember2, testMember3)

        whenever(mockRoomRepository.getRoomMembers("room_123"))
            .thenReturn(members)

        viewModel.loadRoomMembers("room_123")

        assertEquals(members, viewModel.roomMembers.value)
        assertEquals(3, viewModel.roomMembers.value?.size)
    }

    @Test
    fun testLoadRoomMembersShowsLoadingState() {
        val loadingValues = mutableListOf<Boolean>()

        viewModel.isLoading.observeForever { value ->
            loadingValues.add(value)
        }

        whenever(mockRoomRepository.getRoomMembers("room_123"))
            .thenReturn(emptyList())

        viewModel.loadRoomMembers("room_123")

        assertTrue(loadingValues.contains(true))
        assertEquals(false, loadingValues.last())
    }

    @Test
    fun testLoadRoomMembersHandlesException() {
        whenever(mockRoomRepository.getRoomMembers("room_123"))
            .thenThrow(RuntimeException("Network error"))

        viewModel.loadRoomMembers("room_123")

        assertEquals(false, viewModel.isLoading.value)
        assertNotNull(viewModel.errorMessage.value)
        assertTrue(viewModel.errorMessage.value?.contains("Failed to load members") ?: false)
    }

    @Test
    fun testPromoteMemberSuccess() {
        val updatedMembers = listOf(
            testMember1.copy(role = "moderator"),
            testMember2,
            testMember3
        )

        whenever(mockRoomRepository.promoteMember("room_123", "user_1"))
            .thenReturn(Unit)
        whenever(mockRoomRepository.getRoomMembers("room_123"))
            .thenReturn(updatedMembers)

        viewModel.promoteMember("room_123", "user_1")

        verify(mockRoomRepository).promoteMember("room_123", "user_1")
    }

    @Test
    fun testPromoteMemberHandlesError() {
        whenever(mockRoomRepository.promoteMember("room_123", "user_1"))
            .thenThrow(RuntimeException("Permission denied"))

        viewModel.promoteMember("room_123", "user_1")

        assertNotNull(viewModel.errorMessage.value)
        assertTrue(viewModel.errorMessage.value?.contains("Failed to promote member") ?: false)
    }

    @Test
    fun testDemoteMemberSuccess() {
        val updatedMembers = listOf(
            testMember1,
            testMember2.copy(role = "member"),
            testMember3
        )

        whenever(mockRoomRepository.demoteMember("room_123", "user_2"))
            .thenReturn(Unit)
        whenever(mockRoomRepository.getRoomMembers("room_123"))
            .thenReturn(updatedMembers)

        viewModel.demoteMember("room_123", "user_2")

        verify(mockRoomRepository).demoteMember("room_123", "user_2")
    }

    @Test
    fun testDemoteMemberHandlesError() {
        whenever(mockRoomRepository.demoteMember("room_123", "user_2"))
            .thenThrow(RuntimeException("Cannot demote self"))

        viewModel.demoteMember("room_123", "user_2")

        assertNotNull(viewModel.errorMessage.value)
        assertTrue(viewModel.errorMessage.value?.contains("Failed to demote member") ?: false)
    }

    @Test
    fun testMuteMemberSuccess() {
        val updatedMembers = listOf(
            testMember1.copy(isMuted = true),
            testMember2,
            testMember3
        )

        whenever(mockRoomRepository.muteMember("room_123", "user_1"))
            .thenReturn(Unit)
        whenever(mockRoomRepository.getRoomMembers("room_123"))
            .thenReturn(updatedMembers)

        viewModel.muteMember("room_123", "user_1")

        verify(mockRoomRepository).muteMember("room_123", "user_1")
    }

    @Test
    fun testMuteMemberHandlesError() {
        whenever(mockRoomRepository.muteMember("room_123", "user_1"))
            .thenThrow(RuntimeException("User not found"))

        viewModel.muteMember("room_123", "user_1")

        assertNotNull(viewModel.errorMessage.value)
        assertTrue(viewModel.errorMessage.value?.contains("Failed to mute member") ?: false)
    }

    @Test
    fun testRemoveMemberSuccess() {
        val updatedMembers = listOf(
            testMember2,
            testMember3
        )

        whenever(mockRoomRepository.removeMember("room_123", "user_1"))
            .thenReturn(Unit)
        whenever(mockRoomRepository.getRoomMembers("room_123"))
            .thenReturn(updatedMembers)

        viewModel.removeMember("room_123", "user_1")

        verify(mockRoomRepository).removeMember("room_123", "user_1")
    }

    @Test
    fun testRemoveMemberHandlesError() {
        whenever(mockRoomRepository.removeMember("room_123", "user_1"))
            .thenThrow(RuntimeException("Cannot remove owner"))

        viewModel.removeMember("room_123", "user_1")

        assertNotNull(viewModel.errorMessage.value)
        assertTrue(viewModel.errorMessage.value?.contains("Failed to remove member") ?: false)
    }

    @Test
    fun testUpdateRoomPrivacySuccess() {
        val updatedRoom = testRoom.copy(isPrivate = true)

        whenever(mockRoomRepository.updateRoomPrivacy("room_123", true))
            .thenReturn(Unit)
        whenever(mockRoomRepository.getRoom("room_123"))
            .thenReturn(updatedRoom)

        viewModel.updateRoomPrivacy("room_123", true)

        verify(mockRoomRepository).updateRoomPrivacy("room_123", true)
    }

    @Test
    fun testUpdateRoomPrivacyHandlesError() {
        whenever(mockRoomRepository.updateRoomPrivacy("room_123", true))
            .thenThrow(RuntimeException("Permission denied"))

        viewModel.updateRoomPrivacy("room_123", true)

        assertNotNull(viewModel.errorMessage.value)
        assertTrue(viewModel.errorMessage.value?.contains("Failed to update privacy") ?: false)
    }

    @Test
    fun testModeratorsFiltering() {
        val members = listOf(testMember1, testMember2, testMember3)

        val moderators = members.filter { it.role == "moderator" }

        assertEquals(1, moderators.size)
        assertEquals("user_2", moderators[0].userId)
    }

    @Test
    fun testMutedMembersFiltering() {
        val members = listOf(
            testMember1.copy(isMuted = true),
            testMember2,
            testMember3.copy(isMuted = true)
        )

        val mutedMembers = members.filter { it.isMuted }

        assertEquals(2, mutedMembers.size)
    }

    @Test
    fun testActiveMemebersFiltering() {
        val members = listOf(testMember1, testMember2, testMember3)

        val activeMembers = members.filter { it.isActive }

        assertEquals(2, activeMembers.size)
    }

    @Test
    fun testClearErrorMessage() {
        viewModel.clearError()

        assertEquals(null, viewModel.errorMessage.value)
    }

    @Test
    fun testRoomProperties() {
        val room = testRoom

        assertEquals("room_123", room.id)
        assertEquals("General Discussion", room.name)
        assertEquals("General room for everyone", room.description)
        assertEquals(50, room.memberCount)
        assertEquals(false, room.isPrivate)
    }

    @Test
    fun testMultipleMembersHandling() {
        val members = (1..100).map { i ->
            testMember1.copy(
                userId = "user_$i",
                username = "user_$i",
                isActive = i % 2 == 0
            )
        }

        whenever(mockRoomRepository.getRoomMembers("room_123"))
            .thenReturn(members)

        viewModel.loadRoomMembers("room_123")

        assertEquals(100, viewModel.roomMembers.value?.size)

        val activeCount = viewModel.roomMembers.value?.count { it.isActive } ?: 0
        assertEquals(50, activeCount)
    }
}
