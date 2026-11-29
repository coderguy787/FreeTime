package com.freetime.app.integration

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
import com.freetime.app.viewmodel.RoomViewModel
import com.freetime.app.testutil.TestDataFactory

// room management flow tests
class RoomManagementIntegrationTest {
    // livedata runs synchronously here
    @get:Rule
    val instantExecutorRule = InstantTaskExecutorRule()

    @Mock
    private lateinit var mockRoomRepository: RoomRepository

    @Mock
    private lateinit var mockWebSocketRepository: WebSocketEventRepository

    private lateinit var roomViewModel: RoomViewModel

    private val testRoomId = "room_123"

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        roomViewModel = RoomViewModel(
            roomRepository = mockRoomRepository,
            webSocketRepository = mockWebSocketRepository
        )
    }

    @Test
    fun testCompleteRoomSetupAndManagementWorkflow() {
        val room = TestDataFactory.createTestRoom(
            id = testRoomId,
            name = "Development Team",
            memberCount = 10,
            isPrivate = false
        )

        val members = TestDataFactory.createMultipleRoomMembers(
            count = 10,
            moderatorCount = 2
        )

        whenever(mockRoomRepository.getRoom(testRoomId))
            .thenReturn(room)
        whenever(mockRoomRepository.getRoomMembers(testRoomId))
            .thenReturn(members)

        roomViewModel.loadRoom(testRoomId)

        assertEquals(room, roomViewModel.currentRoom.value)

        roomViewModel.loadRoomMembers(testRoomId)

        assertEquals(10, roomViewModel.roomMembers.value?.size)

        val moderators = roomViewModel.roomMembers.value?.filter { it.role == "moderator" }
        assertEquals(2, moderators?.size)
    }

    @Test
    fun testMemberPromotionWorkflow() {
        val members = TestDataFactory.createMultipleRoomMembers(count = 5, moderatorCount = 1)
        val memberToPromote = members[2]

        whenever(mockRoomRepository.getRoomMembers(testRoomId))
            .thenReturn(members)
        roomViewModel.loadRoomMembers(testRoomId)

        assertEquals("member", memberToPromote.role)

        val promotedMember = memberToPromote.copy(role = "moderator")
        val updatedMembers = members.map {
            if (it.userId == memberToPromote.userId) promotedMember else it
        }

        whenever(mockRoomRepository.promoteMember(testRoomId, memberToPromote.userId))
            .thenReturn(Unit)
        whenever(mockRoomRepository.getRoomMembers(testRoomId))
            .thenReturn(updatedMembers)

        roomViewModel.promoteMember(testRoomId, memberToPromote.userId)

        verify(mockRoomRepository).promoteMember(testRoomId, memberToPromote.userId)
    }

    @Test
    fun testMemberDemotionWorkflow() {
        val members = TestDataFactory.createMultipleRoomMembers(count = 5, moderatorCount = 2)
        val moderatorToDemote = members.first { it.role == "moderator" }

        val demotedMember = moderatorToDemote.copy(role = "member")
        val updatedMembers = members.map {
            if (it.userId == moderatorToDemote.userId) demotedMember else it
        }

        whenever(mockRoomRepository.demoteMember(testRoomId, moderatorToDemote.userId))
            .thenReturn(Unit)
        whenever(mockRoomRepository.getRoomMembers(testRoomId))
            .thenReturn(updatedMembers)

        roomViewModel.demoteMember(testRoomId, moderatorToDemote.userId)

        verify(mockRoomRepository).demoteMember(testRoomId, moderatorToDemote.userId)
    }

    @Test
    fun testMuteAndUnmuteMemberWorkflow() {
        val members = TestDataFactory.createMultipleRoomMembers(10)
        val memberToMute = members[0]

        whenever(mockRoomRepository.getRoomMembers(testRoomId))
            .thenReturn(members)

        val mutedMember = memberToMute.copy(isMuted = true)
        val updatedMembersAfterMute = members.map {
            if (it.userId == memberToMute.userId) mutedMember else it
        }

        whenever(mockRoomRepository.muteMember(testRoomId, memberToMute.userId))
            .thenReturn(Unit)
        whenever(mockRoomRepository.getRoomMembers(testRoomId))
            .thenReturn(updatedMembersAfterMute)

        roomViewModel.muteMember(testRoomId, memberToMute.userId)

        verify(mockRoomRepository).muteMember(testRoomId, memberToMute.userId)

        val unmutedMember = mutedMember.copy(isMuted = false)
        val updatedMembersAfterUnmute = updatedMembersAfterMute.map {
            if (it.userId == memberToMute.userId) unmutedMember else it
        }

        whenever(mockRoomRepository.unmuteMember(testRoomId, memberToMute.userId))
            .thenReturn(Unit)
        whenever(mockRoomRepository.getRoomMembers(testRoomId))
            .thenReturn(updatedMembersAfterUnmute)

        roomViewModel.muteMember(testRoomId, memberToMute.userId)

        verify(mockRoomRepository).unmuteMember(testRoomId, memberToMute.userId)
    }

    @Test
    fun testRemoveMemberWorkflow() {
        val members = TestDataFactory.createMultipleRoomMembers(10)
        val memberToRemove = members[5]

        whenever(mockRoomRepository.getRoomMembers(testRoomId))
            .thenReturn(members)

        val updatedMembers = members.filter { it.userId != memberToRemove.userId }

        whenever(mockRoomRepository.removeMember(testRoomId, memberToRemove.userId))
            .thenReturn(Unit)
        whenever(mockRoomRepository.getRoomMembers(testRoomId))
            .thenReturn(updatedMembers)

        roomViewModel.removeMember(testRoomId, memberToRemove.userId)

        verify(mockRoomRepository).removeMember(testRoomId, memberToRemove.userId)
        assertEquals(9, updatedMembers.size)
    }

    @Test
    fun testRoomPrivacyToggleWorkflow() {
        var room = TestDataFactory.createTestRoom(
            id = testRoomId,
            isPrivate = false
        )

        whenever(mockRoomRepository.getRoom(testRoomId))
            .thenReturn(room)

        val privateRoom = room.copy(isPrivate = true)

        whenever(mockRoomRepository.updateRoomPrivacy(testRoomId, true))
            .thenReturn(Unit)
        whenever(mockRoomRepository.getRoom(testRoomId))
            .thenReturn(privateRoom)

        roomViewModel.updateRoomPrivacy(testRoomId, true)

        verify(mockRoomRepository).updateRoomPrivacy(testRoomId, true)

        val publicRoom = room.copy(isPrivate = false)

        whenever(mockRoomRepository.updateRoomPrivacy(testRoomId, false))
            .thenReturn(Unit)
        whenever(mockRoomRepository.getRoom(testRoomId))
            .thenReturn(publicRoom)

        roomViewModel.updateRoomPrivacy(testRoomId, false)

        verify(mockRoomRepository).updateRoomPrivacy(testRoomId, false)
    }

    @Test
    fun testMemberCategorization() {
        val moderators = TestDataFactory.createModerators(3)
        val mutedMembers = TestDataFactory.createMutedMembers(5)
        val activeMembers = TestDataFactory.createActiveFriends(10).map { friend ->
            TestDataFactory.createTestRoomMember(
                userId = friend.id,
                username = friend.username,
                role = "member"
            )
        }
        val inactiveMembers = (1..5).map { i ->
            TestDataFactory.createTestRoomMember(
                userId = "inactive_$i",
                username = "inactive_$i",
                isActive = false
            )
        }

        val allMembers = moderators + mutedMembers + activeMembers + inactiveMembers

        val categorizedModerators = allMembers.filter { it.role == "moderator" }
        val categorizedMutedMembers = allMembers.filter { it.isMuted }
        val categorizedActiveMembers = allMembers.filter { it.isActive }
        val categorizedInactiveMembers = allMembers.filter { !it.isActive }

        assertEquals(3, categorizedModerators.size)
        assertTrue(categorizedMutedMembers.size > 0)
        assertTrue(categorizedActiveMembers.size > 0)
        assertEquals(5, categorizedInactiveMembers.size)
    }

    @Test
    fun testBulkMemberOperations() {
        val members = TestDataFactory.createMultipleRoomMembers(20, moderatorCount = 2)

        val membersToMute = members.take(5)
        membersToMute.forEach { member ->
            whenever(mockRoomRepository.muteMember(testRoomId, member.userId))
                .thenReturn(Unit)
        }

        membersToMute.forEach { member ->
            roomViewModel.muteMember(testRoomId, member.userId)
        }

        membersToMute.forEach { member ->
            verify(mockRoomRepository).muteMember(testRoomId, member.userId)
        }
    }

    @Test
    fun testRealTimeMemberStatusUpdates() {
        val members = TestDataFactory.createMultipleRoomMembers(5)

        whenever(mockRoomRepository.getRoomMembers(testRoomId))
            .thenReturn(members)

        roomViewModel.loadRoomMembers(testRoomId)

        assertEquals(5, roomViewModel.roomMembers.value?.size)

        val updatedMembers = members.map { member ->
            if (member.isActive) member.copy(isActive = false) else member
        }

        roomViewModel.onMemberStatusChanged(updatedMembers)

        val inactiveMembers = roomViewModel.roomMembers.value?.filter { !it.isActive }
        assertTrue((inactiveMembers?.size ?: 0) > 0)
    }

    @Test
    fun testPermissionDeniedErrorHandling() {
        val targetMember = TestDataFactory.createTestRoomMember(
            userId = "other_user",
            username = "other_user"
        )

        whenever(mockRoomRepository.promoteMember(testRoomId, targetMember.userId))
            .thenThrow(RuntimeException("Permission denied"))

        roomViewModel.promoteMember(testRoomId, targetMember.userId)

        assertNotNull(roomViewModel.errorMessage.value)
        assertTrue(roomViewModel.errorMessage.value?.contains("Permission") ?: false)
    }

    @Test
    fun testMemberNotFoundErrorHandling() {
        whenever(mockRoomRepository.muteMember(testRoomId, "non_existent_user"))
            .thenThrow(RuntimeException("Member not found"))

        roomViewModel.muteMember(testRoomId, "non_existent_user")

        assertNotNull(roomViewModel.errorMessage.value)
    }
}
