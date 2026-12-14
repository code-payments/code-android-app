package com.flipcash.shared.chat

import com.flipcash.app.persistence.sources.ChatMemberDataSource
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.internal.ChatIdGenerator
import com.flipcash.shared.chat.internal.delegates.DmChatResolverDelegate
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertIs

/** A missing store answers a DM lookup with nothing, which is not the same as there being no DM. */
class DmLookupTest {

    private val memberDataSource = mockk<ChatMemberDataSource> {
        coEvery { getChatIdForUser(any(), ChatType.TIP_DM) } returns null
    }
    private val resolver = DmChatResolverDelegate(
        chatIdGenerator = ChatIdGenerator(),
        userManager = mockk<UserManager>(),
        contactDataSource = mockk(),
        memberDataSource = memberDataSource,
    )

    @Test
    fun `an empty answer from the store means there is no DM`() = runTest {
        every { memberDataSource.isAvailable } returns true

        assertIs<NoDmChatInitializedException>(resolver.getChatId(listOf<Byte>(1)).exceptionOrNull())
    }

    @Test
    fun `an empty answer without a store says nothing`() = runTest {
        every { memberDataSource.isAvailable } returns false

        assertIs<DmLookupUnavailableException>(resolver.getChatId(listOf<Byte>(1)).exceptionOrNull())
    }

    @Test
    fun `a store that goes away during the lookup says nothing`() = runTest {
        every { memberDataSource.isAvailable } returnsMany listOf(true, false)

        assertIs<DmLookupUnavailableException>(resolver.getChatId(listOf<Byte>(1)).exceptionOrNull())
    }
}
