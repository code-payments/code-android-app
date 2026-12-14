package com.flipcash.app.messenger.internal.screens.components

import com.flipcash.app.messenger.internal.ChatViewModel
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MentionInviteStripYieldsTest {

    private fun yields(
        state: ChatViewModel.State = ChatViewModel.State(),
        attachSurfaceOut: Boolean = false,
        trayOpen: Boolean = false,
    ) = mentionInviteStripYields(state, attachSurfaceOut, trayOpen)

    @Test
    fun `an ordinary composer keeps the strip`() {
        assertFalse(yields())
    }

    @Test
    fun `everything else that wants the composer takes its place`() {
        assertTrue(yields(ChatViewModel.State(replyingTo = mockk())), "reply")
        assertTrue(yields(ChatViewModel.State(editing = mockk())), "edit")
        assertTrue(yields(ChatViewModel.State(mentionSuggestions = listOf(mockk()))), "mention picker")
        assertTrue(yields(ChatViewModel.State(composerLink = mockk())), "link preview")
        assertTrue(yields(ChatViewModel.State(stagedPhotos = listOf(mockk()))), "staged photo")
        assertTrue(yields(attachSurfaceOut = true), "attach surface")
        assertTrue(yields(trayOpen = true), "paid tray")
    }
}
