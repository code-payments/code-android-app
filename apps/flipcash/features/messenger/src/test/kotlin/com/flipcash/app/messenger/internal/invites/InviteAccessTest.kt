package com.flipcash.app.messenger.internal.invites

import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.chat.HostInvites
import com.flipcash.shared.chat.InviteAccess
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

/** Group Info's invite routes, as the viewer's `can_invite` changes under an open page. */
@OptIn(ExperimentalCoroutinesApi::class)
class InviteAccessTest {

    private val chatId = ChatId(ByteArray(32) { 5 })
    private val granted = InviteAccessKey(chatId, localGrant = true)
    private val notGranted = InviteAccessKey(chatId, localGrant = false)

    private val held = MutableStateFlow<Map<ChatId, InviteAccess>>(emptyMap())

    /** The server's next answers, one per refresh, in order. */
    private val answers = ArrayDeque<CompletableDeferred<Result<Boolean>>>()
    private val hostInvites = mockk<HostInvites>(relaxed = true) {
        every { access } returns held
        coEvery { refreshAccess(chatId) } coAnswers {
            answers.removeFirst().await()
                .onSuccess { allowed -> held.update { it + (chatId to InviteAccess(allowed)) } }
        }
    }
    private val subject by lazy { InviteHostViewModel(hostInvites, mockk(relaxed = true)) }

    private fun serverWillSay(result: Result<Boolean>) {
        answers += CompletableDeferred(result)
    }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `direct invites wait for the server's answer`() {
        held.value = mapOf(chatId to InviteAccess(allowed = true))
        val pending = CompletableDeferred<Result<Boolean>>().also { answers += it }

        subject.resolveAccess(granted)
        assertFalse(subject.isAuthorized(granted))

        pending.complete(Result.success(true))
        assertTrue(subject.isAuthorized(granted))
    }

    @Test
    fun `a grant that arrives while the page is open is confirmed in place`() {
        serverWillSay(Result.success(false))
        subject.resolveAccess(notGranted)
        assertFalse(subject.isAuthorized(notGranted))

        serverWillSay(Result.success(true))
        subject.resolveAccess(granted)

        assertTrue(subject.isAuthorized(granted))
    }

    @Test
    fun `a revoke that arrives while the page is open ends direct invites`() {
        serverWillSay(Result.success(true))
        subject.resolveAccess(granted)
        assertTrue(subject.isAuthorized(granted))

        answers += CompletableDeferred()
        subject.resolveAccess(notGranted)

        assertFalse(subject.isAuthorized(notGranted))
    }

    @Test
    fun `a failed check after a revoke leaves the ordinary share`() {
        serverWillSay(Result.success(true))
        subject.resolveAccess(granted)

        serverWillSay(Result.failure(IOException("offline")))
        subject.resolveAccess(notGranted)

        assertFalse(subject.isAuthorized(notGranted))
    }

    @Test
    fun `a local grant alone is not a right to invite`() {
        serverWillSay(Result.success(false))

        subject.resolveAccess(granted)

        assertFalse(subject.isAuthorized(granted))
    }

    @Test
    fun `an answer for one permission state does not speak for the next`() {
        serverWillSay(Result.success(true))
        subject.resolveAccess(granted)

        assertFalse(subject.isAuthorized(notGranted))
        assertFalse(subject.isAuthorized(null))
    }
}
