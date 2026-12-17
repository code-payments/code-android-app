package com.flipcash.app.menu.internal

import com.flipcash.app.core.AppRoute
import com.flipcash.features.menu.R
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.MediaItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OwnProfileStateTest {

    private val reduce = MenuScreenViewModel.updateStateForEvent

    @Test
    fun `a named profile carries its joined label`() {
        val named = MenuScreenViewModel.ProfileState.Named(UserProfile.Empty, joined = "October 2026")
        val state = reduce(MenuScreenViewModel.Event.OnProfileStateChanged(named))(MenuScreenViewModel.State())
        assertEquals(named, state.profileState)
    }

    @Test
    fun `the share sheet opens only for a named profile`() {
        val userId = listOf<Byte>(1, 2, 3)
        val named = MenuScreenViewModel.ProfileState.Named(
            UserProfile.Empty.copy(displayName = "Ada", username = "ada"),
            joined = null,
        )
        assertEquals(
            AppRoute.Messaging.ShareProfileToChats(
                userId = userId,
                username = "ada",
                displayName = "Ada",
                directChatId = null,
            ),
            shareProfileRoute(named, userId),
        )
        assertNull(shareProfileRoute(named, userId = null))
        assertNull(shareProfileRoute(MenuScreenViewModel.ProfileState.Unknown, userId))
        assertNull(shareProfileRoute(MenuScreenViewModel.ProfileState.Unclaimed(placeholder = null), userId))
    }

    private val photo = MediaItem(renditions = emptyList())

    private fun named(picture: MediaItem? = null) = MenuScreenViewModel.ProfileState.Named(
        UserProfile.Empty.copy(displayName = "Ada", username = "ada", profilePicture = picture),
        joined = null,
    )

    private fun stateFor(
        profileState: MenuScreenViewModel.ProfileState,
        dismissed: Boolean = false,
    ) = MenuScreenViewModel.State(profileState = profileState, photoCardDismissed = dismissed)

    @Test
    fun `nothing resolves into a display until the profile does`() {
        assertNull(stateFor(MenuScreenViewModel.ProfileState.Unknown).display)
    }

    @Test
    fun `Edit Profile keeps its title whether or not the profile is complete`() {
        assertEquals(R.string.action_editProfile, stateFor(named()).display!!.editProfileTitle)
        assertEquals(R.string.action_editProfile, stateFor(named(photo)).display!!.editProfileTitle)
    }

    @Test
    fun `a no-name account gets the claim prompt and no Share`() {
        val display = stateFor(MenuScreenViewModel.ProfileState.Unclaimed(placeholder = null)).display!!
        assertTrue(display.showsNamePrompt)
        assertFalse(display.showsShare)
        assertFalse(display.showsPhotoCard)
        assertTrue(display.showsBadge)
    }

    @Test
    fun `the badge marks an account without a photo and goes once it has one`() {
        assertTrue(stateFor(named()).display!!.showsBadge)
        assertFalse(stateFor(named(photo)).display!!.showsBadge)
    }

    @Test
    fun `the photo card asks a named account without a photo until dismissed`() {
        assertTrue(stateFor(named()).display!!.showsPhotoCard)
        assertFalse(stateFor(named(), dismissed = true).display!!.showsPhotoCard)
        assertFalse(stateFor(named(photo)).display!!.showsPhotoCard)
    }

    @Test
    fun `a named account gets Share and no claim prompt`() {
        val display = stateFor(named()).display!!
        assertTrue(display.showsShare)
        assertFalse(display.showsNamePrompt)
    }

    @Test
    fun `the dismissal lands in state`() {
        val state = reduce(MenuScreenViewModel.Event.OnPhotoCardDismissedChanged(true))(MenuScreenViewModel.State())
        assertTrue(state.photoCardDismissed)
        val back = reduce(MenuScreenViewModel.Event.OnPhotoCardDismissedChanged(false))(state)
        assertFalse(back.photoCardDismissed)
    }
}
