package com.flipcash.shared.chat

import com.flipcash.services.chat.ChatKeySource
import com.flipcash.services.chat.FakeInviteCipher
import com.flipcash.services.chat.GroupKeySource
import com.flipcash.services.chat.toInviteSecretEnvelope
import com.flipcash.services.controllers.ChatController
import com.flipcash.services.models.CreateInviteError
import com.flipcash.services.models.GetChatInvitesError
import com.flipcash.services.models.RevokeInviteError
import com.flipcash.services.models.chat.InviteSecretEnvelope
import com.flipcash.shared.chat.HostInvites.Companion.isLostInviteAccess
import com.flipcash.services.models.QueryOptions
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.Invite
import com.flipcash.services.models.chat.InviteId
import com.flipcash.services.models.chat.InviteToken
import com.flipcash.services.models.chat.InvitesPage
import com.flipcash.services.models.chat.ViewerState
import com.flipcash.services.user.AccountChanged
import com.getcode.chatcipher.InviteCipher
import com.getcode.chatcipher.InviteLink
import com.getcode.ed25519kmp.KeyPair
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

class HostInvitesTest {

    private val now = Instant.fromEpochSeconds(1_800_000_000)
    private val clock = object : Clock {
        override fun now() = now
    }
    private val chatId = ChatId(ByteArray(32) { 7 })
    private val self = List(32) { 1.toByte() }
    private val other = List(32) { 2.toByte() }
    private var signedIn: List<Byte>? = self
    private var keyGate: CompletableDeferred<Unit>? = null
    private val ownKeys = KeyPair(publicKey = ByteArray(32) { 11 }, privateKey = ByteArray(64) { 12 })
    private val keys = object : ChatKeySource {
        override fun ownKeyPair() = ownKeys
        override fun ownUserId() = signedIn
        override suspend fun peerPublicKey(userId: List<Byte>) = Result.success(ByteArray(32))
    }
    private val groupKeys = GroupKeySource {
        keyGate?.await()
        Result.success(ByteArray(32) { 9 })
    }
    private val cipher = RecordingInviteCipher()
    private val chatController = mockk<ChatController>()
    private val subject = HostInvites(chatController, groupKeys, keys, cipher, clock, CoroutineScope(UnconfinedTestDispatcher() + SupervisorJob()))

    /** An invite as the server would list it, with a secret envelope this device can open. */
    private fun invite(
        secret: ByteArray,
        status: Invite.Status = Invite.Status.ACTIVE,
        createdAt: Instant = now,
        expiresAt: Instant? = null,
        createdBy: List<Byte> = self,
        openable: Boolean = true,
    ): Invite {
        val id = cipher.inviteId(secret)
        val envelope = cipher.sealInviteSecretEnvelope(
            if (openable) ownKeys else KeyPair(ByteArray(32) { 99 }, ByteArray(64)),
            secret,
            chatId.bytes,
            id,
        ).toInviteSecretEnvelope()
        return Invite(
            id = InviteId(id),
            chatId = chatId,
            createdBy = createdBy,
            maxUses = 0,
            useCount = 0,
            createdAt = createdAt,
            expiresAt = expiresAt,
            status = status,
            secretEnvelope = envelope,
        )
    }

    private fun secret(n: Int) = ByteArray(32) { (100 + n).toByte() }

    @Test
    fun `load pages to the end and keeps newest first`() = runTest {
        val older = invite(secret(1), createdAt = now - 2.days)
        val newer = invite(secret(2), createdAt = now - 1.days)
        coEvery { chatController.getChatInvites(chatId, QueryOptions()) } returns
            Result.success(InvitesPage(listOf(older), pagingToken = listOf(1), hasMore = true))
        coEvery { chatController.getChatInvites(chatId, QueryOptions(token = listOf(1))) } returns
            Result.success(InvitesPage(listOf(newer), pagingToken = null, hasMore = false))

        val list = subject.load(chatId).getOrThrow()

        assertEquals(listOf(newer.id, older.id), list.map { it.invite.id })
        assertEquals(InviteLink.url(secret(2)), list.first().url)
    }

    @Test
    fun `a page token that comes back a second time fails the load instead of asking forever`() = runTest {
        var asks = 0
        coEvery { chatController.getChatInvites(chatId, any()) } coAnswers {
            // Stops a loop that would otherwise never end, so the test fails rather than hangs.
            if (++asks > 20) throw AssertionError("asked for the same page $asks times")
            Result.success(InvitesPage(listOf(invite(secret(asks))), pagingToken = listOf(1), hasMore = true))
        }

        val loaded = subject.load(chatId)

        assertTrue(loaded.isFailure)
        // The first page, the page its token names, and no third ask for that token.
        assertEquals(2, asks)
        assertNull(subject.current(chatId))
    }

