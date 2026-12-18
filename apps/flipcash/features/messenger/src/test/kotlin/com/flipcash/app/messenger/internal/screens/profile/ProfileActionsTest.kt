package com.flipcash.app.messenger.internal.screens.profile

import com.flipcash.features.messenger.R
import com.flipcash.services.models.chat.ChatId
import com.getcode.opencode.model.financial.Fiat
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProfileActionsTest {

    private val fee = Fiat(1.0)

    // -- resolvePinnedAction --

    @Test
    fun `your own profile has no pinned action`() {
        assertNull(resolvePinnedAction(isSelf = true, isBlocked = false, dmExists = false, fee = fee))
        assertNull(resolvePinnedAction(isSelf = true, isBlocked = true, dmExists = true, fee = fee))
    }

    @Test
    fun `blocked wins over an existing DM`() {
        assertEquals(
            ProfilePinnedAction.Unblock,
            resolvePinnedAction(isSelf = false, isBlocked = true, dmExists = true, fee = fee),
        )
    }

    @Test
    fun `blocked with no DM is still unblock`() {
        assertEquals(
            ProfilePinnedAction.Unblock,
            resolvePinnedAction(isSelf = false, isBlocked = true, dmExists = false, fee = null),
        )
    }

    @Test
    fun `an existing DM opens the chat`() {
        assertEquals(
            ProfilePinnedAction.OpenChat,
            resolvePinnedAction(isSelf = false, isBlocked = false, dmExists = true, fee = fee),
        )
    }

    @Test
    fun `no DM starts chatting with the fee`() {
        assertEquals(
            ProfilePinnedAction.StartChatting(fee),
            resolvePinnedAction(isSelf = false, isBlocked = false, dmExists = false, fee = fee),
        )
    }

    @Test
    fun `no DM and the fee still loading pins nothing`() {
        assertNull(resolvePinnedAction(isSelf = false, isBlocked = false, dmExists = false, fee = null))
    }

    @Test
    fun `an existing DM or a block does not wait for the fee`() {
        assertEquals(
            ProfilePinnedAction.OpenChat,
            resolvePinnedAction(isSelf = false, isBlocked = false, dmExists = true, fee = null),
        )
        assertEquals(
            ProfilePinnedAction.Unblock,
            resolvePinnedAction(isSelf = false, isBlocked = true, dmExists = false, fee = null),
        )
    }

    // -- profileMenuItems --

    @Test
    fun `blocked menu is report then unblock, with or without a DM`() {
        val expected = listOf(ChatProfileAction.Report, ChatProfileAction.Unblock)
        assertEquals(expected, profileMenuItems(isBlocked = true, hasEncryptedDm = true))
        assertEquals(expected, profileMenuItems(isBlocked = true, hasEncryptedDm = false))
    }

    @Test
    fun `an encrypted DM leads with Encryption and has no Mute row`() {
        assertEquals(
            listOf(ChatProfileAction.Encryption, ChatProfileAction.Report, ChatProfileAction.Block),
            profileMenuItems(isBlocked = false, hasEncryptedDm = true),
        )
    }

    @Test
    fun `without an encrypted DM the menu has only Report and Block`() {
        assertEquals(
            listOf(ChatProfileAction.Report, ChatProfileAction.Block),
            profileMenuItems(isBlocked = false, hasEncryptedDm = false),
        )
    }

    @Test
    fun `report, block and remove are destructive, restrict, encryption and unblock are not`() {
        assertTrue(ChatProfileAction.Report.isDestructive)
        assertTrue(ChatProfileAction.Block.isDestructive)
        assertTrue(ChatProfileAction.Remove.isDestructive)
        assertFalse(ChatProfileAction.Silence.isDestructive)
        assertFalse(ChatProfileAction.Encryption.isDestructive)
        assertEquals(R.string.title_encryption, ChatProfileAction.Encryption.labelRes())
        assertFalse(ChatProfileAction.Unblock.isDestructive)
    }

    @Test
    fun `a host sees silence and remove as their own section after block`() {
        val group = profileGroup(canSilence = true, canBan = true)
        assertEquals(
            listOf(
                ChatProfileAction.Report, ChatProfileAction.Block,
                ChatProfileAction.Silence, ChatProfileAction.Remove,
            ),
            profileMenuItems(isBlocked = false, hasEncryptedDm = false, group = group, userId = member),
        )
    }

    @Test
    fun `each moderation row follows its own flag`() {
        assertEquals(
            listOf(ChatProfileAction.Report, ChatProfileAction.Block, ChatProfileAction.Silence),
            profileMenuItems(false, false, profileGroup(canSilence = true, canBan = false), member),
        )
        assertEquals(
            listOf(ChatProfileAction.Report, ChatProfileAction.Block, ChatProfileAction.Remove),
            profileMenuItems(false, false, profileGroup(canSilence = false, canBan = true), member),
        )
    }

    @Test
    fun `the creator is never offered silence or remove`() {
        assertEquals(
            listOf(ChatProfileAction.Report, ChatProfileAction.Block),
            profileMenuItems(false, false, profileGroup(canSilence = true, canBan = true), creator),
        )
    }

    @Test
    fun `outside a group there is no moderation section`() {
        assertEquals(
            listOf(ChatProfileAction.Report, ChatProfileAction.Block),
            profileMenuItems(false, false, group = null, userId = member),
        )
    }

    private val member = listOf<Byte>(9)
    private val creator = listOf<Byte>(7)

    private fun profileGroup(canSilence: Boolean, canBan: Boolean) = ProfileGroup(
        chatId = ChatId(List(16) { 2.toByte() }),
        title = "Jeffy",
        creatorId = creator,
        canSilence = canSilence,
        canBan = canBan,
    )

    // -- opensChatUnderneath --

    private val dm = ChatId(List(16) { 1.toByte() })
    private val group = ChatId(List(16) { 2.toByte() })

    @Test
    fun `open chat is left off when the DM is the chat underneath`() {
        assertTrue(ProfilePinnedAction.OpenChat.opensChatUnderneath(dmChatId = dm, chatUnderneath = dm))
    }

    @Test
    fun `open chat stays when the chat underneath is another chat`() {
        assertFalse(ProfilePinnedAction.OpenChat.opensChatUnderneath(dmChatId = dm, chatUnderneath = group))
    }

    @Test
    fun `open chat stays with no chat underneath`() {
        assertFalse(ProfilePinnedAction.OpenChat.opensChatUnderneath(dmChatId = dm, chatUnderneath = null))
        assertFalse(ProfilePinnedAction.OpenChat.opensChatUnderneath(dmChatId = null, chatUnderneath = null))
    }

    @Test
    fun `only open chat is ever left off`() {
        assertFalse(ProfilePinnedAction.Unblock.opensChatUnderneath(dmChatId = dm, chatUnderneath = dm))
        assertFalse(ProfilePinnedAction.OpeningChat.opensChatUnderneath(dmChatId = dm, chatUnderneath = dm))
    }

    // -- labelRes --

    @Test
    fun `the pinned button names what it does`() {
        assertEquals(R.string.action_unblock, ProfilePinnedAction.Unblock.labelRes())
        assertEquals(R.string.action_openChat, ProfilePinnedAction.OpenChat.labelRes())
    }

    @Test
    fun `start chatting names the price`() {
        assertEquals(
            R.string.action_sendToStartChatting,
            ProfilePinnedAction.StartChatting(fee).labelRes(),
        )
    }
}
