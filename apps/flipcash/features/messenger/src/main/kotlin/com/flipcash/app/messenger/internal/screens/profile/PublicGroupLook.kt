package com.flipcash.app.messenger.internal.screens.profile

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.dp
import com.flipcash.services.models.chat.MediaItem
import com.flipcash.shared.common.ui.BlurHash
import com.getcode.theme.bleed.BleedSettings

/** The numbers of the public group profile's cover-coloured page; iOS's `PublicGroupLook`, baked. */
internal object PublicGroupLook {

    /** The palette's inputs: iOS's saturation 1.2, lightness 0.10 and pull 0.6, the engine's defaults. */
    val Settings: BleedSettings = BleedSettings.Default

    /** The length of the melt from the cover into the page. */
    val FadeHeight = 214.dp

    /** The cover's height from the top of the screen, under the status and top app bars. */
    val CoverHeight = 320.dp

    /** How far below the top app bar's bottom edge the identity (the avatar onward) starts. */
    val ContentOffset = 4.dp

    /** The group's avatar. */
    val AvatarSize = 72.dp

    /** The ring of page colour around the avatar, which keeps it apart from the cover behind it. */
    val AvatarRing = 3.dp

    /** The corner radius of every box: the requirement tiles and the pulse card. */
    val CardRadius = 24.dp

    /** The padding inside every box. */
    val CardPadding = 16.dp

    /** The space above and below the hairline in a box. */
    val DividerGap = 12.dp

    /** The gap from the pulse card's facepile to its headline. */
    val FacepileToHeadline = 12.dp

    /** The gap from the pulse card's headline to its meta line. */
    val HeadlineToMeta = 2.dp

    /** The gap between boxes, stacked and side by side. */
    val CardGap = 12.dp

    /** The gap from the last element of the identity to the first box. */
    val IdentityToCards = 40.dp

    /** The margin the page's content sits inside, on each side. */
    val SideMargin = 20.dp

    /** The gap from the avatar to the name. */
    val AvatarToName = 12.dp

    /** The gap from the name to the member count. */
    val NameToMeta = 4.dp

    /** The gap from the member count to the bio. */
    val MetaToBio = 8.dp

    /** The gap from the last text of the identity to the Share and Edit pills. */
    val BioToActions = 16.dp

    /** The space under the last box, above the pinned bar's clearance. */
    val BottomPadding = 24.dp

    /** The side inset of the pinned Open Chat, as iOS's `PublicGroupCapsuleButtonStyle.sideInset`. */
    val PinnedSideInset = 32.dp

    /** The pinned bar's space above its button, and the band over it in which the page fades in. */
    val PinnedTop = 12.dp
    val PinnedFade = 40.dp

    /** Where the glow behind the identity centres when the page is coloured from the avatar, as a fraction of the cover. */
    val GlowCenter = Offset(0.15f, 0.5f)

    /** The radius of that glow. */
    val GlowRadius = 300.dp

    /** The outline every box is drawn with. */
    val CardShape = RoundedCornerShape(CardRadius)
}

/** The image a public group's page is coloured from, and whether it is drawn as the cover. */
internal data class PublicGroupBleedSource(
    /** Identifies the image's pixels for the colour cache. */
    val key: String,
    val image: ImageBitmap,
    val kind: Kind,
    /** Whether [image] is a decoded BlurHash, small enough to read on the first frame. */
    val isBlurHash: Boolean,
) {
    enum class Kind {
        /** The group's cover, drawn at the top of the page. */
        Cover,

        /** The group's avatar, which colours the page but is not drawn as a cover. */
        Avatar,
    }

    companion object {
        /**
         * The best image there is: the cover's pixels, the cover's BlurHash, then the avatar's
         * pixels or BlurHash; null when the group has none of them. The pixels are whatever the
         * cover and avatar have loaded so far.
         */
        fun resolve(
            cover: MediaItem?,
            coverImage: ImageBitmap?,
            coverHash: ImageBitmap?,
            avatar: MediaItem?,
            avatarImage: ImageBitmap?,
            avatarHash: ImageBitmap?,
        ): PublicGroupBleedSource? {
            if (cover != null) {
                if (coverImage != null) return PublicGroupBleedSource("cover-${cover.key}", coverImage, Kind.Cover, false)
                if (coverHash != null) return PublicGroupBleedSource("cover-hash-${cover.blurhash()}", coverHash, Kind.Cover, true)
            }
            if (avatar != null) {
                if (avatarImage != null) return PublicGroupBleedSource("avatar-${avatar.key}", avatarImage, Kind.Avatar, false)
                if (avatarHash != null) return PublicGroupBleedSource("avatar-hash-${avatar.blurhash()}", avatarHash, Kind.Avatar, true)
            }
            return null
        }

        private val MediaItem.key: String
            get() = cacheKeyForSize(Int.MAX_VALUE) ?: hashCode().toString()
    }
}

/** [PublicGroupBleedSource.resolve], decoding the BlurHashes once per picture. */
@Composable
internal fun rememberPublicGroupBleedSource(
    cover: MediaItem?,
    coverImage: ImageBitmap?,
    avatar: MediaItem?,
    avatarImage: ImageBitmap?,
): PublicGroupBleedSource? {
    val coverHash = remember(cover) { cover?.blurhash()?.let { BlurHash.decodeImage(it, HashSize, HashSize) } }
    val avatarHash = remember(avatar) { avatar?.blurhash()?.let { BlurHash.decodeImage(it, HashSize, HashSize) } }
    return remember(cover, coverImage, coverHash, avatar, avatarImage, avatarHash) {
        PublicGroupBleedSource.resolve(cover, coverImage, coverHash, avatar, avatarImage, avatarHash)
    }
}

/** A BlurHash decoded this small still carries every colour its few components hold. */
private const val HashSize = 32