    @Test
    fun `current is the newest active link the viewer made and can open`() = runTest {
        val unopenable = invite(secret(1), createdAt = now, openable = false)
        val someoneElses = invite(secret(2), createdAt = now - 1.days, createdBy = other)
        val revoked = invite(secret(3), createdAt = now - 2.days, status = Invite.Status.REVOKED)
        val mine = invite(secret(4), createdAt = now - 3.days)
        coEvery { chatController.getChatInvites(chatId, any()) } returns
            Result.success(InvitesPage(listOf(unopenable, someoneElses, revoked, mine), null, false))

        val list = subject.load(chatId).getOrThrow()

        assertFalse(list.first().canShare)
        assertEquals(mine.id, subject.current(chatId)?.invite?.id)
    }

    @Test
    fun `create seals both envelopes and sends the token of one fresh secret`() = runTest {
        val token = slot<InviteToken>()
        coEvery {
            chatController.createInvite(chatId, capture(token), any(), any(), 0, now + 7.days)
        } answers {
            Result.success(invite(cipher.last))
        }

        val result = subject.create(chatId, InviteSettings.Default)

        val created = assertIs<InviteCreation.Created>(result).invite
        assertEquals(InviteLink.url(cipher.last), created.url)
        assertTrue(token.captured.bytes.contentEquals(cipher.inviteToken(cipher.last)))
        assertEquals(created.invite.id, subject.current(chatId)?.invite?.id)
    }

    @Test
    fun `a transport failure keeps the secret so the retry sends the same token`() = runTest {
        val tokens = mutableListOf<InviteToken>()
        coEvery { chatController.createInvite(chatId, capture(tokens), any(), any(), any(), any()) } returnsMany listOf(
            Result.failure(CreateInviteError.Other(IOException("dropped"))),
            Result.success(invite(secret(0))),
        )

        assertIs<InviteCreation.Failed>(subject.create(chatId, InviteSettings.Default))
        subject.create(chatId, InviteSettings.Default)

        assertEquals(tokens[0], tokens[1])
    }

    @Test
    fun `an answered refusal drops the secret`() = runTest {
        val tokens = mutableListOf<InviteToken>()
        coEvery { chatController.createInvite(chatId, capture(tokens), any(), any(), any(), any()) } returns
            Result.failure(CreateInviteError.TooManyInvites())

        assertEquals(InviteCreation.TooMany, subject.create(chatId, InviteSettings.Default))
        subject.create(chatId, InviteSettings.Default)

        assertTrue(tokens[0] != tokens[1])
    }

    @Test
    fun `denied means not available and is not retried`() = runTest {
        coEvery { chatController.createInvite(chatId, any(), any(), any(), any(), any()) } returns
            Result.failure(CreateInviteError.Denied())

        assertEquals(InviteCreation.NotAvailable, subject.create(chatId, InviteSettings.Default))
        coVerify(exactly = 1) { chatController.createInvite(chatId, any(), any(), any(), any(), any()) }
    }

    @Test
    fun `invalid signature fails without retry`() = runTest {
        coEvery { chatController.createInvite(chatId, any(), any(), any(), any(), any()) } returns
            Result.failure(CreateInviteError.InvalidSignature())

        val failed = assertIs<InviteCreation.Failed>(subject.create(chatId, InviteSettings.Default))
        assertIs<CreateInviteError.InvalidSignature>(failed.cause)
        coVerify(exactly = 1) { chatController.createInvite(chatId, any(), any(), any(), any(), any()) }
    }

    @Test
    fun `an OK that is no longer active retries once with a new secret`() = runTest {
        val tokens = mutableListOf<InviteToken>()
        coEvery { chatController.createInvite(chatId, capture(tokens), any(), any(), any(), any()) } answers {
            val status = if (tokens.size == 1) Invite.Status.EXHAUSTED else Invite.Status.ACTIVE
            Result.success(invite(cipher.last, status = status))
        }

        assertIs<InviteCreation.Created>(subject.create(chatId, InviteSettings.Default))
        assertEquals(2, tokens.size)
        assertTrue(tokens[0] != tokens[1])
    }

    @Test
    fun `a refused expiry is retried once at the next shorter preset`() = runTest {
        val expiries = mutableListOf<Instant?>()
        coEvery { chatController.createInvite(chatId, any(), any(), any(), any(), captureNullable(expiries)) } answers {
            if (expiries.size == 1) Result.failure(CreateInviteError.InvalidExpiresAt())
            else Result.success(invite(cipher.last))
        }

        subject.create(chatId, InviteSettings(InviteExpiry.Never, InviteUses.NoLimit))

        assertEquals(listOf(null, now + 30.days), expiries)
    }

    @Test
    fun `a refused expiry that is refused again fails with the expiry error`() = runTest {
        coEvery { chatController.createInvite(chatId, any(), any(), any(), any(), any()) } returns
            Result.failure(CreateInviteError.InvalidExpiresAt())

        val failed = assertIs<InviteCreation.Failed>(
            subject.create(chatId, InviteSettings(InviteExpiry.Never, InviteUses.NoLimit))
        )
        assertIs<CreateInviteError.InvalidExpiresAt>(failed.cause)
        coVerify(exactly = 2) { chatController.createInvite(chatId, any(), any(), any(), any(), any()) }
    }

