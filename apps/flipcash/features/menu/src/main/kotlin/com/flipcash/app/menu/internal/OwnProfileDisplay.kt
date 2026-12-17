package com.flipcash.app.menu.internal

import androidx.annotation.StringRes
import com.flipcash.features.menu.R

/**
 * What You draws for the viewer's own profile, from three facts about it. Mirrors iOS `YouDisplay`.
 *
 * A no-name account keeps the shipped claim prompt in place of Share and the photo card (D6). The
 * camera badge marks any account without a photo; the "Add a Profile Photo" card asks only a named
 * one, until the person dismisses it on this device.
 */
internal data class OwnProfileDisplay(
    val hasDisplayName: Boolean,
    val hasPhoto: Boolean,
    val photoCardDismissed: Boolean,
) {
    /** The camera badge on the avatar, here and on the Money avatar. */
    val showsBadge: Boolean get() = !hasPhoto

    /** The dismissible "Add a Profile Photo" card under the actions. */
    val showsPhotoCard: Boolean get() = hasDisplayName && !hasPhoto && !photoCardDismissed

    /** Share Profile beside Edit Profile: a no-name account has nothing to share. */
    val showsShare: Boolean get() = hasDisplayName

    /**
     * The profile button's title: Edit Profile, in the secondary style, whether or not the photo,
     * cover and bio are set (D35). The photo card and badge do the asking.
     */
    @get:StringRes
    val editProfileTitle: Int get() = R.string.action_editProfile

    /** The shipped no-name claim prompt. */
    val showsNamePrompt: Boolean get() = !hasDisplayName
}
