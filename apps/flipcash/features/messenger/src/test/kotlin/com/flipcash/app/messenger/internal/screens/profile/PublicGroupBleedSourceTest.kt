package com.flipcash.app.messenger.internal.screens.profile

import androidx.compose.ui.graphics.ImageBitmap
import com.flipcash.services.models.chat.BlobId
import com.flipcash.services.models.chat.BlobMetadata
import com.flipcash.services.models.chat.ImageMetadata
import com.flipcash.services.models.chat.MediaItem
import com.flipcash.services.models.chat.MediaItemRendition
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

/** Which picture colours the public group's page: iOS's cover → cover hash → avatar → avatar hash. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PublicGroupBleedSourceTest {

    private fun media(seed: Byte, hash: String) = MediaItem(
        listOf(
            MediaItemRendition(
                role = MediaItemRendition.Role.DISPLAY,
                blobId = BlobId(ByteArray(32) { seed }),
                blob = BlobMetadata("image/jpeg", 1, "https://example.invalid/$seed", ImageMetadata(800, 400, hash)),
            ),
        ),
    )

    private val cover = media(1, "LKO2?U%2Tw=w]~RBVZRi};RPxuwH")
    private val avatar = media(2, "L6PZfSi_.AyE_3t7t7R**0o#DgR4")
    private val coverImage = ImageBitmap(2, 2)
    private val coverHash = ImageBitmap(2, 2)
    private val avatarImage = ImageBitmap(2, 2)
    private val avatarHash = ImageBitmap(2, 2)

    @Test
    fun `the cover's pixels win, then its hash`() {
        val pixels = PublicGroupBleedSource.resolve(cover, coverImage, coverHash, avatar, avatarImage, avatarHash)!!
        assertSame(coverImage, pixels.image)
        assertEquals(PublicGroupBleedSource.Kind.Cover, pixels.kind)
        assertEquals(false, pixels.isBlurHash)

        val hash = PublicGroupBleedSource.resolve(cover, null, coverHash, avatar, avatarImage, avatarHash)!!
        assertSame(coverHash, hash.image)
        assertEquals(PublicGroupBleedSource.Kind.Cover, hash.kind)
        assertEquals(true, hash.isBlurHash)
        assertNotEquals(pixels.key, hash.key)
    }

    @Test
    fun `with no cover the avatar colours the page`() {
        val pixels = PublicGroupBleedSource.resolve(null, null, null, avatar, avatarImage, avatarHash)!!
        assertSame(avatarImage, pixels.image)
        assertEquals(PublicGroupBleedSource.Kind.Avatar, pixels.kind)

        val hash = PublicGroupBleedSource.resolve(null, null, null, avatar, null, avatarHash)!!
        assertSame(avatarHash, hash.image)
        assertEquals(true, hash.isBlurHash)
    }

    @Test
    fun `a cover still loading with no hash falls to the avatar, and nothing is null`() {
        assertEquals(
            PublicGroupBleedSource.Kind.Avatar,
            PublicGroupBleedSource.resolve(cover, null, null, avatar, avatarImage, null)?.kind,
        )
        assertNull(PublicGroupBleedSource.resolve(null, null, null, null, null, null))
    }

    @Test
    fun `a key follows the picture, so the same cover hits the same cache entry`() {
        val first = PublicGroupBleedSource.resolve(cover, coverImage, null, null, null, null)!!
        val again = PublicGroupBleedSource.resolve(media(1, "LKO2?U%2Tw=w]~RBVZRi};RPxuwH"), ImageBitmap(2, 2), null, null, null, null)!!
        val other = PublicGroupBleedSource.resolve(media(3, "LKO2?U%2Tw=w]~RBVZRi};RPxuwH"), coverImage, null, null, null, null)!!
        assertEquals(first.key, again.key)
        assertNotEquals(first.key, other.key)
    }
}