    @Test
    fun `the shortest expiry has nothing shorter to retry at`() = runTest {
        coEvery { chatController.createInvite(chatId, any(), any(), any(), any(), any()) } returns
            Result.failure(CreateInviteError.InvalidExpiresAt())

        assertIs<InviteCreation.Failed>(subject.create(chatId, InviteSettings(InviteExpiry.OneDay, InviteUses.NoLimit)))
        coVerify(exactly = 1) { chatController.createInvite(chatId, any(), any(), any(), any(), any()) }
    }

    @Test
    fun `an envelope that opens to another invite's secret gives no link`() = runTest {
        val real = invite(secret(1))
        // Sealed under this invite's id but holding a different secret, so it opens and then fails the id check.
        val id = real.id.bytes
        val forged = real.copy(
            secretEnvelope = cipher.sealInviteSecretEnvelope(ownKeys, secret(2), chatId.bytes, id)
                .toInviteSecretEnvelope(),
        )
        coEvery { chatController.getChatInvites(chatId, any()) } returns
            Result.success(InvitesPage(listOf(forged), null, false))

        val item = subject.load(chatId).getOrThrow().single()

        assertNull(item.url)
        assertFalse(item.canShare)
        assertNull(subject.current(chatId))
    }

    @Test
    fun `an envelope with an unsupported scheme gives no link`() = runTest {
        val real = invite(secret(1))
        val old = real.secretEnvelope!!
        val odd = real.copy(secretEnvelope = InviteSecretEnvelope(99, old.nonce, old.ciphertext))
        coEvery { chatController.getChatInvites(chatId, any()) } returns
            Result.success(InvitesPage(listOf(odd), null, false))

        val item = subject.load(chatId).getOrThrow().single()

        assertNull(item.url)
        assertFalse(item.canShare)
        assertNull(subject.current(chatId))
    }

