package com.flipcash.shared.chat.media

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.flipcash.app.blob.BlobStorageCoordinator
import com.flipcash.app.blob.ChatMediaEncoder
import com.flipcash.app.persistence.FlipcashDatabase
import com.flipcash.app.persistence.init
import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.app.persistence.sources.ChatMetadataDataSource
import com.flipcash.app.persistence.sources.PendingMediaDataSource
import com.flipcash.app.persistence.sources.mapper.chat.ChatEntityMapper
import com.flipcash.services.controllers.ChatMessagingController
import com.flipcash.services.models.blob.EncryptedConstraints
import com.flipcash.services.models.blob.MimeTypeConstraints
import com.flipcash.services.models.blob.UploadPolicy
import com.flipcash.services.models.chat.BlobId
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.internal.OutgoingEncryption
import com.flipcash.shared.chat.internal.delegates.MediaSendDelegate
import com.flipcash.shared.chat.internal.delegates.MessagingDelegate
import com.flipcash.shared.chat.testing.FakePhoto
import com.flipcash.shared.chat.testing.tempRoot
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours

/**
 * A photo send writes its queue entry and its transcript row into the per-account database. An
 * account switch between the two writes swaps that database, so these run two real ones and switch
 * while the first write is still waiting, then look in the second account's database.
 */
@RunWith(RobolectricTestRunner::class)
class MediaSendDelegateSessionSwitchTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val chatId = ChatId(byteArrayOf(1, 1))
    private val mapper = ChatEntityMapper()
    private val alice = listOf<Byte>(7, 7)
    private val bob = listOf<Byte>(8, 8)

    @Volatile private var account: List<Byte>? = alice
    private val userManager = mockk<UserManager>(relaxed = true) { every { accountId } answers { account } }

    private val firstWrite = CompletableDeferred<Unit>()
    private val resume = CompletableDeferred<Unit>()
    // The write goes through a second, real data source: it lands with the database the send
    // passed, and the send then waits here, after its first write and before its second.
    private val realPendingMedia = PendingMediaDataSource()
    private val pendingMedia = spyk(PendingMediaDataSource()).also { spy ->
        coEvery { spy.insert(any(), any()) } coAnswers {
            realPendingMedia.insert(firstArg(), secondArg())
            firstWrite.complete(Unit)
            resume.await()
        }
    }
    private val messages = ChatMessageDataSource(mapper, userManager, mockk(relaxed = true))
    private val controller = mockk<ChatMessagingController>(relaxed = true)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() {
        scope.cancel()
        FlipcashDatabase.closeDb()
    }

    @Test
    fun `an account switch between the queue and transcript writes leaves the next account's database empty`() = runBlocking {
        FlipcashDatabase.init(context, ALICE_DB)
        val aliceDb = FlipcashDatabase.getInstance()!!
        fun switched() = FlipcashDatabase.getInstance().let { it != null && it !== aliceDb }
        val (delegate, uploads) = delegate()
        val chip = uploads.stage(chatId, FakePhoto("a"))
        withTimeout(5_000) { while (uploads.current(chip) !is ChatMediaUploadState.Uploaded) delay(10) }

        val send = async(Dispatchers.IO) { delegate.sendMedia(chatId, listOf(chip), "for alice's chat", null) }
        withTimeout(5_000) { firstWrite.await() }

        // The switch comes from elsewhere while the send waits between its writes.
        account = bob
        scope.launch(Dispatchers.IO) { FlipcashDatabase.init(context, BOB_DB) }
        withTimeoutOrNull(2_000) { while (!switched()) delay(10) }
        resume.complete(Unit)
        val result = withTimeout(10_000) { send.await() }
        // Long enough for a post the send launched to reach the controller.
        delay(500)

        withTimeout(5_000) { while (!switched()) delay(10) }
        val bobDb = FlipcashDatabase.getInstance()!!
        assertEquals(emptyList(), bobDb.pendingMediaDao().getAll(), "the queue entry landed in the next account")
        assertNull(bobDb.chatMessageDao().getLatest(mapper.chatIdHex(chatId)), "the caption and file landed in the next account")
        assertTrue(result.isFailure, "the send reported success across the switch")
        coVerify(exactly = 0) { controller.sendMessage(any(), any(), any()) }
    }

    private fun delegate(): Pair<MediaSendDelegate, ChatMediaUploads> {
        val encoder = mockk<ChatMediaEncoder> {
            coEvery { encode(any(), any()) } returns Result.success(ChatMediaEncoder.Encoded(ByteArray(8), 100, 50))
        }
        val blobs = mockk<BlobStorageCoordinator> {
            every { policy } returns MutableStateFlow(
                UploadPolicy("v1", 1.hours, listOf(MimeTypeConstraints("image/jpeg", 1_000_000, null)), EncryptedConstraints(1_000_000, null)),
            )
            coEvery { storeChatMediaUnfinalized(any(), any(), any(), any(), any()) } returns Result.success(BlobId(byteArrayOf(9)))
            coEvery { awaitChatMediaReady(any()) } coAnswers { Result.success(firstArg()) }
        }
        val root = tempRoot()
        val uploads = ChatMediaUploads(
            directory = { File(root, "pending-media") },
            encoder = encoder, blobs = blobs, outgoing = OutgoingEncryption.None,
            sourceSize = { 4000 to 3000 }, blurhashOf = { null }, photos = { error("the test stages photos directly") },
            scope = scope, newId = { "chip" },
        )
        val delegate = MediaSendDelegate(
            messaging = mockk<MessagingDelegate>(relaxed = true), messagingController = controller,
            messageDataSource = messages, metadataDataSource = mockk<ChatMetadataDataSource>(relaxed = true),
            pendingMedia = pendingMedia, uploads = uploads, outgoing = OutgoingEncryption.None,
            userManager = userManager, scope = scope, now = { 1_000 },
        )
        return delegate to uploads
    }

    private companion object {
        const val ALICE_DB = "alice-media-switch"
        const val BOB_DB = "bravo-media-switch"
    }
}