    @Test
    fun `currentOrCreate reuses an existing link without calling createInvite`() = runTest {
        val mine = invite(secret(1))
        coEvery { chatController.getChatInvites(chatId, any()) } returns Result.success(InvitesPage(listOf(mine), null, false))
        subject.load(chatId)

        val result = assertIs<InviteCreation.Created>(subject.currentOrCreate(chatId))

        assertEquals(mine.id, result.invite.invite.id)
        coVerify(exactly = 0) { chatController.createInvite(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `two currentOrCreate calls at once make one link`() = runTest {
        val gate = CompletableDeferred<Unit>()
        coEvery { chatController.createInvite(chatId, any(), any(), any(), any(), any()) } coAnswers {
            gate.await()
            Result.success(invite(cipher.last))
        }

        val both = (1..2).map { async { subject.currentOrCreate(chatId) } }
        runCurrent()
        gate.complete(Unit)
        val results = both.awaitAll()

        assertTrue(results.all { it is InviteCreation.Created })
        coVerify(exactly = 1) { chatController.createInvite(any(), any(), any(), any(), any(), any()) }
        assertEquals(1, subject.state.value[chatId]?.size)
    }

    @Test
    fun `concurrent creates run one after the other`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var inFlight = 0
        var peak = 0
        coEvery { chatController.createInvite(chatId, any(), any(), any(), any(), any()) } coAnswers {
            inFlight++
            peak = maxOf(peak, inFlight)
            gate.await()
            inFlight--
            Result.success(invite(cipher.last))
        }

        val both = (1..2).map { async { subject.create(chatId, InviteSettings.Default) } }
        runCurrent()
        assertEquals(1, inFlight)
        gate.complete(Unit)
        both.awaitAll()

        assertEquals(1, peak)
        coVerify(exactly = 2) { chatController.createInvite(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `the server returning the same invite twice adds one row`() = runTest {
        val same = invite(secret(5))
        coEvery { chatController.createInvite(chatId, any(), any(), any(), any(), any()) } returns Result.success(same)

        subject.create(chatId, InviteSettings.Default)
        subject.create(chatId, InviteSettings.Default)

        assertEquals(listOf(same.id), subject.state.value[chatId]?.map { it.invite.id })
    }

    @Test
    fun `clear between a failure and a retry makes a new secret`() = runTest {
        val tokens = mutableListOf<InviteToken>()
        coEvery { chatController.createInvite(chatId, capture(tokens), any(), any(), any(), any()) } returnsMany listOf(
            Result.failure(CreateInviteError.Other(IOException("dropped"))),
            Result.success(invite(secret(0))),
        )

        subject.create(chatId, InviteSettings.Default)
        subject.clear()
        subject.create(chatId, InviteSettings.Default)

        assertNotEquals(tokens[0], tokens[1])
    }

    @Test
    fun `a revoke failure leaves the invite as it was`() = runTest {
        val mine = invite(secret(1))
        coEvery { chatController.getChatInvites(chatId, any()) } returns Result.success(InvitesPage(listOf(mine), null, false))
        coEvery { chatController.revokeInvite(chatId, mine.id) } returns Result.failure(RevokeInviteError.Other(IOException()))
        subject.load(chatId)

        assertTrue(subject.revoke(chatId, mine.id).isFailure)

        assertEquals(Invite.Status.ACTIVE, subject.state.value[chatId]?.single()?.invite?.status)
        assertEquals(mine.id, subject.current(chatId)?.invite?.id)
    }

    @Test
    fun `a load failure keeps what was loaded before`() = runTest {
        val mine = invite(secret(1))
        coEvery { chatController.getChatInvites(chatId, any()) } returnsMany listOf(
            Result.success(InvitesPage(listOf(mine), null, false)),
            Result.failure(GetChatInvitesError.Other(IOException())),
        )
        subject.load(chatId)

        assertTrue(subject.load(chatId).isFailure)

        assertEquals(listOf(mine.id), subject.state.value[chatId]?.map { it.invite.id })
    }

    @Test
    fun `only a denied list or revoke means the viewer lost access`() {
        assertTrue(GetChatInvitesError.Denied().isLostInviteAccess())
        assertTrue(RevokeInviteError.Denied().isLostInviteAccess())
        assertFalse(CreateInviteError.Denied().isLostInviteAccess())
        assertFalse(GetChatInvitesError.NotFound().isLostInviteAccess())
        assertFalse(RevokeInviteError.NotFound().isLostInviteAccess())
        assertFalse(GetChatInvitesError.Other(IOException()).isLostInviteAccess())
        assertFalse(IOException().isLostInviteAccess())
    }

    @Test
    fun `a cancelled load throws instead of returning a failure`() = runTest {
        coEvery { chatController.getChatInvites(chatId, any()) } throws CancellationException("cancelled")

        assertFailsWith<CancellationException> { subject.load(chatId) }
        assertNull(subject.state.value[chatId])
    }

    @Test
    fun `a cancelled load result throws too`() = runTest {
        coEvery { chatController.getChatInvites(chatId, any()) } returns Result.failure(CancellationException("cancelled"))

        assertFailsWith<CancellationException> { subject.load(chatId) }
    }

    @Test
    fun `a cancelled create is not reported as a failure and keeps its secret`() = runTest {
        val tokens = mutableListOf<InviteToken>()
        coEvery { chatController.createInvite(chatId, capture(tokens), any(), any(), any(), any()) } throws
            CancellationException("cancelled") andThen Result.success(invite(secret(0)))

        assertFailsWith<CancellationException> { subject.create(chatId, InviteSettings.Default) }
        assertIs<InviteCreation.Created>(subject.create(chatId, InviteSettings.Default))

        assertEquals(tokens[0], tokens[1])
    }

    @Test
    fun `revoke marks the invite revoked so it is no longer current`() = runTest {
        val mine = invite(secret(1))
        coEvery { chatController.getChatInvites(chatId, any()) } returns Result.success(InvitesPage(listOf(mine), null, false))
        coEvery { chatController.revokeInvite(chatId, mine.id) } returns Result.success(Unit)
        subject.load(chatId)

        subject.revoke(chatId, mine.id).getOrThrow()

        assertNull(subject.current(chatId))
        assertEquals(Invite.Status.REVOKED, subject.state.value[chatId]?.single()?.invite?.status)
    }

    @Test
    fun `sections hide inactive links that ended more than 30 days ago`() {
        val active = HostInvite(invite(secret(1)), url = "a")
        val recentRevoke = HostInvite(invite(secret(2), status = Invite.Status.REVOKED, createdAt = now - 10.days), null)
        val oldRevoke = HostInvite(invite(secret(3), status = Invite.Status.REVOKED, createdAt = now - 31.days), null)
        val expiredRecently = HostInvite(
            invite(secret(4), status = Invite.Status.EXPIRED, createdAt = now - 60.days, expiresAt = now - 5.days),
            null,
        )

        val (shownActive, shownInactive) = HostInvites.sections(listOf(active, recentRevoke, oldRevoke, expiredRecently), now)

        assertEquals(listOf(active), shownActive)
        assertEquals(listOf(recentRevoke, expiredRecently), shownInactive)
    }

    @Test
    fun `refreshAccess keeps the server's can_invite until a denial takes it away`() = runTest {
        coEvery { chatController.getChat(chatId, any()) } returns Result.success(
            ChatMetadata(
                chatId = chatId,
                type = ChatType.GROUP,
                members = emptyList(),
                lastMessage = null,
                lastActivity = now,
                viewerState = ViewerState(permissions = ViewerState.Permissions(canInvite = true)),
            ),
        )

        assertTrue(subject.refreshAccess(chatId).getOrThrow())
        assertEquals(true, subject.access.value[chatId]?.allowed)

        subject.revokeAccess(chatId, viewerVersion = 0)
        assertEquals(false, subject.access.value[chatId]?.allowed)
    }

    @Test
    fun `a failed refreshAccess leaves what was known`() = runTest {
        subject.revokeAccess(chatId, viewerVersion = 0)
        coEvery { chatController.getChat(chatId, any()) } returns Result.failure(IOException("offline"))

        assertTrue(subject.refreshAccess(chatId).isFailure)
        assertEquals(false, subject.access.value[chatId]?.allowed)
    }

    @Test
    fun `a failed refreshAccess drops a grant it could not confirm`() = runTest {
        coEvery { chatController.getChat(chatId, any()) } returns Result.success(
            ChatMetadata(
                chatId = chatId,
                type = ChatType.GROUP,
                members = emptyList(),
                lastMessage = null,
                lastActivity = now,
                viewerState = ViewerState(permissions = ViewerState.Permissions(canInvite = true)),
            ),
        )
        subject.refreshAccess(chatId)
        assertEquals(true, subject.access.value[chatId]?.allowed)

        coEvery { chatController.getChat(chatId, any()) } returns Result.failure(IOException("offline"))

        assertTrue(subject.refreshAccess(chatId).isFailure)
        assertNull(subject.access.value[chatId])
    }

    private fun chat(canInvite: Boolean, version: Long) = ChatMetadata(
        chatId = chatId,
        type = ChatType.GROUP,
        members = emptyList(),
        lastMessage = null,
        lastActivity = now,
        viewerState = ViewerState(version = version, permissions = ViewerState.Permissions(canInvite = canInvite)),
    )

    /** GetChat calls that answer only when the test says, in the order they were made. */
    private fun heldGetChats(): ArrayDeque<CompletableDeferred<Result<ChatMetadata>>> {
        val calls = ArrayDeque<CompletableDeferred<Result<ChatMetadata>>>()
        coEvery { chatController.getChat(chatId, any()) } coAnswers {
            CompletableDeferred<Result<ChatMetadata>>().also { calls += it }.await()
        }
        return calls
    }

    @Test
    fun `refreshAccess keeps the viewer state version the answer was read at`() = runTest {
        coEvery { chatController.getChat(chatId, any()) } returns Result.success(chat(canInvite = true, version = 5))

        subject.refreshAccess(chatId)

        assertEquals(InviteAccess(allowed = true, version = 5), subject.access.value[chatId])
    }

    @Test
    fun `an older answer that lands after a newer one is dropped`() = runTest {
        val calls = heldGetChats()
        val first = async { subject.refreshAccess(chatId) }
        runCurrent()
        val second = async { subject.refreshAccess(chatId) }
        runCurrent()

        calls[1].complete(Result.success(chat(canInvite = false, version = 6)))
        runCurrent()
        calls[0].complete(Result.success(chat(canInvite = true, version = 5)))

        assertFalse(second.await().getOrThrow())
        assertFalse(first.await().getOrThrow(), "the caller gets what is held, not the stale yes")
        assertEquals(InviteAccess(allowed = false, version = 6), subject.access.value[chatId])
    }

    @Test
    fun `a request made after an answer is taken at a lower version`() = runTest {
        // A leave clears the viewer's row, and a rejoin can start its versions again.
        coEvery { chatController.getChat(chatId, any()) } returns Result.success(chat(canInvite = true, version = 9))
        subject.refreshAccess(chatId)
        coEvery { chatController.getChat(chatId, any()) } returns Result.success(chat(canInvite = false, version = 1))

        assertFalse(subject.refreshAccess(chatId).getOrThrow())
        assertEquals(InviteAccess(allowed = false, version = 1), subject.access.value[chatId])
    }

    @Test
    fun `a refused call outlasts an answer asked for before it at the same version`() = runTest {
        coEvery { chatController.getChat(chatId, any()) } returns Result.success(chat(canInvite = true, version = 5))
        subject.refreshAccess(chatId)
        val calls = heldGetChats()
        val inFlight = async { subject.refreshAccess(chatId) }
        runCurrent()

        subject.revokeAccess(chatId, viewerVersion = 5)
        calls[0].complete(Result.success(chat(canInvite = true, version = 5)))

        assertFalse(inFlight.await().getOrThrow())
        assertEquals(InviteAccess(allowed = false, version = 5), subject.access.value[chatId])
    }

    @Test
    fun `a refused call with no answer held stands at the viewer state it was refused under`() = runTest {
        // Nothing was asked before the refusal; the chat's stored viewer state grants at 5.
        subject.revokeAccess(chatId, viewerVersion = 5)

        assertEquals(InviteAccess(allowed = false, version = 5), subject.access.value[chatId])
        assertEquals(
            InviteVerdict.Denied,
            subject.access.value[chatId].verdict(viewerVersion = 5, viewerCanInvite = true),
        )
    }

    @Test
    fun `a refused call outlasts every yes asked for before it`() = runTest {
        val calls = heldGetChats()
        val sameState = async { subject.refreshAccess(chatId) }
        val newerState = async { subject.refreshAccess(chatId) }
        runCurrent()

        subject.revokeAccess(chatId, viewerVersion = 5)
        calls[0].complete(Result.success(chat(canInvite = true, version = 5)))
        calls[1].complete(Result.success(chat(canInvite = true, version = 6)))

        assertFalse(sameState.await().getOrThrow())
        assertFalse(newerState.await().getOrThrow())
        assertEquals(InviteAccess(allowed = false, version = 5), subject.access.value[chatId])
    }

    @Test
    fun `a newer no asked for before a refused call still lands`() = runTest {
        val calls = heldGetChats()
        val inFlight = async { subject.refreshAccess(chatId) }
        runCurrent()

        subject.revokeAccess(chatId, viewerVersion = 5)
        calls[0].complete(Result.success(chat(canInvite = false, version = 6)))

        assertFalse(inFlight.await().getOrThrow())
        assertEquals(InviteAccess(allowed = false, version = 6), subject.access.value[chatId])
    }

    @Test
    fun `a request made after a refused call can grant again`() = runTest {
        subject.revokeAccess(chatId, viewerVersion = 5)
        // The chat's state moved on and grants: nothing is known until the server is asked.
        assertEquals(
            InviteVerdict.Unknown,
            subject.access.value[chatId].verdict(viewerVersion = 7, viewerCanInvite = true),
        )
        coEvery { chatController.getChat(chatId, any()) } returns Result.success(chat(canInvite = true, version = 7))

        assertTrue(subject.refreshAccess(chatId).getOrThrow())
        assertEquals(InviteAccess(allowed = true, version = 7), subject.access.value[chatId])
    }

    @Test
    fun `a yes asked for before a refused call stays out once a no asked for before it has landed`() = runTest {
        val calls = heldGetChats()
        val first = async { subject.refreshAccess(chatId) }
        val second = async { subject.refreshAccess(chatId) }
        runCurrent()
        assertEquals(2, calls.size)

        // `DENIED` at viewer state 5, with both requests already on their way.
        subject.revokeAccess(chatId, viewerVersion = 5)
        calls[0].complete(Result.success(chat(canInvite = false, version = 6)))
        assertFalse(first.await().getOrThrow())
        assertEquals(InviteAccess(allowed = false, version = 6), subject.access.value[chatId])

        // The other request was read before the refusal and says yes at 7.
        calls[1].complete(Result.success(chat(canInvite = true, version = 7)))
        val late = second.await().getOrThrow()

        assertEquals(InviteAccess(allowed = false, version = 6), subject.access.value[chatId])
        assertFalse(late)
    }

    @Test
    fun `a request made after a refused call and its late answers can grant again`() = runTest {
        val calls = heldGetChats()
        val first = async { subject.refreshAccess(chatId) }
        val second = async { subject.refreshAccess(chatId) }
        runCurrent()
        subject.revokeAccess(chatId, viewerVersion = 5)
        calls[0].complete(Result.success(chat(canInvite = false, version = 6)))
        calls[1].complete(Result.success(chat(canInvite = true, version = 7)))
        first.await()
        second.await()

        // Asked after the refusal, so this yes at the same 7 is the server's answer to it.
        coEvery { chatController.getChat(chatId, any()) } returns Result.success(chat(canInvite = true, version = 7))

        assertTrue(subject.refreshAccess(chatId).getOrThrow())
        assertEquals(InviteAccess(allowed = true, version = 7), subject.access.value[chatId])
    }

    @Test
    fun `a failure from a request an answer overtook leaves that answer`() = runTest {
        val calls = heldGetChats()
        val first = async { subject.refreshAccess(chatId) }
        runCurrent()
        val second = async { subject.refreshAccess(chatId) }
        runCurrent()

        calls[1].complete(Result.success(chat(canInvite = true, version = 5)))
        runCurrent()
        calls[0].complete(Result.failure(IOException("offline")))

        assertTrue(second.await().getOrThrow())
        assertTrue(first.await().isFailure)
        assertEquals(InviteAccess(allowed = true, version = 5), subject.access.value[chatId])
    }

    @Test
    fun `an answer is weighed against the viewer state the screen holds`() {
        val none: InviteAccess? = null
        val yes = InviteAccess(allowed = true, version = 5)
        val no = InviteAccess(allowed = false, version = 5)

        assertEquals(InviteVerdict.Unknown, none.verdict(viewerVersion = 5, viewerCanInvite = true))
        // As new as the state, or newer: the answer stands.
        assertEquals(InviteVerdict.Granted, yes.verdict(viewerVersion = 3, viewerCanInvite = false))
        assertEquals(InviteVerdict.Granted, yes.verdict(viewerVersion = 5, viewerCanInvite = false))
        assertEquals(InviteVerdict.Denied, no.verdict(viewerVersion = 5, viewerCanInvite = true))
        // A newer state that agrees keeps the answer.
        assertEquals(InviteVerdict.Granted, yes.verdict(viewerVersion = 6, viewerCanInvite = true))
        assertEquals(InviteVerdict.Denied, no.verdict(viewerVersion = 6, viewerCanInvite = false))
        // A newer state that took the permission away ends the grant with no new answer.
        assertEquals(InviteVerdict.Denied, yes.verdict(viewerVersion = 6, viewerCanInvite = false))
        // A newer state that grants over an old no is a reason to ask, not a yes.
        assertEquals(InviteVerdict.Unknown, no.verdict(viewerVersion = 6, viewerCanInvite = true))
        // A yes with no version is older than any state that has one, so that state's no ends it too.
        assertEquals(InviteVerdict.Denied, InviteAccess(allowed = true).verdict(viewerVersion = 6, viewerCanInvite = false))
        assertEquals(InviteVerdict.Denied, InviteAccess(allowed = true).verdict(viewerVersion = 1, viewerCanInvite = false))
        // It still stands for a state with no version of its own, and where the newer state agrees.
        assertEquals(InviteVerdict.Granted, InviteAccess(allowed = true).verdict(viewerVersion = 0, viewerCanInvite = false))
        assertEquals(InviteVerdict.Granted, InviteAccess(allowed = true).verdict(viewerVersion = 6, viewerCanInvite = true))
    }

    @Test
    fun `the first invite never expires and has no use limit`() = runTest {
        coEvery { chatController.createInvite(chatId, any(), any(), any(), any(), any()) } coAnswers {
            Result.success(invite(cipher.last))
        }

        subject.startFirstInvite(chatId)

        coVerify(exactly = 1) { chatController.createInvite(chatId, any(), any(), any(), 0, null) }
        assertEquals(1, subject.state.value[chatId]?.size)
    }

    @Test
    fun `the first invite starts once per chat`() = runTest {
        coEvery { chatController.createInvite(chatId, any(), any(), any(), any(), any()) } coAnswers {
            Result.success(invite(cipher.last))
        }

        subject.startFirstInvite(chatId)
        subject.startFirstInvite(chatId)

        coVerify(exactly = 1) { chatController.createInvite(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a failed first invite is swallowed and the lazy create still runs`() = runTest {
        coEvery { chatController.createInvite(chatId, any(), any(), any(), any(), any()) } returns
            Result.failure(IOException("offline")) andThen Result.success(invite(secret(4)))

        subject.startFirstInvite(chatId)
        assertNull(subject.current(chatId))

        val result = assertIs<InviteCreation.Created>(subject.currentOrCreate(chatId))
        coVerify { chatController.createInvite(chatId, any(), any(), any(), 0, null) }
        assertEquals(1, subject.state.value[chatId]?.size)
        assertEquals(result.invite.invite.id, subject.current(chatId)?.invite?.id)
    }

    @Test
    fun `a share while the first invite is in flight waits for it and makes no second`() = runTest {
        val gate = CompletableDeferred<Unit>()
        coEvery { chatController.createInvite(chatId, any(), any(), any(), any(), any()) } coAnswers {
            gate.await()
            Result.success(invite(cipher.last))
        }
        coEvery { chatController.getChatInvites(chatId, any()) } coAnswers {
            Result.success(InvitesPage(subject.state.value[chatId].orEmpty().map { it.invite }, null, false))
        }

        subject.startFirstInvite(chatId)
        // What the share sheet does on open: load, then take the current link or make one.
        val share = async { subject.load(chatId); subject.currentOrCreate(chatId) }
        runCurrent()
        gate.complete(Unit)

        assertIs<InviteCreation.Created>(share.await())
        coVerify(exactly = 1) { chatController.createInvite(any(), any(), any(), any(), any(), any()) }
        assertEquals(1, subject.state.value[chatId]?.size)
    }

    @Test
    fun `a lazily made current link never expires`() = runTest {
        coEvery { chatController.createInvite(chatId, any(), any(), any(), any(), any()) } coAnswers {
            Result.success(invite(cipher.last))
        }

        subject.currentOrCreate(chatId)

        coVerify { chatController.createInvite(chatId, any(), any(), any(), 0, null) }
    }

    // region a link is made only as the account that asked for it

    private fun noCreate() = coVerify(exactly = 0) {
        chatController.createInvite(any(), any(), any(), any(), any(), any(), any())
    }

    private fun createsAnswer() {
        coEvery { chatController.createInvite(chatId, any(), any(), any(), any(), any(), any()) } answers {
            Result.success(invite(cipher.last))
        }
    }

    /** The chat's first page of invites, [page], which the server answers once the returned gate opens. */
    private fun heldFirstPage(page: InvitesPage) = CompletableDeferred<Unit>().also { gate ->
        coEvery { chatController.getChatInvites(chatId, any()) } coAnswers {
            gate.await()
            Result.success(page)
        }
    }

    @Test
    fun `a link asked for by an account that left while waiting its turn is not made`() = runTest {
        val loading = heldFirstPage(InvitesPage(emptyList(), null, false))
        createsAnswer()
        // The load holds the create lock, so the request for a link waits behind it.
        val load = async { subject.load(chatId) }
        runCurrent()
        val link = async { subject.currentOrCreate(chatId, onlyAs = self) }
        runCurrent()

        signedIn = other
        loading.complete(Unit)
        load.await()

        assertIs<AccountChanged>(assertIs<InviteCreation.Failed>(link.await()).cause)
        noCreate()
        assertEquals(emptyList(), subject.state.value[chatId].orEmpty())
    }

    @Test
    fun `a link asked for by an account that left while the group key was read is not made`() = runTest {
        createsAnswer()
        keyGate = CompletableDeferred()
        val link = async { subject.currentOrCreate(chatId, onlyAs = self) }
        runCurrent()

        signedIn = other
        keyGate!!.complete(Unit)

        assertIs<AccountChanged>(assertIs<InviteCreation.Failed>(link.await()).cause)
        noCreate()
        assertEquals(emptyList(), subject.state.value[chatId].orEmpty())
    }

    @Test
    fun `a link asked for as an account is requested as that account`() = runTest {
        val askedAs = mutableListOf<List<Byte>?>()
        coEvery {
            chatController.createInvite(chatId, any(), any(), any(), any(), any(), captureNullable(askedAs))
        } answers { Result.success(invite(cipher.last)) }

        assertIs<InviteCreation.Created>(subject.currentOrCreate(chatId, onlyAs = self))

        assertEquals(listOf<List<Byte>?>(self), askedAs)
    }

    @Test
    fun `a link refused for a changed account leaves no secret for the next one`() = runTest {
        val tokens = mutableListOf<InviteToken>()
        coEvery { chatController.createInvite(chatId, capture(tokens), any(), any(), any(), any(), any()) } returnsMany listOf(
            Result.failure(AccountChanged()),
            Result.success(invite(secret(0))),
        )

        assertIs<AccountChanged>(assertIs<InviteCreation.Failed>(subject.currentOrCreate(chatId, onlyAs = self)).cause)
        subject.currentOrCreate(chatId)

        assertNotEquals(tokens[0], tokens[1])
    }

    @Test
    fun `a link held at the group key for the account still signed in is made once`() = runTest {
        createsAnswer()
        keyGate = CompletableDeferred()
        val link = async { subject.currentOrCreate(chatId, onlyAs = self) }
        runCurrent()

        keyGate!!.complete(Unit)

        assertIs<InviteCreation.Created>(link.await())
        coVerify(exactly = 1) { chatController.createInvite(chatId, any(), any(), any(), any(), any(), self) }
        assertEquals(1, subject.state.value[chatId]?.size)
    }

    /** A load whose account left while its first page, [page], was out: it asks for no more and keeps nothing. */
    private fun loadLeftDuringTheFirstPage(page: InvitesPage) = runTest {
        val first = heldFirstPage(page)
        coEvery { chatController.getChatInvites(chatId, QueryOptions(token = listOf(1))) } returns
            Result.success(InvitesPage(listOf(invite(secret(2))), pagingToken = null, hasMore = false))
        val load = async { subject.load(chatId, onlyAs = self) }
        runCurrent()

        signedIn = other
        first.complete(Unit)

        assertIs<AccountChanged>(load.await().exceptionOrNull())
        coVerify(exactly = 1) { chatController.getChatInvites(any(), any()) }
        assertNull(subject.state.value[chatId])
    }

    @Test
    fun `a load for an account that left between pages asks for no more and keeps nothing`() =
        loadLeftDuringTheFirstPage(InvitesPage(listOf(invite(secret(1))), pagingToken = listOf(1), hasMore = true))

    @Test
    fun `a load for an account that left as its last page arrived keeps nothing`() =
        loadLeftDuringTheFirstPage(InvitesPage(listOf(invite(secret(1))), pagingToken = null, hasMore = false))

    @Test
    fun `a load for an account that already left asks nothing`() = runTest {
        signedIn = other

        assertIs<AccountChanged>(subject.load(chatId, onlyAs = self).exceptionOrNull())

        coVerify(exactly = 0) { chatController.getChatInvites(any(), any()) }
    }

    // endregion

    @Test
    fun `a host invite never prints its link`() {
        val item = HostInvite(invite(secret(1)), InviteLink.url(secret(1)))
        assertFalse(item.toString().contains("#s="))
    }
}

/** Remembers the secret of the most recent create attempt. */
private class RecordingInviteCipher(
    private val fake: FakeInviteCipher = FakeInviteCipher(),
) : InviteCipher by fake {
    lateinit var last: ByteArray
    override fun newSecret(): ByteArray = fake.newSecret().also { last = it }
}
